/*
 * This file is part of AndroidCodeStudio.
 *
 * AndroidCodeStudio is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * AndroidCodeStudio is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils;

import com.tom.rv2ide.buildinfo.BuildInfo;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 不随安装包分发、首次使用时才下载的组件。
 *
 * <p>组件放在 Release 的附件里，用一个与 app 版本无关的专门 tag：GitHub 上是本项目仓库，
 * Gitee 上是 acs-lsp-mirror（主仓库的附件配额已经满了，2026-12-01 实测传不进去）。
 * 源的顺序按渠道由 [MirrorSources#orderedBases] 决定（常规版 GitHub 优先、CN 版 Gitee
 * 优先；探测不通的源被跳过）。每个组件在这里钉死 sha256，下载来的内容对不上就
 * 不落位，所以镜像被劫持或缓存了坏文件都不会被用上。
 *
 * <p>发布或更新组件用 {@code tools/publish-optional-components.ps1}；换文件后把新的 sha256 填回这里。
 */
public final class ReleaseAssets {

  /** 一个组件：Release 附件的文件名，以及钉住的 sha256。 */
  public static final class Asset {
    public final String fileName;
    public final String sha256;
    /**
     * 多片资产：按顺序下载这些分片、拼接后与 {@link #sha256} 比对。
     *
     * <p>只用于超过镜像站单附件上限的文件（Gitee 100 MB），单文件组件为空。
     */
    public final String[] partFileNames;

    /**
     * 该资产所在的 Gitee 仓库名；{@code null} 表示默认镜像仓库 {@code android-acs-mirror}。
     *
     * <p>主镜像仓库的附件配额接近用满，大体积新组件放专用/主仓库（与 GitHub 主仓库上的
     * 同名 tag 资产保持同名同内容）。GitHub 侧始终取主仓库的 Release。
     */
    public final String giteeRepo;

    // 包内可见：同包的测试要自带哈希。
    Asset(String fileName, String sha256) {
      this(fileName, sha256, null, null);
    }

    Asset(String fileName, String sha256, String[] partFileNames) {
      this(fileName, sha256, partFileNames, null);
    }

    Asset(String fileName, String sha256, String[] partFileNames, String giteeRepo) {
      this.fileName = fileName;
      this.sha256 = sha256;
      this.partFileNames = partFileNames == null ? new String[0] : partFileNames.clone();
      this.giteeRepo = giteeRepo == null || giteeRepo.isEmpty() ? null : giteeRepo;
    }

    /** 单文件资产，Gitee 侧放到指定仓库（GitHub 侧仍是主仓库）。 */
    public static Asset inGiteeRepo(String fileName, String sha256, String giteeRepo) {
      return new Asset(fileName, sha256, null, giteeRepo);
    }

    public boolean isMultipart() {
      return partFileNames.length > 0;
    }
  }

  /** 下载进度：已收到的字节数与总字节数；服务器没给长度时 {@code total} 为 -1。 */
  public interface Progress {
    void onProgress(long read, long total);

    /**
     * 连接已建立、开始传输时调用一次，带上这个源给出的信息。
     *
     * <p>默认空实现：只关心百分比的调用方（如更新下载）不用改。需要在日志里展示
     * 「从哪个源下载、文件多大」的调用方实现它。
     *
     * @param host 源的主机名
     * @param fileName 资产名
     * @param total 服务器声明的总字节数；未声明时为 -1
     * @param connectMs 从发起连接到拿到响应的耗时
     */
    default void onSource(String host, String fileName, long total, long connectMs) {}
  }

  /** Release 的 tag。组件有任何更新都发新 tag 并改这里，旧附件保持不动。 */
  private static final String RELEASE_TAG = "components-v1";

  /**
   * 各下载源的前缀，按尝试顺序排列，已拼上 [RELEASE_TAG]。
   *
   * <p>顺序与跳过规则见 {@link MirrorSources#orderedBases()}（常规版 GitHub 直连 →
   * Gitee → GitHub 转发站，CN 版 Gitee 优先；探测不通的源被跳过）。
   *
   * <p>注意 [MirrorSources#orderedBases] 给出的前缀只到 {@code /releases/download}，
   * 而本类的 base 约定包含 tag——必须在这里补上，否则请求的地址缺少 tag，三个源全部 404
   * （2026-12-11 实机：CMake 4.5.1 安装时踩到）。
   *
   * <p>每次调用现取而不用 static final 实例：探测结果带缓存，会随网络变化。
   */
  private static ReleaseAssets defaultInstance(Asset asset) {
    return new ReleaseAssets(defaultBases(asset).toArray(new String[0]));
  }

  /**
   * 默认的下载源前缀（已带 tag），按尝试顺序。包内可见：测试钉住「每个前缀都必须带 tag」。
   */
  static List<String> defaultBases() {
    return defaultBases(null);
  }

  /** 指定资产的下载源前缀；资产登记了专用 Gitee 仓库时，Gitee 侧替换为该仓库。 */
  static List<String> defaultBases(Asset asset) {
    String giteeRepo = asset == null ? null : asset.giteeRepo;
    List<String> ordered = giteeRepo == null
        ? MirrorSources.orderedBases()
        : MirrorSources.orderedBases(MirrorSources.giteeReleaseBase(giteeRepo));
    List<String> bases = new ArrayList<>();
    for (String base : ordered) {
      bases.add(base + "/" + RELEASE_TAG);
    }
    return bases;
  }

  /**
   * r2 引擎组件包：radare2 + r2ghidra + 处理器规格（arm64），由
   * {@code tools/r2-bundle/build.sh} 产出。sha256 是那个脚本最后打印的值。
   */
  public static final Asset R2_ENGINE =
      new Asset("acs-r2-6.2.6-arm64-v8a.zip", "80dc0a5168e08737ca582b0bb38e3008035922ded378f834b561f928c7760a42");

  /** uiautomator2 3.7.0 自带的 server 端，供 Shizuku 启动的 u2 server 加载。 */
  public static final Asset U2_JAR =
      new Asset("u2.jar", "0b74e83c55f443539a9f76f5ce023a51466b764b1100e4097a897053fdfc0eb6");

  /** Material 图标库，图标选择器用。 */
  public static final Asset M3_ICONS =
      new Asset("icons.zip", "6bd67e8d5c470cc838ea31ded41c17fbd614c1f0cc0d9f5523d23879ac3c385c");

  /**
   * jadx 1.5.1 的 fat jar（反编译 Java 源码，apk_decompile 用）。
   *
   * <p>整体 127 MB，超过 Gitee 单附件 100 MB 的上限，所以拆成两片发布；下载后拼接再校验整体
   * sha256。文件名带版本：升级时换文件名，旧版本目录随安装清理。
   */
  public static final Asset JADX =
      new Asset(
          "jadx-1.5.1-all.jar",
          "dc717e51c08d31a66357933c8d4896755d7c4939745e03aefd02427041f9aa53",
          new String[] {"jadx-1.5.1-all.jar.part1", "jadx-1.5.1-all.jar.part2"});

  /** apktool 2.9.3（解包/回编译，apk_resources 与 apk_build 用）。 */
  public static final Asset APKTOOL =
      new Asset(
          "apktool-2.9.3.jar",
          "7956eb04194300ce0d0a84ad18771eebc94b89fb8d1ddcce8ea4c056818646f4");

  /**
   * aapt2 36.0.0（AArch64）：“内置 aapt2”里的按需下载版本。
   *
   * <p>37.0.0 随 APK 打包、34.0.4 是最终回退；36.0.0 只在用户明确选择时下载。文件与独立
   * Release {@code aapt2-36.0.0} 里的同名附件一致，放进 components-v1 是为了复用同一套
   * Gitee → GitHub 回退与 sha256 校验。
   */
  public static final Asset AAPT2_36 =
      new Asset(
          "aapt2-36.0.0-aarch64",
          "dba2b602107ba2325af43a20c0651c169cabdbdd6ce41d2b331df31c5ef77493");

  /** ARM64 可选 CMake，按 {@code tools/cmake-bundle/build.sh} 构建。 */
  public static final Asset CMAKE_451 =
      new Asset("cmake-4.5.1-android-arm64-v8a.tar.xz", "b7808a5d7c78117180c796bb6480c0f0358ec04ca42e1dfa2307617870f88bd4");

  /**
   * Quick Build 编译 daemon 的完整运行期依赖（阶段 1 方案 A，不依赖设备 Gradle，约 62 MB，
   * 主要是 kotlin-compiler-embeddable）。
   *
   * <p>不随 APK 打包，首次使用 Quick Build 时按需下载并校验 sha256；由
   * {@code :quickbuild:daemon:quickBuildDaemonZip} 产出。Gitee 侧放主仓库 android-acs
   * （主镜像仓库 android-acs-mirror 配额接近用满）。更新 daemon 时换新文件名并更新摘要，
   * 旧附件保持不动——旧版 app 还钉着旧名字与旧 sha256。
   */
  public static final Asset QUICKBUILD_DAEMON =
      Asset.inGiteeRepo(
          "quickbuild-daemon-v1.zip",
          "5fa3db03be333c76d90ccdba7600ee479740b933e1a295eaf02e56c76440f1ef",
          "android-acs");

  /**
   * GitHub CLI（gh）官方静态构建：仅解包中的 {@code bin/gh} 与 LICENSE。
   *
   * <p>只在 proot Ubuntu（glibc）里可用——官方 Go 静态构建在 Android bionic 沙箱里缺
   * {@code /etc/resolv.conf} 与 CA 路径，Android 11+ 还会因 {@code faccessat2} 触发
   * seccomp SIGSYS（详见 {@code docs/gh-cli-integration-study.md}）。按进程位数选包：
   * 64 位进程用 arm64、32 位进程（v7a 包 / armhf rootfs）用 armv6。
   *
   * <p>不随 APK 打包，由 {@code GhCliInstaller} 在 AI 首次调用或工具管理页下载；Gitee 侧放
   * 主仓库 android-acs（主镜像仓库配额接近用满）。升级时换文件名并更新 sha256，旧附件不动。
   */
  public static final Asset GH_CLI_ARM64 =
      Asset.inGiteeRepo(
          "gh_2.108.0_linux_arm64.tar.gz",
          "46bb1b078dc84ce817b6a14dc1eeb3e1d7c7e6c16f61a84b73ed8a2f4466df02",
          "android-acs");

  /** 32 位 ARM（armv6，兼容 armv7/armhf rootfs）的 gh 官方静态构建。 */
  public static final Asset GH_CLI_ARMV6 =
      Asset.inGiteeRepo(
          "gh_2.108.0_linux_armv6.tar.gz",
          "f29480e946c6db6033b9da3ef9e335a123047db7f8b5093b01a742801d876460",
          "android-acs");

  private static final long CONNECT_TIMEOUT_MS = 15_000L;
  private static final long READ_TIMEOUT_MS = 60_000L;
  private static final long PROGRESS_INTERVAL_MS = 300L;

  // 运行期拼接，避免把版本号内联进本类（07a P6 / ADR 0012：易变元数据不进入 ABI）。
  private static String userAgent() {
    return "AndroidCodeStudio/" + BuildInfo.VERSION_NAME;
  }

  private static final Logger LOG = LoggerFactory.getLogger(ReleaseAssets.class);
  /** 同一个目标文件的并发请求只下载一次。 */
  private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

  private final List<String> bases;

  /** @param bases 下载地址的前缀，按尝试顺序排列 */
  ReleaseAssets(String... bases) {
    this.bases = Collections.unmodifiableList(Arrays.asList(bases));
  }

  /**
   * 确保组件已在 {@code target}：文件在且校验通过就直接用，否则下载、校验，再替换到位。
   *
   * @param progress 可为 null
   * @param cancelled 可为 null；为 true 时中止下载并抛 {@link InterruptedIOException}
   * @throws IOException 所有下载地址都失败、内容校验不过，或写文件失败；此时 target 不会被改动
   */
  public static File ensure(
      Asset asset, File target, Progress progress, BooleanSupplier cancelled) throws IOException {
    return defaultInstance(asset).ensureInstalled(asset, target, progress, cancelled);
  }

  /**
   * 只下载并校验，返回落在 {@code workDir} 里的文件，由调用方删除。还要自己解压或安排落位的组件用这个。
   */
  public static File download(
      Asset asset, File workDir, Progress progress, BooleanSupplier cancelled) throws IOException {
    return defaultInstance(asset).fetch(asset, workDir, progress, cancelled);
  }

  /** 文件的 sha256（小写十六进制）；读不了时返回空串。 */
  public static String sha256(File file) {
    if (file == null || !file.isFile()) {
      return "";
    }
    try (InputStream in = new FileInputStream(file)) {
      return sha256(in);
    } catch (Exception e) {
      return "";
    }
  }

  private static String sha256(InputStream in) throws Exception {
    MessageDigest digest = MessageDigest.getInstance("SHA-256");
    byte[] buffer = new byte[64 * 1024];
    int read;
    while ((read = in.read(buffer)) != -1) {
      digest.update(buffer, 0, read);
    }
    StringBuilder hex = new StringBuilder(64);
    for (byte b : digest.digest()) {
      hex.append(Character.forDigit((b >> 4) & 0xF, 16));
      hex.append(Character.forDigit(b & 0xF, 16));
    }
    return hex.toString();
  }

  File ensureInstalled(
      Asset asset, File target, Progress progress, BooleanSupplier cancelled) throws IOException {
    File absolute = target.getAbsoluteFile();
    synchronized (LOCKS.computeIfAbsent(absolute.getPath(), key -> new Object())) {
      if (absolute.isFile() && asset.sha256.equalsIgnoreCase(sha256(absolute))) {
        return absolute;
      }
      File dir = absolute.getParentFile();
      if (!dir.isDirectory() && !dir.mkdirs()) {
        throw new IOException("无法创建目录 " + dir);
      }
      File part = fetch(asset, dir, progress, cancelled);
      try {
        try {
          Files.move(part.toPath(), absolute.toPath(), StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
          // 外部存储（sdcardfs/FUSE）不支持原子重命名：退回普通移动，内容已经校验过。
          Files.move(part.toPath(), absolute.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
      } finally {
        //noinspection ResultOfMethodCallIgnored
        part.delete();
      }
      return absolute;
    }
  }

  /** 依次试各个下载地址；全部失败时抛出最后一个原因。 */
  File fetch(Asset asset, File workDir, Progress progress, BooleanSupplier cancelled)
      throws IOException {
    if (!workDir.isDirectory() && !workDir.mkdirs()) {
      throw new IOException("无法创建目录 " + workDir);
    }
    IOException last = null;
    for (String base : bases) {
      File part = new File(workDir, asset.fileName + ".part");
      // 每次尝试都记一条：成功的那次也要留下「用的是哪个源」，否则日志里只有失败换源的记录，
      // 无法正面确认组件是从哪里下载的（实机验证 CMake 4.5.1 时因此只能靠推断）。
      LOG.info("Downloading {} from {}", asset.fileName, base);
      try {
        if (asset.isMultipart()) {
          copyParts(base, asset, part, progress, cancelled);
        } else {
          copy(new URL(base + "/" + asset.fileName), part, progress, cancelled);
        }
        String actual = sha256(part);
        if (!asset.sha256.equalsIgnoreCase(actual)) {
          throw new IOException(
              asset.fileName + " 校验失败：sha256 应为 " + asset.sha256 + "，实际 " + actual);
        }
        LOG.info("Downloaded {} from {} ({} bytes, sha256 verified)", asset.fileName, base, part.length());
        return part;
      } catch (InterruptedIOException e) {
        //noinspection ResultOfMethodCallIgnored
        part.delete();
        if (isCancellation(e)) {
          // 用户取消：换地址也没用。
          throw e;
        }
        // SocketTimeoutException 也继承 InterruptedIOException：它是单源连接/读取超时，
        // 必须按普通下载失败换下一个源，不能中止整个多源回退（2026-12-20 黑鲨实测
        // GitHub 直连读超时被当成取消，导致跳过 Gitee 直接失败）。
        last = e;
        LOG.warn("Download of {} from {} timed out: {}", asset.fileName, base, e.toString());
      } catch (IOException | RuntimeException e) {
        //noinspection ResultOfMethodCallIgnored
        part.delete();
        last = e instanceof IOException ? (IOException) e : new IOException(e);
        LOG.warn("Download of {} from {} failed: {}", asset.fileName, base, e.toString());
      }
    }
    throw last != null ? last : new IOException(asset.fileName + " 没有可用的下载地址");
  }

  /** 用户取消抛出的 InterruptedIOException 应中止换源；SocketTimeoutException 不算取消。 */
  static boolean isCancellation(InterruptedIOException e) {
    return !(e instanceof java.net.SocketTimeoutException);
  }

  /**
   * 多片资产：逐片下载并拼接到 {@code target}，进度按整体字节数报告。
   *
   * <p>每片先落到临时文件，下载完再追加进目标：中途失败只需删目标与临时文件，
   * 不会把半片当成完整片。
   */
  private static void copyParts(
      String base, Asset asset, File target, Progress progress, BooleanSupplier cancelled)
      throws IOException {
    long received = 0;
    try (OutputStream out =
        new java.io.BufferedOutputStream(new FileOutputStream(target))) {
      for (String partName : asset.partFileNames) {
        File piece = File.createTempFile("acs-part-", ".bin", target.getParentFile());
        try {
          long baseOffset = received;
          copy(
              new URL(base + "/" + partName),
              piece,
              progress == null
                  ? null
                  : new Progress() {
                    @Override public void onProgress(long read, long total) {
                      progress.onProgress(baseOffset + read, total > 0 ? baseOffset + total : -1);
                    }

                    // 每一片都带自己的源信息行（分片是逐片下载的，大小不能按整体报）。
                    @Override public void onSource(
                        String host, String fileName, long total, long connectMs) {
                      progress.onSource(host, fileName, total, connectMs);
                    }
                  },
              cancelled);
          received += piece.length();
          try (InputStream in = new FileInputStream(piece)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) {
              out.write(buffer, 0, read);
            }
          }
        } finally {
          //noinspection ResultOfMethodCallIgnored
          piece.delete();
        }
      }
    }
  }

  private static void copy(
      URL url, File part, Progress progress, BooleanSupplier cancelled) throws IOException {
    copy(url, part, progress, cancelled, null);
  }

  private static void copy(
      URL url, File part, Progress progress, BooleanSupplier cancelled, Request request)
      throws IOException {
    String host = url.getHost();
    String path = url.getPath();
    // 资产名取 URL 的最后一段：分片的本地文件是临时名，从文件名取不到真实名字
    String fileName = path.substring(path.lastIndexOf('/') + 1);
    long connectStart = System.currentTimeMillis();
    if (request != null) {
      try (okhttp3.Response response = request.open(url, 8000, 15000)) {
        if (response.code() != 200) throw new IOException("HTTP " + response.code());
        long total = response.body().contentLength();
        notifySource(progress, host, fileName, total, connectStart);
        copyBody(response.body().byteStream(), total, part, progress, null, request);
      }
      return;
    }
    HttpURLConnection connection = (HttpURLConnection) url.openConnection();
    connection.setConnectTimeout((int) CONNECT_TIMEOUT_MS);
    connection.setReadTimeout((int) READ_TIMEOUT_MS);
    connection.setRequestProperty("User-Agent", userAgent());
    try {
      int code = connection.getResponseCode();
      if (code < 200 || code >= 300) throw new IOException("HTTP " + code);
      long total = connection.getContentLengthLong();
      notifySource(progress, host, fileName, total, connectStart);
      copyBody(connection.getInputStream(), total, part, progress, cancelled, null);
    } finally {
      connection.disconnect();
    }
  }

  private static void notifySource(
      Progress progress, String host, String fileName, long total, long connectStart) {
    if (progress != null) {
      progress.onSource(host, fileName, total, System.currentTimeMillis() - connectStart);
    }
  }

  /** 字节数写成用户易读的形式：不足 1MB 用 KB，否则用 MB/GB；负数表示服务器未声明。 */
  public static String sizeText(long bytes) {
    if (bytes < 0) return "大小未知";
    if (bytes < 1024) return bytes + " B";
    if (bytes < 1024 * 1024) return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
    if (bytes < 1024L * 1024 * 1024) {
      return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024);
    }
    return String.format(java.util.Locale.US, "%.2f GB", bytes / 1024.0 / 1024 / 1024);
  }

  /** 秒数写成「y 秒」或「x 分 y 秒」。 */
  public static String durationText(long seconds) {
    return seconds < 60 ? seconds + " 秒" : seconds / 60 + " 分 " + seconds % 60 + " 秒";
  }

  private static void copyBody(InputStream input, long total, File part, Progress progress,
      BooleanSupplier cancelled, Request request) throws IOException {
    long read = 0;
    long reportedAt = System.currentTimeMillis();
    // 停滞/过慢判定与 MirrorSources 同一套（滴速立即换源、爬行 45 秒换源）：
    // 本类走的是 CMake/aapt2 等组件的下载路径，转发站滴速时只靠 60s 读超时
    // 会让用户白等——实机见过 95MB 的包挂十几分钟。
    StallWatch stall = new StallWatch();
    stall.start();
    try (InputStream in = input; OutputStream out = new FileOutputStream(part)) {
      byte[] buffer = new byte[64 * 1024];
      int count;
      while ((count = in.read(buffer)) != -1) {
        if (request != null) request.check();
        out.write(buffer, 0, count);
        read += count;
        String stallReason = stall.advance(count);
        if (stallReason != null) throw new IOException(stallReason);
        if (request != null && read > 1024L * 1024 * 1024) throw new IOException("更新包超过大小上限");
        long now = System.currentTimeMillis();
        if (progress != null && now - reportedAt >= PROGRESS_INTERVAL_MS) {
          reportedAt = now;
          progress.onProgress(read, total);
        }
        if (cancelled != null && cancelled.getAsBoolean()) throw new InterruptedIOException("下载已取消");
      }
    }
    if (read == 0 || (total >= 0 && read != total)) throw new IOException("下载文件为空或长度不完整");
    if (request != null) request.check();
    // 结尾这一次不带节流：否则 100% 的行可能被 3 秒节流吞掉，日志停在 97% 就跳去解压。
    if (progress != null) progress.onProgress(read, total);
  }

  /** 更新请求有整体预算与主动断开，取消不会被当成可换源的网络错误。 */
  public static final class Request implements AutoCloseable {
    private final BooleanSupplier cancelled;
    private final long deadline;
    private final boolean localTest;
    private static final okhttp3.OkHttpClient CLIENT = new okhttp3.OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build();
    private volatile okhttp3.Call active;
    private final java.util.concurrent.ScheduledExecutorService watcher;

    public Request(BooleanSupplier cancelled, long budgetMs) {
      this(cancelled, budgetMs, false);
    }

    Request(BooleanSupplier cancelled, long budgetMs, boolean localTest) {
      this.cancelled = cancelled;
      this.deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(budgetMs);
      this.localTest = localTest;
      watcher = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "acs-update-cancel");
        thread.setDaemon(true);
        return thread;
      });
      watcher.scheduleWithFixedDelay(() -> {
        if (isCancelled() || System.nanoTime() >= deadline) {
          okhttp3.Call call = active;
          if (call != null) call.cancel();
        }
      }, 100, 100, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private boolean isCancelled() {
      return Thread.currentThread().isInterrupted() || (cancelled != null && cancelled.getAsBoolean());
    }

    public void check() throws IOException {
      if (isCancelled()) throw new java.util.concurrent.CancellationException("更新已取消");
      if (System.nanoTime() >= deadline) throw new java.net.SocketTimeoutException("更新请求超过总时间预算");
    }

    private void validate(URL url) throws IOException {
      String host = url.getHost().toLowerCase(java.util.Locale.ROOT);
      boolean loopback = localTest && "http".equals(url.getProtocol()) && "127.0.0.1".equals(host);
      boolean hostAllowed = Arrays.asList("github.com", "raw.githubusercontent.com",
          "release-assets.githubusercontent.com", "objects.githubusercontent.com", "gitee.com",
          "cdn.jsdelivr.net", "gh-proxy.com", "ghproxy.net").contains(host)
          || host.endsWith(".gitee.com") || host.endsWith(".giteeusercontent.com")
          || host.endsWith(".gh-proxy.com") || host.endsWith(".ghproxy.net");
      if ((!loopback && (!"https".equals(url.getProtocol()) || !hostAllowed
              || (url.getPort() != -1 && url.getPort() != 443)))
          || url.getUserInfo() != null || url.getRef() != null) {
        throw new IOException("更新重定向地址不在允许的 HTTPS 下载源内");
      }
    }

    private okhttp3.Response open(URL url, int connectMs, int readMs) throws IOException {
      for (int redirect = 0; redirect <= 5; redirect++) {
        check();
        validate(url);
        long remainingMs = Math.max(1, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
        okhttp3.OkHttpClient client = CLIENT.newBuilder()
            .connectTimeout(Math.min(connectMs, remainingMs), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(Math.min(readMs, remainingMs), java.util.concurrent.TimeUnit.MILLISECONDS)
            .callTimeout(remainingMs, java.util.concurrent.TimeUnit.MILLISECONDS).build();
        okhttp3.Call call = client.newCall(new okhttp3.Request.Builder().url(url)
            .header("User-Agent", userAgent()).header("Accept-Encoding", "identity").build());
        active = call;
        okhttp3.Response response = null;
        try {
          response = call.execute();
          check();
          int code = response.code();
          if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
            String location = response.header("Location");
            if (location == null) throw new IOException("重定向缺少目标地址");
            url = new URL(url, location);
            response.close();
          } else {
            return response;
          }
        } catch (IOException | RuntimeException e) {
          if (response != null) response.close();
          call.cancel();
          check();
          throw e;
        }
      }
      throw new IOException("更新下载重定向过多");
    }

    public String readText(String url, int maxBytes) throws IOException {
      // 清单较小，单源尽快让出预算，避免静默检查全耗在第一个不可达源。
      try (okhttp3.Response response = open(new URL(url), 1500, 1500)) {
        if (response.code() != 200) throw new IOException("HTTP " + response.code());
        long length = response.body().contentLength();
        if (length > maxBytes) throw new IOException("更新清单或说明超过大小上限");
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        try (InputStream input = response.body().byteStream()) {
          byte[] buffer = new byte[8192];
          int count;
          while ((count = input.read(buffer)) != -1) {
            check();
            if (output.size() + count > maxBytes) throw new IOException("更新正文超过大小上限");
            output.write(buffer, 0, count);
          }
        }
        check();
        if (output.size() == 0 || (length >= 0 && output.size() != length)) {
          throw new IOException("更新正文为空或不完整");
        }
        return new String(output.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
      } catch (IOException e) {
        check();
        throw e;
      }
    }

    @Override public void close() {
      watcher.shutdownNow();
      okhttp3.Call call = active;
      if (call != null) call.cancel();
    }
  }

  public interface FileVerifier {
    void verify(File file) throws IOException;
  }

  /** 每个候选独立下载、完整校验；返回唯一临时 APK，调用方负责安装或清理。 */
  public static File downloadUpdate(List<UpdateSources.Source> sources, File workDir,
      Progress progress, Request request, FileVerifier verifier) throws IOException {
    if (!workDir.isDirectory() && !workDir.mkdirs()) throw new IOException("无法创建更新目录");
    List<String> failures = new java.util.ArrayList<>();
    for (UpdateSources.Source source : sources) {
      request.check();
      File whole = File.createTempFile("acs-update-", ".apk", workDir);
      boolean accepted = false;
      try {
        if (source.parts.size() == 1) {
          copy(new URL(source.parts.get(0)), whole, progress, null, request);
        } else {
          long completed = 0;
          try (OutputStream output = new java.io.BufferedOutputStream(new FileOutputStream(whole))) {
            for (String url : source.parts) {
              File piece = File.createTempFile("acs-update-part-", ".tmp", workDir);
              long offset = completed;
              try {
                copy(new URL(url), piece, progress == null ? null
                    : (read, total) -> progress.onProgress(offset + read, -1), null, request);
                completed += piece.length();
                if (completed > 1024L * 1024 * 1024) throw new IOException("更新包超过大小上限");
                try (InputStream input = new FileInputStream(piece)) {
                  byte[] buffer = new byte[64 * 1024];
                  int count;
                  while ((count = input.read(buffer)) != -1) {
                    request.check();
                    output.write(buffer, 0, count);
                  }
                }
              } finally { piece.delete(); }
            }
          }
        }
        request.check();
        if (source.sha256 != null && !source.sha256.equalsIgnoreCase(sha256(whole))) {
          throw new IOException("更新包 SHA-256 不匹配");
        }
        verifier.verify(whole);
        request.check();
        accepted = true;
        return whole;
      } catch (IOException e) {
        request.check();
        failures.add(new URL(source.parts.get(0)).getHost() + "：" + e.getMessage());
      } finally {
        if (!accepted) whole.delete();
      }
    }
    throw new IOException("已尝试的更新源均失败：\n" + String.join("\n", failures));
  }
}
