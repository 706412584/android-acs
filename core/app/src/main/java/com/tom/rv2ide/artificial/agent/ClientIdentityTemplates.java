/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 服务商编辑页的「客户端身份」请求头模板与出站头解析。
 *
 * <p>移植自 cc-haha 的 {@code src/shared/clientIdentityTemplates.ts} 与
 * {@code src/server/proxy/upstreamHeaders.ts}。背景：一些中转网关只放行特定编程客户端
 * （例如 zzzcoding 依据 {@code originator: codex_cli_rs} +
 * {@code X-Codex-Beta-Features} 判定 Codex 官方客户端），而手写整套身份头容易漏项，
 * 或把 {@code User-Agent} 写成别的大小写导致同一 header 被发两次。
 *
 * <p>本类提供：
 *
 * <ul>
 *   <li>整套客户端身份头模板（Claude Code CLI / Codex CLI / OpenCode）；
 *   <li>从已保存的请求头文本反识别模板，并提示旧版本模板（stale）；
 *   <li>把模板合并进已有请求头（保留用户自加的行，同名行覆盖）；
 *   <li>轮换 Codex 模板的 session id（四条 id 行一起改）；
 *   <li>出站前替换 {@code $SESSION_ID} / {@code $VERSION} 占位符，并过滤凭据/分帧类保留头。
 * </ul>
 *
 * <p>模板只是填表助手，不是单独的持久化模式：保存下来的仍是普通请求头文本
 * （ACS 的 {@code ProviderConfig.extraHeaders}）。模板里的 User-Agent 行会随请求头文本保存，
 * 出站时覆盖单独的 userAgent 字段。纯 Java、无 Android 依赖，可 JVM 单测。
 */
public final class ClientIdentityTemplates {

  /** Claude Code CLI 兼容版本（与 cc-haha 同源常量，两边同步更新）。 */
  public static final String CLAUDE_CODE_COMPAT_VERSION = "2.1.321";

  /**
   * Codex 模板上报的 CLI 版本。
   *
   * <p>需要跟随 @openai/codex 发布；网关会在拒绝未知客户端之前先拒绝过期版本。
   * cc-haha 侧由测试钉住「不得低于官方登录路径的版本下限」，这里沿用同一取值。
   */
  public static final String CODEX_IDENTITY_TEMPLATE_VERSION = "0.174.0";

  /** Codex 模板 id 行使用的占位符；出站时按会话 id 派生。 */
  public static final String SESSION_ID_PLACEHOLDER = "$SESSION_ID";
  /** 出站时可替换为应用版本号的占位符。 */
  public static final String VERSION_PLACEHOLDER = "$VERSION";

  /** OpenCode 模板的 UA 前缀（ACS 自己的标识，不冒充官方客户端）。 */
  private static final String APP_USER_AGENT_PREFIX = "AndroidCodeStudio";

  /** 客户端身份模板种类；{@code id} 与 cc-haha 下拉值保持一致。 */
  public enum IdentityTemplate {
    CUSTOM("custom"),
    CLAUDE_CODE("claude-code"),
    CODEX("codex"),
    OPENCODE("opencode");

    private final String id;

    IdentityTemplate(String id) {
      this.id = id;
    }

    public String getId() {
      return id;
    }

    public static IdentityTemplate fromId(String value) {
      if (value == null) {
        return CUSTOM;
      }
      String normalized = value.trim();
      for (IdentityTemplate template : values()) {
        if (template.id.equalsIgnoreCase(normalized)
            || template.name().equalsIgnoreCase(normalized)) {
          return template;
        }
      }
      return CUSTOM;
    }
  }

  /** 已保存请求头来自旧版本模板时的提示信息。 */
  public static final class StaleIdentity {
    private final IdentityTemplate template;
    private final String savedVersion;

    StaleIdentity(IdentityTemplate template, String savedVersion) {
      this.template = template;
      this.savedVersion = savedVersion;
    }

    public IdentityTemplate getTemplate() {
      return template;
    }

    public String getSavedVersion() {
      return savedVersion;
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof StaleIdentity)) {
        return false;
      }
      StaleIdentity that = (StaleIdentity) other;
      return template == that.template
          && (savedVersion == null
              ? that.savedVersion == null
              : savedVersion.equals(that.savedVersion));
    }

    @Override
    public int hashCode() {
      return 31 * template.hashCode() + (savedVersion == null ? 0 : savedVersion.hashCode());
    }

    @Override
    public String toString() {
      return "StaleIdentity{template=" + template + ", savedVersion='" + savedVersion + "'}";
    }
  }

  // 正则与 cc-haha 保持一致，但单行段用 [ \t] 而非 \s：
  // Java 的 \s 会匹配换行，MULTILINE 下可能跨行吞掉下一行。
  private static final Pattern CODEX_ORIGINATOR_LINE =
      Pattern.compile(
          "^originator:[ \\t]*codex_cli_rs[ \\t]*$",
          Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern CODEX_EXCLUDE_LINE =
      Pattern.compile("^x-codex-exclude:[ \\t]*\\S+", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern CODEX_THREAD_LINE =
      Pattern.compile("^thread-id:[ \\t]*\\S+", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern OPENCODE_SESSION_LINE =
      Pattern.compile(
          "^x-opencode-session:[ \\t]*\\S+", Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern CLAUDE_CODE_NAME_LINE =
      Pattern.compile(
          "^X-Client-Name:[ \\t]*Claude Code[ \\t]*$",
          Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern CLAUDE_CODE_UA_LINE =
      Pattern.compile(
          "^User-Agent:[ \\t]*claude-cli/(\\S+)[ \\t]+\\(external, cli\\)[ \\t]*$",
          Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern CODEX_UA_LINE =
      Pattern.compile(
          "^User-Agent:[ \\t]*codex_cli_rs/(\\S+)[ \\t]+\\(Windows 11; x86_64\\)[ \\t]+xterm-256color[ \\t]*$",
          Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);
  private static final Pattern OPENCODE_UA_LINE =
      Pattern.compile(
          "^User-Agent:[ \\t]*" + APP_USER_AGENT_PREFIX + "/(\\S+)[ \\t]*$",
          Pattern.CASE_INSENSITIVE | Pattern.MULTILINE);

  /** Codex 模板使用的 session 头名，以及旧版本/旧捕获里的下划线写法。 */
  private static final Set<String> CODEX_SESSION_HEADER_NAMES =
      Collections.unmodifiableSet(new HashSet<>(Arrays.asList("session-id", "session_id")));

  /**
   * 预设/模板头里绝不能覆写的头：它们描述代理↔上游这一跳的分帧或凭据，
   * 允许覆写要么破坏请求，要么静默改掉凭据。与 cc-haha 的 BLOCKED_UPSTREAM_HEADERS 一致。
   */
  private static final Set<String> BLOCKED_HEADERS =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "authorization",
                  "x-api-key",
                  "api-key",
                  "x-goog-api-key",
                  "x-amz-security-token",
                  "host",
                  "content-type",
                  "content-length",
                  "connection")));

  private ClientIdentityTemplates() {}

  /**
   * Claude Code CLI 的身份头集合（CLI 自身在每个模型请求里带的 UA + 客户端名/版本）。
   * {@code x-app} 与会话 id 属于传输内部字段，故意不放进模板。
   */
  public static String claudeCodeIdentityHeaders() {
    return "User-Agent: claude-cli/"
        + CLAUDE_CODE_COMPAT_VERSION
        + " (external, cli)\n"
        + "X-Client-Name: Claude Code\n"
        + "X-Client-Version: "
        + CLAUDE_CODE_COMPAT_VERSION;
  }

  /**
   * Codex CLI 的整套身份头（网关白名单官方 Codex 客户端时校验）。
   *
   * <p>头名/取值对齐 openai/codex {@code codex-rs} 0.174.0 实际发送的 Responses 请求头：
   *
   * <ul>
   *   <li>{@code session-id}（连字符）：CLI 自 #22193 起不再发下划线写法，部分代理会拒绝
   *       下划线请求头；zzzcoding 的客户端检查读的就是这个头。
   *   <li>{@code thread-id} / {@code x-client-request-id} / {@code x-codex-window-id}：
   *       与 session-id 同一个每会话 UUID。
   *   <li>{@code x-codex-exclude} / {@code x-codex-exclude-stream-fields}：
   *       无条件发送的固定值；未知上游会忽略。
   *   <li>{@code x-openai-internal-codex-responses-lite: true}：响应字段退订标记。
   * </ul>
   *
   * <p>id 行使用 {@code $SESSION_ID} 占位符：出站时由 ACS 用当前会话 id 替换，
   * 使每个对话对网关都是独立 Codex 会话（按会话计配额时分开计算）。
   * 用户若想固定 id，用 {@link #rotateCodexSessionId(String, String)} 轮换会写入字面 UUID。
   */
  public static String codexIdentityHeaders() {
    return String.join(
        "\n",
        "User-Agent: codex_cli_rs/"
            + CODEX_IDENTITY_TEMPLATE_VERSION
            + " (Windows 11; x86_64) xterm-256color",
        "originator: codex_cli_rs",
        "OpenAI-Beta: responses=experimental",
        "X-Codex-Beta-Features: remote_compaction_v2",
        "x-codex-exclude: tools,usage.attribution",
        "x-codex-exclude-stream-fields: delta.sequence_number,reasoning.added.encrypted_content",
        "x-openai-internal-codex-responses-lite: true",
        "session-id: " + SESSION_ID_PLACEHOLDER,
        "thread-id: " + SESSION_ID_PLACEHOLDER,
        "x-client-request-id: " + SESSION_ID_PLACEHOLDER,
        "x-codex-window-id: " + SESSION_ID_PLACEHOLDER + ":0");
  }

  /**
   * OpenCode-Go 风格网关期望的身份头集合。
   *
   * <p>与 Codex 模板不同，用户请求头不会经过占位符替换（除 {@code $SESSION_ID} 外），
   * 所以应用模板时会话 id 会冻结成随机 UUID（在服务商生命周期内保持稳定）。
   */
  public static String opencodeIdentityHeaders(String appVersion, String sessionId) {
    String version =
        appVersion == null || appVersion.trim().isEmpty() ? "dev" : appVersion.trim();
    String sid = sessionId == null ? "" : sessionId.trim();
    return "User-Agent: " + APP_USER_AGENT_PREFIX + "/" + version
        + "\nx-opencode-session: " + sid;
  }

  /** 生成一个新的会话 id（Codex 轮换 / OpenCode 模板应用用）。 */
  public static String newSessionId() {
    return UUID.randomUUID().toString();
  }

  /** 探测请求（获取模型等）用的一次性会话 id，格式与 cc-haha 的 probe id 对齐。 */
  public static String probeSessionId() {
    return "acs-probe-" + UUID.randomUUID();
  }

  /** 按模板类型生成整段请求头文本；{@code CUSTOM} 返回空串。 */
  public static String headersForTemplate(
      IdentityTemplate template, String appVersion, String sessionId) {
    if (template == null) {
      return "";
    }
    switch (template) {
      case CLAUDE_CODE:
        return claudeCodeIdentityHeaders();
      case CODEX:
        return codexIdentityHeaders();
      case OPENCODE:
        return opencodeIdentityHeaders(appVersion, sessionId);
      default:
        return "";
    }
  }

  /**
   * 应用模板：把模板合并进已有请求头文本，返回合并后的文本。
   *
   * <p>{@code CUSTOM}（或 null）为无操作，原样返回已有文本（与 cc-haha 下拉行为一致：
   * 切回自定义不会清空内容）。同名行区分大小写替换，用户自己加的其他头保留。
   */
  public static String applyIdentityTemplate(
      String existingHeaders, IdentityTemplate template, String appVersion) {
    return applyIdentityTemplate(existingHeaders, template, appVersion, newSessionId());
  }

  /** 同 {@link #applyIdentityTemplate(String, IdentityTemplate, String)}，显式指定会话 id。 */
  public static String applyIdentityTemplate(
      String existingHeaders,
      IdentityTemplate template,
      String appVersion,
      String sessionId) {
    if (template == null || template == IdentityTemplate.CUSTOM) {
      return existingHeaders == null ? "" : existingHeaders;
    }
    String effectiveSessionId = sessionId;
    if (template == IdentityTemplate.OPENCODE
        && (effectiveSessionId == null || effectiveSessionId.trim().isEmpty())) {
      effectiveSessionId = newSessionId();
    }
    // 切换模板时先清掉上一套模板自己的行，避免 Claude 的 X-Client-Name 或 Codex 的
    // originator/session-id 残留成混合头集（严格校验客户端身份集的网关会拒绝）。
    // 未识别的用户自定义文本原样保留，由 mergeIdentityHeaders 合并。
    String base = stripDetectedTemplateLines(existingHeaders);
    return mergeIdentityHeaders(
        base, headersForTemplate(template, appVersion, effectiveSessionId));
  }

  private static String stripDetectedTemplateLines(String existing) {
    if (existing == null || existing.trim().isEmpty()) {
      return existing;
    }
    IdentityTemplate detected = detectIdentityTemplate(existing);
    if (detected == IdentityTemplate.CUSTOM) {
      return existing;
    }
    Set<String> names = templateHeaderNames(detected);
    if (names.isEmpty()) {
      return existing;
    }
    StringBuilder builder = new StringBuilder();
    boolean first = true;
    for (HeaderLine line : parseHeaderLines(existing)) {
      if (!line.name.isEmpty() && names.contains(line.name.toLowerCase(Locale.ROOT))) {
        continue;
      }
      if (!first) {
        builder.append('\n');
      }
      first = false;
      if (line.raw != null) {
        builder.append(line.raw);
      } else {
        builder.append(line.name).append(": ").append(line.value);
      }
    }
    return builder.toString();
  }

  /** 各模板可能写入的全部头名（含旧下划线写法与会条件出现的 Codex 头）。 */
  private static Set<String> templateHeaderNames(IdentityTemplate template) {
    Set<String> names = new HashSet<>();
    if (template == IdentityTemplate.CLAUDE_CODE) {
      Collections.addAll(names, "user-agent", "x-client-name", "x-client-version");
    } else if (template == IdentityTemplate.CODEX) {
      Collections.addAll(
          names,
          "user-agent",
          "originator",
          "openai-beta",
          "x-codex-beta-features",
          "x-codex-exclude",
          "x-codex-exclude-stream-fields",
          "x-openai-internal-codex-responses-lite",
          "session-id",
          "session_id",
          "thread-id",
          "x-client-request-id",
          "x-codex-window-id");
    } else if (template == IdentityTemplate.OPENCODE) {
      Collections.addAll(names, "user-agent", "x-opencode-session");
    }
    return names;
  }

  /** 一条解析后的头行；{@code raw != null} 表示没有冒号的畸形行，合并时原样保留。 */
  private static final class HeaderLine {
    final String name;
    final String value;
    final String raw;

    HeaderLine(String name, String value, String raw) {
      this.name = name;
      this.value = value;
      this.raw = raw;
    }
  }

  /**
   * 解析 {@code Name: Value} 文本为有序头行，第一个冒号拆分，保留畸形行原文。
   * 与 cc-haha 的 parseHeaderLines（以及服务端 parseCustomHeaderLines）规则一致。
   */
  private static List<HeaderLine> parseHeaderLines(String text) {
    List<HeaderLine> entries = new ArrayList<>();
    if (text == null) {
      return entries;
    }
    for (String line : text.split("\\r?\\n", -1)) {
      String trimmed = line.trim();
      if (trimmed.isEmpty()) {
        continue;
      }
      int colonIdx = trimmed.indexOf(':');
      if (colonIdx == -1) {
        entries.add(new HeaderLine("", "", line));
        continue;
      }
      String name = trimmed.substring(0, colonIdx).trim();
      if (name.isEmpty()) {
        continue;
      }
      entries.add(new HeaderLine(name, trimmed.substring(colonIdx + 1).trim(), null));
    }
    return entries;
  }

  private static List<HeaderLine> templateHeaderLines(IdentityTemplate template, String text) {
    if (template == IdentityTemplate.CLAUDE_CODE) {
      // Claude 集合的非 UA 行没有逐次应用值，匹配两条结构行即可在任何版本下识别。
      boolean hasName = CLAUDE_CODE_NAME_LINE.matcher(text).find();
      Matcher ua = CLAUDE_CODE_UA_LINE.matcher(text);
      if (!hasName || !ua.find()) {
        return Collections.emptyList();
      }
      String version = ua.group(1);
      return parseHeaderLines(
          "User-Agent: claude-cli/"
              + version
              + " (external, cli)\nX-Client-Name: Claude Code\nX-Client-Version: "
              + version);
    }
    if (template == IdentityTemplate.CODEX) {
      if (!CODEX_ORIGINATOR_LINE.matcher(text).find()) {
        return Collections.emptyList();
      }
      Matcher ua = CODEX_UA_LINE.matcher(text);
      if (!ua.find()) {
        return Collections.emptyList();
      }
      String version = ua.group(1);
      HeaderLine sessionEntry = null;
      for (HeaderLine line : parseHeaderLines(text)) {
        if (CODEX_SESSION_HEADER_NAMES.contains(line.name.toLowerCase(Locale.ROOT))) {
          sessionEntry = line;
          break;
        }
      }
      if (sessionEntry == null || sessionEntry.value.isEmpty()) {
        return Collections.emptyList();
      }
      boolean hasExclude = CODEX_EXCLUDE_LINE.matcher(text).find();
      boolean hasThread = CODEX_THREAD_LINE.matcher(text).find();
      List<String> lines = new ArrayList<>();
      lines.add(
          "User-Agent: codex_cli_rs/"
              + version
              + " (Windows 11; x86_64) xterm-256color");
      lines.add("originator: codex_cli_rs");
      lines.add("OpenAI-Beta: responses=experimental");
      lines.add("X-Codex-Beta-Features: remote_compaction_v2");
      if (hasExclude) {
        lines.add("x-codex-exclude: tools,usage.attribution");
      }
      if (hasThread) {
        lines.add(
            "x-codex-exclude-stream-fields: delta.sequence_number,reasoning.added.encrypted_content");
        lines.add("x-openai-internal-codex-responses-lite: true");
        lines.add("session-id: " + sessionEntry.value);
        lines.add("thread-id: " + sessionEntry.value);
        lines.add("x-client-request-id: " + sessionEntry.value);
        lines.add("x-codex-window-id: " + sessionEntry.value + ":0");
      } else {
        // 旧版集合（0.174.0 之前）：保留下划线/连字符原拼写，合并时再升级。
        lines.add(sessionEntry.name + ": " + sessionEntry.value);
      }
      return parseHeaderLines(String.join("\n", lines));
    }
    if (template == IdentityTemplate.OPENCODE) {
      if (!OPENCODE_SESSION_LINE.matcher(text).find()) {
        return Collections.emptyList();
      }
      Matcher ua = OPENCODE_UA_LINE.matcher(text);
      if (!ua.find()) {
        return Collections.emptyList();
      }
      String version = ua.group(1);
      String sessionId = null;
      for (HeaderLine line : parseHeaderLines(text)) {
        if (line.name.toLowerCase(Locale.ROOT).equals("x-opencode-session")) {
          sessionId = line.value;
          break;
        }
      }
      if (sessionId == null || sessionId.isEmpty()) {
        return Collections.emptyList();
      }
      return parseHeaderLines(
          "User-Agent: "
              + APP_USER_AGENT_PREFIX
              + "/"
              + version
              + "\nx-opencode-session: "
              + sessionId);
    }
    return Collections.emptyList();
  }

  /**
   * 尽力识别一段请求头文本来自哪个模板，供下拉回显。
   *
   * <p>结构化识别：UA 里的版本号是解析出来的而非字面比较，所以旧版本生成的集合仍能认出
   * 模板（调用方可再用 {@link #findStaleIdentityTemplate} 提示刷新）。
   * 手工改过的文本仍判定为 {@code CUSTOM}：模板自己的头集合必须完整存在（同名集合一致，
   * 允许额外的用户头），删掉或改名模板中的任一行都会降级为自定义。
   */
  public static IdentityTemplate detectIdentityTemplate(String text) {
    if (text == null || text.trim().isEmpty()) {
      return IdentityTemplate.CUSTOM;
    }
    List<HeaderLine> lines = new ArrayList<>();
    for (HeaderLine line : parseHeaderLines(text)) {
      if (!line.name.isEmpty()) {
        lines.add(line);
      }
    }
    Set<String> seenNames = new HashSet<>();
    for (HeaderLine line : lines) {
      seenNames.add(line.name.toLowerCase(Locale.ROOT));
    }
    IdentityTemplate[] order = {
      IdentityTemplate.CLAUDE_CODE, IdentityTemplate.CODEX, IdentityTemplate.OPENCODE
    };
    for (IdentityTemplate template : order) {
      List<HeaderLine> expected = templateHeaderLines(template, text);
      if (expected.isEmpty()) {
        continue;
      }
      List<String> expectedNames = new ArrayList<>();
      for (HeaderLine line : expected) {
        expectedNames.add(line.name.toLowerCase(Locale.ROOT));
      }
      // 畸形行（无冒号/无名字）不计入 lines；模板自身重复名字或已有重复头名
      // （seenNames 小于 lines）都按自定义处理，与 cc-haha 一致。
      if (lines.size() < expected.size()) {
        continue;
      }
      if (new HashSet<>(expectedNames).size() != expectedNames.size()) {
        continue;
      }
      if (seenNames.size() != lines.size()) {
        continue;
      }
      if (seenNames.containsAll(expectedNames)) {
        return template;
      }
    }
    return IdentityTemplate.CUSTOM;
  }

  /**
   * 判断文本是否属于某个模板但版本已过旧（UA 里报的版本与当前构建要生成的不同）。
   * 返回保存的旧版本号，供 UI 提示「旧版本生成，重新应用即可更新」。
   */
  public static StaleIdentity findStaleIdentityTemplate(
      String text, String currentAppVersion) {
    IdentityTemplate template = detectIdentityTemplate(text);
    if (template == IdentityTemplate.CUSTOM) {
      return null;
    }
    String savedVersion = null;
    Matcher matcher;
    if (template == IdentityTemplate.CLAUDE_CODE) {
      matcher = CLAUDE_CODE_UA_LINE.matcher(text);
      if (matcher.find()) {
        savedVersion = matcher.group(1);
      }
    } else if (template == IdentityTemplate.CODEX) {
      matcher = CODEX_UA_LINE.matcher(text);
      if (matcher.find()) {
        savedVersion = matcher.group(1);
      }
    } else {
      matcher = OPENCODE_UA_LINE.matcher(text);
      if (matcher.find()) {
        savedVersion = matcher.group(1);
      }
    }
    String currentVersion;
    if (template == IdentityTemplate.CLAUDE_CODE) {
      currentVersion = CLAUDE_CODE_COMPAT_VERSION;
    } else if (template == IdentityTemplate.CODEX) {
      currentVersion = CODEX_IDENTITY_TEMPLATE_VERSION;
    } else {
      currentVersion = currentAppVersion;
    }
    if (savedVersion == null
        || savedVersion.isEmpty()
        || currentVersion == null
        || currentVersion.isEmpty()) {
      return null;
    }
    return savedVersion.equals(currentVersion)
        ? null
        : new StaleIdentity(template, savedVersion);
  }

  /**
   * 把模板头合并进已有请求头文本（而不是整体替换）：
   * 模板每行覆盖同名旧行（大小写不敏感，与 HTTP header 折叠规则一致），并插在旧行位置；
   * 不存在的追加到末尾；模板未提及的用户头（如 {@code X-Title}）原样保留。
   *
   * <p>旧写法折叠：保存的 {@code session_id:}（0.9.12 前模板或 #22193 前的真实 CLI 捕获）
   * 视为模板的 {@code session-id:}，会被替换而不是留下两个拼写。
   */
  public static String mergeIdentityHeaders(String existing, String templateHeaders) {
    List<HeaderLine> incoming = parseHeaderLines(templateHeaders);
    if (incoming.isEmpty()) {
      return existing == null ? "" : existing;
    }
    List<HeaderLine> kept = parseHeaderLines(existing);
    Map<String, HeaderLine> pendingByName = new LinkedHashMap<>();
    for (HeaderLine entry : incoming) {
      pendingByName.put(entry.name.toLowerCase(Locale.ROOT), entry);
    }
    List<HeaderLine> out = new ArrayList<>();
    Set<String> replaced = new HashSet<>();
    for (HeaderLine entry : kept) {
      String lower = entry.name.isEmpty() ? "" : canonicalHeaderName(entry.name);
      HeaderLine replacement = lower.isEmpty() ? null : pendingByName.get(lower);
      if (!lower.isEmpty() && replacement != null) {
        out.add(replacement);
        pendingByName.remove(lower);
        replaced.add(lower);
      } else if (!lower.isEmpty() && replaced.contains(lower)) {
        // 旧的同名重复行一并丢弃，避免合并后最后一条又把模板值覆盖回去。
      } else {
        out.add(entry);
      }
    }
    out.addAll(pendingByName.values());
    StringBuilder builder = new StringBuilder();
    for (int i = 0; i < out.size(); i++) {
      if (i > 0) {
        builder.append('\n');
      }
      HeaderLine entry = out.get(i);
      if (entry.raw != null) {
        builder.append(entry.raw);
      } else {
        builder.append(entry.name).append(": ").append(entry.value);
      }
    }
    return builder.toString();
  }

  private static String canonicalHeaderName(String name) {
    String lower = name.toLowerCase(Locale.ROOT);
    return CODEX_SESSION_HEADER_NAMES.contains(lower) ? "session-id" : lower;
  }

  /**
   * 把 Codex 模板（或任何带有这些 id 行的文本）里的 id 行一起换成新的 session id，
   * 其余行原样保留，并把 session 头名规范成 CLI 当前使用的连字符写法。
   *
   * <p>0.174.0 模板的四行（{@code session-id} / {@code thread-id} /
   * {@code x-client-request-id} / {@code <session-id>:0} 的窗口 id）共用同一个 id，
   * 轮换必须一起改。找不到任何 session 行时返回 null。
   */
  public static String rotateCodexSessionId(String text, String newSessionId) {
    if (text == null || text.isEmpty()) {
      return null;
    }
    String replacement = newSessionId == null ? "" : newSessionId;
    String[] lines = text.split("\\r?\\n", -1);
    boolean found = false;
    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      int colonIdx = line.indexOf(':');
      if (colonIdx == -1) {
        continue;
      }
      String name = line.substring(0, colonIdx).trim().toLowerCase(Locale.ROOT);
      String value = line.substring(colonIdx + 1).trim();
      if (CODEX_SESSION_HEADER_NAMES.contains(name)) {
        found = true;
        lines[i] = "session-id: " + replacement;
      } else if (name.equals("thread-id") || name.equals("x-client-request-id")) {
        found = true;
        lines[i] = line.substring(0, colonIdx).trim() + ": " + replacement;
      } else if (name.equals("x-codex-window-id")) {
        found = true;
        lines[i] = "x-codex-window-id: " + replacement + ":0";
      }
    }
    return found ? String.join("\n", lines) : null;
  }

  /** 该头名是否属于不可被额外请求头覆写的凭据/分帧保留头。 */
  public static boolean isBlockedHeader(String name) {
    return name != null && BLOCKED_HEADERS.contains(name.trim().toLowerCase(Locale.ROOT));
  }

  /** 解析多行 {@code Name: Value} 文本为头映射（复用 {@link ProviderConfig} 的规则）。 */
  public static Map<String, String> parseHeaders(String text) {
    return ProviderConfig.parseExtraHeaders(text);
  }

  /**
   * 解析出站请求头映射：过滤保留头、替换 {@code $SESSION_ID} / {@code $VERSION}、
   * 丢掉空值与含 CR/LF 的值；同名头大小写不敏感去重（后者赢）。
   *
   * <p>含 {@code $SESSION_ID} 的行在调用方没有会话 id 时整行丢弃（不发明身份、也不发送
   * 字面占位符），与 cc-haha {@code resolveUpstreamHeaders} 一致。真正的对话请求与探测请求
   * 都会传入会话 id，不会走到丢弃分支。
   */
  public static Map<String, String> resolveHeaders(
      Map<String, String> template, String sessionId, String version) {
    Map<String, String> resolved = new LinkedHashMap<>();
    if (template == null || template.isEmpty()) {
      return resolved;
    }
    String sid = sessionId == null ? "" : sessionId.trim();
    String ver = version == null ? "" : version.trim();
    if (ver.isEmpty()) {
      ver = "dev";
    }
    for (Map.Entry<String, String> entry : template.entrySet()) {
      String rawName = entry.getKey();
      String name = rawName == null ? "" : rawName.trim();
      if (name.isEmpty()
          || name.indexOf(':') >= 0
          || name.indexOf('\r') >= 0
          || name.indexOf('\n') >= 0
          || isBlockedHeader(name)) {
        continue;
      }
      // 旧版 Codex 身份模板/手写导入可能用下划线 session_id；部分网关只认 CLI 现行
      // 的连字符写法，出站统一折叠成 session-id。
      if ("session_id".equalsIgnoreCase(name)) {
        name = "session-id";
      }
      String rawValue = entry.getValue() == null ? "" : entry.getValue();
      if (rawValue.contains(SESSION_ID_PLACEHOLDER) && sid.isEmpty()) {
        continue;
      }
      String value =
          rawValue
              .replace(SESSION_ID_PLACEHOLDER, sid)
              .replace(VERSION_PLACEHOLDER, ver)
              .trim();
      if (value.isEmpty() || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
        continue;
      }
      putReplacingCaseInsensitive(resolved, name, value);
    }
    return resolved;
  }

  /** 解析多行请求头文本并出站解析（便捷入口）。 */
  public static Map<String, String> resolveHeaderText(
      String text, String sessionId, String version) {
    return resolveHeaders(parseHeaders(text), sessionId, version);
  }

  /**
   * 合并两组请求头：同名（大小写不敏感）后者覆盖前者，其余保留。
   *
   * <p>用于「全局默认头 < 服务商单独设置」以及「单独 UA 字段 < 额外请求头」的分层覆盖，
   * 避免两边大小写不同时出现两个同名键。
   */
  public static Map<String, String> mergeHeaderMaps(
      Map<String, String> base, Map<String, String> overlay) {
    Map<String, String> merged = new LinkedHashMap<>();
    putMapReplacingCaseInsensitive(merged, base);
    putMapReplacingCaseInsensitive(merged, overlay);
    return merged;
  }

  private static void putMapReplacingCaseInsensitive(
      Map<String, String> target, Map<String, String> source) {
    if (source == null) {
      return;
    }
    for (Map.Entry<String, String> entry : source.entrySet()) {
      String rawKey = entry.getKey();
      String key = rawKey == null ? "" : rawKey.trim();
      if (key.isEmpty()) {
        continue;
      }
      putReplacingCaseInsensitive(
          target, key, entry.getValue() == null ? "" : entry.getValue());
    }
  }

  private static void putReplacingCaseInsensitive(
      Map<String, String> target, String name, String value) {
    String lower = name.toLowerCase(Locale.ROOT);
    Iterator<String> keys = target.keySet().iterator();
    while (keys.hasNext()) {
      String existing = keys.next();
      if (existing != null && existing.toLowerCase(Locale.ROOT).equals(lower)) {
        keys.remove();
      }
    }
    target.put(name, value);
  }
}
