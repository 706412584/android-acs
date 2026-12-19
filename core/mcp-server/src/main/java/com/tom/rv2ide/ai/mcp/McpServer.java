/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.mcp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 对外 MCP server：最小 HTTP/1.1 传输层（Streamable HTTP 的单端点 POST 形态）。
 *
 * <p><b>为什么不用 {@code com.sun.net.httpserver} 或 Netty</b>：Android 运行时没有
 * {@code com.sun.net.httpserver}，而为一个 3 条 JSON-RPC 方法的服务引入 Netty 不划算。
 * 基于 {@link ServerSocket} 手写只处理 {@code POST /mcp}：读完请求头与请求体即关闭连接
 * （{@code Connection: close}），不实现 keep-alive、不实现 GET SSE 流（回 405，符合
 * Streamable HTTP 规范对不提供 SSE 的 server 的要求）。
 *
 * <p><b>安全边界</b>：
 * <ul>
 *   <li>绑定地址由 {@link McpServerConfig} 决定，默认 {@code 127.0.0.1}；
 *   <li>除 401/404 外所有请求必须带正确的 {@code Authorization: Bearer <token>}；
 *   <li>请求体超过 {@code maxBodyBytes} 回 413，且超限时**不读正文**（防止内存耗尽）；
 *   <li>并发上限由固定大小线程池 + {@code SynchronousQueue} 控制，满载回 503；
 *   <li>整个请求读取（请求行 + 头 + 体）有一个墙钟截止时间：每个字节都检查 deadline，
 *       慢速发送（slowloris）到点直接断开——不能靠「单次 read 超时」逐字节续命；
 *   <li>过载的 503 交给独立的有界 overflow 线程处理（不在 accept 线程做阻塞读）；
 *   <li>错误响应前对小请求体做有界排空（≤ {@link #MAX_DRAIN_BYTES}），避免 RST 吞掉响应。
 * </ul>
 *
 * <p>本类不引用 Android 类型，可 JVM 单测。
 */
public final class McpServer {

  private static final Logger log = Logger.getLogger(McpServer.class.getName());

  private static final int MAX_REQUEST_LINE = 8 * 1024;
  private static final int MAX_HEADER_LINE = 16 * 1024;
  private static final int MAX_HEADER_BYTES = 64 * 1024;
  private static final int MAX_DRAIN_BYTES = 64 * 1024;
  private static final int MAX_CHUNKS = 4096;
  private static final int MAX_TRAILER_BYTES = 16 * 1024;
  private static final String ENDPOINT = "/mcp";
  private static final long CONTENT_LENGTH_ABSENT = -1L;
  private static final long CONTENT_LENGTH_INVALID = -2L;

  private final McpServerConfig config;
  private final McpProtocol protocol;
  private final AtomicInteger activeRequests = new AtomicInteger();
  private final AtomicLong totalRequests = new AtomicLong();
  private final Set<Socket> activeSockets =
      Collections.newSetFromMap(new ConcurrentHashMap<Socket, Boolean>());

  private volatile ServerSocket serverSocket;
  private volatile Thread acceptThread;
  private volatile ThreadPoolExecutor workers;
  private volatile ThreadPoolExecutor overflowWorkers;
  private volatile boolean running;

  public McpServer(McpServerConfig config, McpProtocol protocol) {
    if (config == null) {
      throw new IllegalArgumentException("config 不能为空");
    }
    if (protocol == null) {
      throw new IllegalArgumentException("protocol 不能为空");
    }
    this.config = config;
    this.protocol = protocol;
  }

  public McpServer(McpServerConfig config, McpToolSource source) {
    this(
        config,
        new McpProtocol(
            source,
            config == null ? null : config.getServerName(),
            config == null ? null : config.getServerVersion()));
  }

  /** 启动服务（绑定端口并开始接受连接）。重复调用无副作用。 */
  public synchronized void start() throws IOException {
    if (running) {
      return;
    }
    ServerSocket socket = new ServerSocket();
    try {
      socket.setReuseAddress(true);
      InetAddress address = InetAddress.getByName(config.getBindHost());
      socket.bind(new InetSocketAddress(address, config.getPort()), 16);
    } catch (IOException | RuntimeException e) {
      // 绑定失败（端口占用等）必须关闭，否则反复「保存并应用」会泄漏 socket fd。
      try {
        socket.close();
      } catch (IOException ignored) {
      }
      throw e;
    }

    this.workers = createWorkers(config.getMaxConcurrentRequests());
    // 过载响应专用的小线程池：有界队列，满了直接拒绝（close），不拖住 accept 线程。
    this.overflowWorkers =
        new ThreadPoolExecutor(
            1,
            1,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(8),
            workerThreadFactory("mcp-overflow"),
            new ThreadPoolExecutor.AbortPolicy());
    this.serverSocket = socket;
    this.running = true;

    Thread thread = new Thread(this::acceptLoop, "mcp-accept");
    thread.setDaemon(true);
    this.acceptThread = thread;
    thread.start();
  }

  /** 停止服务：关闭监听 socket、已接受连接，并中断正在处理的请求。可重复调用。 */
  public synchronized void stop() {
    running = false;
    ServerSocket socket = serverSocket;
    serverSocket = null;
    if (socket != null) {
      try {
        socket.close();
      } catch (IOException ignored) {
      }
    }
    Thread thread = acceptThread;
    acceptThread = null;
    if (thread != null) {
      thread.interrupt();
    }
    ThreadPoolExecutor pool = workers;
    workers = null;
    if (pool != null) {
      pool.shutdownNow();
    }
    ThreadPoolExecutor overflow = overflowWorkers;
    overflowWorkers = null;
    if (overflow != null) {
      overflow.shutdownNow();
    }
    // 阻塞在 read() 上的 worker 不会因为 interrupt 退出：必须关闭连接才能解除阻塞。
    for (Socket active : activeSockets) {
      closeQuietly(active);
    }
    activeSockets.clear();
  }

  public boolean isRunning() {
    return running;
  }

  /** 实际监听端口（配置为 0 时由系统分配，测试用）。 */
  public int getPort() {
    ServerSocket socket = serverSocket;
    return socket == null ? config.getPort() : socket.getLocalPort();
  }

  public McpServerConfig getConfig() {
    return config;
  }

  /** 当前正在处理的请求数（状态展示用）。 */
  public int getActiveRequests() {
    return activeRequests.get();
  }

  /** 累计请求数（状态展示用）。 */
  public long getTotalRequests() {
    return totalRequests.get();
  }

  private static ThreadPoolExecutor createWorkers(int maxConcurrent) {
    return new ThreadPoolExecutor(
        maxConcurrent,
        maxConcurrent,
        0L,
        TimeUnit.MILLISECONDS,
        new SynchronousQueue<Runnable>(),
        workerThreadFactory("mcp-worker-"));
  }

  private static ThreadFactory workerThreadFactory(final String prefix) {
    return new ThreadFactory() {
      private final AtomicInteger count = new AtomicInteger();

      @Override
      public Thread newThread(Runnable runnable) {
        Thread thread = new Thread(runnable, prefix + count.incrementAndGet());
        thread.setDaemon(true);
        return thread;
      }
    };
  }

  private void acceptLoop() {
    while (running) {
      ServerSocket socket = serverSocket;
      if (socket == null) {
        break;
      }
      final Socket client;
      try {
        client = socket.accept();
      } catch (IOException e) {
        if (!running || socket.isClosed()) {
          break;
        }
        // 瞬时错误（如 fd 耗尽 / ECONNABORTED）：记录后继续，不能就此让监听「假活」。
        log.log(Level.WARNING, "MCP accept 失败，继续监听", e);
        try {
          Thread.sleep(50);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          break;
        }
        continue;
      }
      activeSockets.add(client);
      ThreadPoolExecutor pool = workers;
      if (pool == null) {
        activeSockets.remove(client);
        closeQuietly(client);
        break;
      }
      try {
        pool.execute(
            new Runnable() {
              @Override
              public void run() {
                handleClient(client);
              }
            });
      } catch (RejectedExecutionException e) {
        // 并发已满：交给独立的 overflow 线程回 503（绝不在 accept 线程做阻塞 I/O）。
        // overflow 队列满（极端过载）则直接关闭连接，保护 accept 循环。
        ThreadPoolExecutor overflow = overflowWorkers;
        boolean queued = false;
        if (overflow != null) {
          try {
            overflow.execute(
                new Runnable() {
                  @Override
                  public void run() {
                    rejectOverCapacity(client);
                  }
                });
            queued = true;
          } catch (RejectedExecutionException overflowFull) {
            // fall through
          }
        }
        if (!queued) {
          activeSockets.remove(client);
          closeQuietly(client);
        }
      }
    }
  }

  /**
   * 过载响应（在 overflow 线程上执行，不在 accept 线程）：短超时读掉小请求后回 503。
   * 读请求是为了避免关闭带未读数据的连接发 RST 把 503 吞掉；1 秒截止时间防止慢客户端
   * 长期占用 overflow 线程。
   */
  private void rejectOverCapacity(Socket client) {
    try {
      client.setSoTimeout(1000);
      BufferedInputStream in = new BufferedInputStream(client.getInputStream());
      long deadline = System.currentTimeMillis() + 1000;
      String requestLine = readLine(in, MAX_REQUEST_LINE, deadline);
      if (requestLine != null) {
        long contentLength = 0;
        while (true) {
          String line = readLine(in, MAX_HEADER_LINE, deadline);
          if (line == null || line.isEmpty()) {
            break;
          }
          int colon = line.indexOf(':');
          if (colon > 0 && "content-length".equalsIgnoreCase(line.substring(0, colon).trim())) {
            contentLength = parseContentLength(line.substring(colon + 1));
          }
        }
        if (contentLength > 0 && contentLength <= MAX_DRAIN_BYTES) {
          readFixedBody(in, (int) contentLength, deadline);
        }
      }
      writeSimple(
          client.getOutputStream(),
          503,
          "Service Unavailable",
          "Too many concurrent requests",
          null);
    } catch (IOException ignored) {
    } finally {
      activeSockets.remove(client);
      closeQuietly(client);
    }
  }

  private void handleClient(Socket client) {
    if (!running) {
      // stop() 后已入队的请求不再派发工具（否则可能触发构建/弹确认通知）。
      activeSockets.remove(client);
      closeQuietly(client);
      return;
    }
    activeRequests.incrementAndGet();
    totalRequests.incrementAndGet();
    try {
      client.setSoTimeout(config.getReadTimeoutMs());
      BufferedInputStream in = new BufferedInputStream(client.getInputStream());
      BufferedOutputStream out = new BufferedOutputStream(client.getOutputStream());
      handleHttp(in, out, client);
      out.flush();
    } catch (IOException e) {
      // 对端断开 / 读超时 / 截止时间到：关闭连接即可，不升级成服务级异常。
    } catch (RuntimeException | StackOverflowError e) {
      // StackOverflowError：深嵌套 JSON 可能让 org.json 递归爆栈，不能让 worker 线程死掉。
      log.log(Level.WARNING, "MCP 请求处理异常", e);
    } finally {
      activeRequests.decrementAndGet();
      activeSockets.remove(client);
      closeQuietly(client);
    }
  }

  private void handleHttp(BufferedInputStream in, OutputStream out, Socket socket)
      throws IOException {
    final long deadline = System.currentTimeMillis() + Math.max(1000L, config.getReadTimeoutMs());

    String requestLine = readLine(in, MAX_REQUEST_LINE, deadline);
    if (requestLine == null || requestLine.isEmpty()) {
      return;
    }
    String[] parts = requestLine.split(" ");
    if (parts.length < 2) {
      writeSimple(out, 400, "Bad Request", "malformed request line", null);
      return;
    }
    String method = parts[0].toUpperCase(Locale.US);
    String path = parts[1];
    int queryIndex = path.indexOf('?');
    if (queryIndex >= 0) {
      path = path.substring(0, queryIndex);
    }

    Map<String, String> headers = new LinkedHashMap<>();
    boolean duplicateLength = false;
    boolean duplicateAuthorization = false;
    int headerBytes = 0;
    while (true) {
      String line = readLine(in, MAX_HEADER_LINE, deadline);
      if (line == null) {
        return;
      }
      headerBytes += line.length() + 2;
      if (headerBytes > MAX_HEADER_BYTES) {
        writeSimple(out, 431, "Request Header Fields Too Large", "headers too large", null);
        return;
      }
      if (line.isEmpty()) {
        break;
      }
      int colon = line.indexOf(':');
      if (colon <= 0) {
        continue;
      }
      String key = line.substring(0, colon).trim().toLowerCase(Locale.US);
      String value = line.substring(colon + 1).trim();
      if (headers.containsKey(key)) {
        if ("content-length".equals(key)) {
          duplicateLength = true;
        } else if ("authorization".equals(key)) {
          duplicateAuthorization = true;
        }
      }
      headers.put(key, value);
    }

    if (duplicateLength || duplicateAuthorization) {
      // 重复的关键头会让「校验看到的」与「实际使用的」不一致（请求走私 / 鉴权歧义）。
      writeSimple(out, 400, "Bad Request", "duplicate header", null);
      return;
    }

    if (!ENDPOINT.equals(path)) {
      drainSmallBody(in, headers, deadline);
      writeSimple(out, 404, "Not Found", "Not Found", null);
      return;
    }

    if (!BearerAuth.isAuthorized(headers.get("authorization"), config.getBearerToken())) {
      drainSmallBody(in, headers, deadline);
      writeSimple(
          out,
          401,
          "Unauthorized",
          "Missing or invalid bearer token",
          "WWW-Authenticate: Bearer\r\n");
      return;
    }

    if (!"POST".equals(method)) {
      // Streamable HTTP 规范：不提供 GET SSE 流的 server 对 GET 回 405；
      // 无状态 server 没有会话可删，DELETE 同样 405。
      drainSmallBody(in, headers, deadline);
      writeSimple(
          out, 405, "Method Not Allowed", "Only POST /mcp is supported", "Allow: POST\r\n");
      return;
    }

    String transferEncoding = headers.get("transfer-encoding");
    boolean chunked =
        transferEncoding != null
            && transferEncoding.toLowerCase(Locale.US).contains("chunked");
    boolean hasContentLength = headers.get("content-length") != null;
    if (chunked && hasContentLength) {
      // 同时带 TE 与 CL 是明文禁用的歧义帧（RFC 7230 §3.3.3）。
      writeSimple(out, 400, "Bad Request", "ambiguous framing headers", null);
      return;
    }

    byte[] bodyBytes;
    if (chunked) {
      try {
        bodyBytes = readChunkedBody(in, config.getMaxBodyBytes(), deadline);
      } catch (BodyTooLargeException e) {
        writeSimple(out, 413, "Payload Too Large", "Request body too large", null);
        return;
      }
    } else {
      long contentLength = parseContentLength(headers.get("content-length"));
      if (contentLength == CONTENT_LENGTH_ABSENT) {
        writeSimple(out, 411, "Length Required", "Content-Length required", null);
        return;
      }
      if (contentLength == CONTENT_LENGTH_INVALID) {
        writeSimple(out, 400, "Bad Request", "invalid Content-Length", null);
        return;
      }
      if (contentLength > config.getMaxBodyBytes()) {
        writeSimple(out, 413, "Payload Too Large", "Request body too large", null);
        // 有界读掉不超过 64KB 的请求体，避免关闭连接时 RST 把 413 响应吞掉；
        // 更大的请求体不读（防资源消耗）。
        if (contentLength <= MAX_DRAIN_BYTES) {
          try {
            readFixedBody(in, (int) contentLength, deadline);
          } catch (IOException ignored) {
          }
        }
        return;
      }
      bodyBytes = readFixedBody(in, (int) contentLength, deadline);
    }

    // 工具执行可能很久（构建 10–30 分钟）：读完请求后取消读超时。
    try {
      socket.setSoTimeout(0);
    } catch (IOException ignored) {
    }

    String body = new String(bodyBytes, StandardCharsets.UTF_8);
    String response;
    try {
      response = protocol.handle(body);
    } catch (RuntimeException | StackOverflowError e) {
      log.log(Level.WARNING, "MCP 协议处理异常", e);
      response =
          "{\"jsonrpc\":\"2.0\",\"id\":null,\"error\":{\"code\":-32603,\"message\":\"Internal error\"}}";
    }

    if (response == null) {
      // JSON-RPC 通知（如 notifications/initialized）：无需响应体。
      writeResponse(out, 202, "Accepted", null, "");
    } else {
      writeResponse(out, 200, "OK", "application/json; charset=utf-8", response);
    }
  }

  /**
   * 错误响应前把已知长度的小请求体读掉：关闭带未读数据的连接会发 RST，
   * 客户端可能看不到 401/404/405 的响应。体太大时不排空（防止被用作资源消耗）。
   */
  private static void drainSmallBody(InputStream in, Map<String, String> headers, long deadline) {
    try {
      if (headers.get("transfer-encoding") != null) {
        return;
      }
      long length = parseContentLength(headers.get("content-length"));
      if (length > 0 && length <= MAX_DRAIN_BYTES) {
        readFixedBody(in, (int) length, deadline);
      }
    } catch (IOException ignored) {
    }
  }

  /** 返回头值：{-1 缺失，-2 非法，>=0 合法}。 */
  private static long parseContentLength(String value) {
    if (value == null) {
      return CONTENT_LENGTH_ABSENT;
    }
    try {
      long parsed = Long.parseLong(value.trim());
      return parsed < 0 ? CONTENT_LENGTH_INVALID : parsed;
    } catch (NumberFormatException e) {
      return CONTENT_LENGTH_INVALID;
    }
  }

  private static void checkDeadline(long deadline) throws SocketTimeoutException {
    if (System.currentTimeMillis() > deadline) {
      throw new SocketTimeoutException("request read deadline exceeded");
    }
  }

  /** 读一行（去掉 CR）；EOF 返回 null；超长/超时抛 IOException。字节按 ISO-8859-1 解释。 */
  private static String readLine(InputStream in, int maxLength, long deadline)
      throws IOException {
    ByteArrayOutputStream buf = new ByteArrayOutputStream();
    boolean any = false;
    while (true) {
      checkDeadline(deadline);
      int b = in.read();
      if (b == -1) {
        break;
      }
      any = true;
      if (b == '\n') {
        break;
      }
      if (b == '\r') {
        continue;
      }
      if (buf.size() >= maxLength) {
        throw new IOException("line too long");
      }
      buf.write(b);
    }
    if (!any) {
      return null;
    }
    return new String(buf.toByteArray(), StandardCharsets.ISO_8859_1);
  }

  private static byte[] readFixedBody(InputStream in, int length, long deadline)
      throws IOException {
    byte[] data = new byte[length];
    int offset = 0;
    while (offset < length) {
      checkDeadline(deadline);
      int read = in.read(data, offset, length - offset);
      if (read < 0) {
        throw new IOException("unexpected end of body");
      }
      offset += read;
    }
    return data;
  }

  private static byte[] readChunkedBody(InputStream in, int maxBytes, long deadline)
      throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    int chunkCount = 0;
    while (true) {
      if (++chunkCount > MAX_CHUNKS) {
        throw new IOException("too many chunks");
      }
      String sizeLine = readLine(in, 1024, deadline);
      if (sizeLine == null) {
        throw new IOException("unexpected end of chunked body");
      }
      int semicolon = sizeLine.indexOf(';');
      if (semicolon >= 0) {
        sizeLine = sizeLine.substring(0, semicolon);
      }
      sizeLine = sizeLine.trim();
      if (sizeLine.isEmpty()) {
        continue;
      }
      int size;
      try {
        size = Integer.parseInt(sizeLine, 16);
      } catch (NumberFormatException e) {
        throw new IOException("invalid chunk size: " + sizeLine);
      }
      if (size < 0) {
        throw new IOException("invalid chunk size");
      }
      if (size == 0) {
        // 吞掉 trailer，直到空行；限制总字节避免无限 trailer。
        int trailerBytes = 0;
        while (true) {
          String trailer = readLine(in, 1024, deadline);
          if (trailer == null || trailer.isEmpty()) {
            break;
          }
          trailerBytes += trailer.length() + 2;
          if (trailerBytes > MAX_TRAILER_BYTES) {
            throw new IOException("chunked trailer too large");
          }
        }
        break;
      }
      if ((long) out.size() + size > maxBytes) {
        throw new BodyTooLargeException();
      }
      out.write(readFixedBody(in, size, deadline));
      readLine(in, 16, deadline); // 块尾 CRLF
    }
    return out.toByteArray();
  }

  private static void writeSimple(
      OutputStream out,
      int code,
      String reason,
      String message,
      String extraHeaders)
      throws IOException {
    writeResponse(
        out,
        code,
        reason,
        "text/plain; charset=utf-8",
        message == null ? "" : message,
        extraHeaders);
  }

  private static void writeResponse(
      OutputStream out, int code, String reason, String contentType, String body)
      throws IOException {
    writeResponse(out, code, reason, contentType, body, null);
  }

  private static void writeResponse(
      OutputStream out,
      int code,
      String reason,
      String contentType,
      String body,
      String extraHeaders)
      throws IOException {
    byte[] bodyBytes = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
    StringBuilder head = new StringBuilder();
    head.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n");
    if (contentType != null && !contentType.isEmpty()) {
      head.append("Content-Type: ").append(contentType).append("\r\n");
    }
    head.append("Content-Length: ").append(bodyBytes.length).append("\r\n");
    head.append("Connection: close\r\n");
    if (extraHeaders != null) {
      head.append(extraHeaders);
    }
    head.append("\r\n");
    out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
    out.write(bodyBytes);
    out.flush();
  }

  private static void closeQuietly(Socket socket) {
    if (socket != null) {
      try {
        socket.close();
      } catch (IOException ignored) {
      }
    }
  }

  /** 请求体超过上限（内部信号，映射为 413）。 */
  private static final class BodyTooLargeException extends IOException {}
}
