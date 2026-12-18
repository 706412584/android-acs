/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.tom.rv2ide.buildinfo.BuildInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.Test;

/**
 * 锁定客户端身份模板（移植自 cc-haha clientIdentityTemplates.test.ts）。
 *
 * <p>覆盖：模板输出格式、模板识别（含版本漂移与旧下划线 session_id 写法）、
 * 旧版本提示、合并保留用户头、Codex session id 轮换、出站占位符/保留头解析。
 */
public class ClientIdentityTemplatesTest {

  private static final Pattern HEADER_LINE =
      Pattern.compile("^[!#$%&'*+\\-.^_`|~0-9A-Za-z]+:[^\\r\\n]*$");
  private static final String SESSION_ID = "0199a1b2-c3d4-7e5f-8a9b-0c1d2e3f4a5b";

  @Test
  public void emitsCurlStyleHeaderLinesOnly() {
    String[] texts = {
      ClientIdentityTemplates.claudeCodeIdentityHeaders(),
      ClientIdentityTemplates.codexIdentityHeaders(),
      ClientIdentityTemplates.opencodeIdentityHeaders("0.9.11", SESSION_ID),
    };
    for (String text : texts) {
      String[] lines = text.split("\n");
      assertTrue(lines.length > 1);
      for (String line : lines) {
        assertTrue("bad header line: " + line, HEADER_LINE.matcher(line).matches());
        assertEquals(line, line.trim());
        assertFalse(line.substring(0, line.indexOf(':')).isEmpty());
      }
    }
  }

  @Test
  public void claudeTemplateMirrorsCliIdentity() {
    String text = ClientIdentityTemplates.claudeCodeIdentityHeaders();
    assertTrue(
        text.contains(
            "User-Agent: claude-cli/"
                + ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION
                + " (external, cli)"));
    assertTrue(text.contains("X-Client-Name: Claude Code"));
    assertTrue(
        text.contains("X-Client-Version: " + ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION));
  }

  @Test
  public void codexTemplateCarriesWholeIdentitySet() {
    String text = ClientIdentityTemplates.codexIdentityHeaders();
    assertTrue(text.contains("originator: codex_cli_rs"));
    assertTrue(text.contains("OpenAI-Beta: responses=experimental"));
    assertTrue(text.contains("X-Codex-Beta-Features: remote_compaction_v2"));
    assertTrue(text.contains("x-codex-exclude: tools,usage.attribution"));
    assertTrue(
        text.contains(
            "x-codex-exclude-stream-fields: delta.sequence_number,reasoning.added.encrypted_content"));
    assertTrue(text.contains("x-openai-internal-codex-responses-lite: true"));
    // 只发连字符写法：CLI 自 #22193 起因部分代理拒绝下划线头名而不再发 session_id。
    assertTrue(text.contains("session-id: $SESSION_ID"));
    assertFalse(text.contains("session_id"));
    // 四条 id 行共用同一个占位符。
    assertTrue(text.contains("thread-id: $SESSION_ID"));
    assertTrue(text.contains("x-client-request-id: $SESSION_ID"));
    assertTrue(text.contains("x-codex-window-id: $SESSION_ID:0"));
    assertTrue(
        text.contains(
            "User-Agent: codex_cli_rs/"
                + ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION
                + " (Windows 11; x86_64) xterm-256color"));
  }

  @Test
  public void opencodeTemplateMirrorsContract() {
    String text = ClientIdentityTemplates.opencodeIdentityHeaders("0.9.11", SESSION_ID);
    assertTrue(text.contains("User-Agent: AndroidCodeStudio/0.9.11"));
    assertTrue(text.contains("x-opencode-session: " + SESSION_ID));
  }

  @Test
  public void detectsTemplateFromText() {
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.claudeCodeIdentityHeaders()));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.codexIdentityHeaders()));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.OPENCODE,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.opencodeIdentityHeaders("0.9.11", "abc")));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CUSTOM,
        ClientIdentityTemplates.detectIdentityTemplate("X-Whatever: 1"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CUSTOM,
        ClientIdentityTemplates.detectIdentityTemplate(null));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CUSTOM,
        ClientIdentityTemplates.detectIdentityTemplate(""));
    // 额外加的自定义行合并后会保留，所以「模板 + X-Extra」仍识别为模板；
    // 删掉/改名模板自己的行才降级自定义。
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.claudeCodeIdentityHeaders() + "\nX-Extra: 1"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.codexIdentityHeaders() + "\nX-Extra: 1"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CUSTOM,
        ClientIdentityTemplates.detectIdentityTemplate(
            ClientIdentityTemplates.claudeCodeIdentityHeaders()
                .replace("X-Client-Name: Claude Code", "X-Client-Name: My Fork")));
    String claude = ClientIdentityTemplates.claudeCodeIdentityHeaders();
    String removedLine = claude.substring(0, claude.lastIndexOf('\n'));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CUSTOM,
        ClientIdentityTemplates.detectIdentityTemplate(removedLine));
  }

  @Test
  public void detectSurvivesVersionDriftInsideUaLine() {
    String oldClaude =
        ClientIdentityTemplates.claudeCodeIdentityHeaders()
            .replace(
                ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION,
                "0.0.1-old");
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE,
        ClientIdentityTemplates.detectIdentityTemplate(oldClaude));

    String oldCodex =
        ClientIdentityTemplates.codexIdentityHeaders()
            .replace(
                ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION,
                "0.0.1-old");
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(oldCodex));

    String oldOpencode = ClientIdentityTemplates.opencodeIdentityHeaders("0.0.1-old", "abc");
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.OPENCODE,
        ClientIdentityTemplates.detectIdentityTemplate(oldOpencode));
  }

  @Test
  public void findStaleIdentityTemplateFlagsDriftAndReportsSavedVersion() {
    String oldClaude =
        ClientIdentityTemplates.claudeCodeIdentityHeaders()
            .replace(
                ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION,
                "0.0.1-old");
    ClientIdentityTemplates.StaleIdentity claudeStale =
        ClientIdentityTemplates.findStaleIdentityTemplate(oldClaude, null);
    assertNotNull(claudeStale);
    assertEquals(ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE, claudeStale.getTemplate());
    assertEquals("0.0.1-old", claudeStale.getSavedVersion());

    String oldCodex =
        ClientIdentityTemplates.codexIdentityHeaders()
            .replace(
                ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION,
                "0.0.1-old");
    ClientIdentityTemplates.StaleIdentity codexStale =
        ClientIdentityTemplates.findStaleIdentityTemplate(oldCodex, null);
    assertNotNull(codexStale);
    assertEquals(ClientIdentityTemplates.IdentityTemplate.CODEX, codexStale.getTemplate());
    assertEquals("0.0.1-old", codexStale.getSavedVersion());

    // OpenCode 对比调用方传入的应用版本。
    String savedOpencode = ClientIdentityTemplates.opencodeIdentityHeaders("0.9.10", "abc");
    ClientIdentityTemplates.StaleIdentity opencodeStale =
        ClientIdentityTemplates.findStaleIdentityTemplate(savedOpencode, "0.9.11");
    assertNotNull(opencodeStale);
    assertEquals(ClientIdentityTemplates.IdentityTemplate.OPENCODE, opencodeStale.getTemplate());
    assertEquals("0.9.10", opencodeStale.getSavedVersion());
    assertNull(ClientIdentityTemplates.findStaleIdentityTemplate(savedOpencode, "0.9.10"));
    assertNull(
        ClientIdentityTemplates.findStaleIdentityTemplate(
            ClientIdentityTemplates.opencodeIdentityHeaders("0.9.10", "abc"), null));

    assertNull(
        ClientIdentityTemplates.findStaleIdentityTemplate(
            ClientIdentityTemplates.claudeCodeIdentityHeaders(), null));
    assertNull(ClientIdentityTemplates.findStaleIdentityTemplate("X-Whatever: 1", null));
    assertNull(ClientIdentityTemplates.findStaleIdentityTemplate(null, null));
  }

  @Test
  public void mergeIdentityHeadersKeepsUnrelatedUserLines() {
    String existing =
        "User-Agent: old-agent/1.0\nX-Title: myapp\nX-Client-Version: 0.0.1";
    String merged =
        ClientIdentityTemplates.mergeIdentityHeaders(
            existing, ClientIdentityTemplates.claudeCodeIdentityHeaders());
    assertTrue(merged.contains("X-Title: myapp"));
    assertTrue(
        merged.contains(
            "User-Agent: claude-cli/"
                + ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION
                + " (external, cli)"));
    assertTrue(
        merged.contains(
            "X-Client-Version: " + ClientIdentityTemplates.CLAUDE_CODE_COMPAT_VERSION));
    assertFalse(merged.contains("old-agent"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE,
        ClientIdentityTemplates.detectIdentityTemplate(merged));
  }

  @Test
  public void mergeIdentityHeadersAppendsWhenTextIsEmptyOrMalformed() {
    assertEquals(
        ClientIdentityTemplates.codexIdentityHeaders(),
        ClientIdentityTemplates.mergeIdentityHeaders(
            "", ClientIdentityTemplates.codexIdentityHeaders()));
    assertEquals(
        ClientIdentityTemplates.codexIdentityHeaders(),
        ClientIdentityTemplates.mergeIdentityHeaders(
            null, ClientIdentityTemplates.codexIdentityHeaders()));
    String merged =
        ClientIdentityTemplates.mergeIdentityHeaders(
            "not a header line", ClientIdentityTemplates.codexIdentityHeaders());
    assertTrue(merged.contains("not a header line"));
    assertTrue(merged.contains("session-id: $SESSION_ID"));
  }

  @Test
  public void mergeIdentityHeadersReplacesCaseInsensitivelyLikeHeadersFolding() {
    String merged =
        ClientIdentityTemplates.mergeIdentityHeaders(
            "user-agent: old-agent/1.0", "User-Agent: new-agent/2.0");
    assertEquals("User-Agent: new-agent/2.0", merged);
  }

  @Test
  public void detectsPre0912CodexSetsWithUnderscoredSessionHeader() {
    String legacy =
        "User-Agent: codex_cli_rs/"
            + ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION
            + " (Windows 11; x86_64) xterm-256color\n"
            + "originator: codex_cli_rs\n"
            + "OpenAI-Beta: responses=experimental\n"
            + "X-Codex-Beta-Features: remote_compaction_v2\n"
            + "session_id: old-id";
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(legacy));

    String merged =
        ClientIdentityTemplates.mergeIdentityHeaders(
            legacy, ClientIdentityTemplates.codexIdentityHeaders());
    assertTrue(merged.contains("session-id: $SESSION_ID"));
    assertFalse(merged.contains("session_id"));
    assertTrue(merged.contains("x-codex-exclude: tools,usage.attribution"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(merged));

    // 轮换也会把旧拼写就地升级。
    String rotated = ClientIdentityTemplates.rotateCodexSessionId(legacy, "fresh-id");
    assertNotNull(rotated);
    assertTrue(rotated.contains("session-id: fresh-id"));
    assertFalse(rotated.contains("session_id"));
  }

  @Test
  public void rotateCodexSessionIdSwapsEveryIdCarryingLineTogether() {
    String text = ClientIdentityTemplates.codexIdentityHeaders();
    String rotated = ClientIdentityTemplates.rotateCodexSessionId(text, "new-session");
    assertNotNull(rotated);
    assertTrue(rotated.contains("session-id: new-session"));
    assertTrue(rotated.contains("thread-id: new-session"));
    assertTrue(rotated.contains("x-client-request-id: new-session"));
    assertTrue(rotated.contains("x-codex-window-id: new-session:0"));
    assertFalse(rotated.contains("$SESSION_ID"));

    List<String> beforeNonId = new ArrayList<>();
    for (String line : text.split("\n", -1)) {
      if (!line.contains("$SESSION_ID")) {
        beforeNonId.add(line);
      }
    }
    List<String> afterNonId = new ArrayList<>();
    for (String line : rotated.split("\n", -1)) {
      if (!line.contains("new-session")) {
        afterNonId.add(line);
      }
    }
    assertEquals(String.join("\n", beforeNonId), String.join("\n", afterNonId));

    assertEquals(
        "session-id: new-session",
        ClientIdentityTemplates.rotateCodexSessionId("session_id: legacy-id", "new-session"));
    assertNull(ClientIdentityTemplates.rotateCodexSessionId("User-Agent: x", "new-session"));
    assertNull(ClientIdentityTemplates.rotateCodexSessionId(null, "new-session"));
  }

  @Test
  public void applyIdentityTemplateMergesAndGeneratesOpenCodeSessionId() {
    String existing = "X-Title: myapp";
    assertEquals(
        existing,
        ClientIdentityTemplates.applyIdentityTemplate(
            existing, ClientIdentityTemplates.IdentityTemplate.CUSTOM, "1.0.0"));

    String codex =
        ClientIdentityTemplates.applyIdentityTemplate(
            existing, ClientIdentityTemplates.IdentityTemplate.CODEX, "1.0.0");
    assertTrue(codex.contains("X-Title: myapp"));
    assertTrue(codex.contains("originator: codex_cli_rs"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(codex));

    String opencode =
        ClientIdentityTemplates.applyIdentityTemplate(
            existing, ClientIdentityTemplates.IdentityTemplate.OPENCODE, "1.0.0");
    assertTrue(opencode.contains("X-Title: myapp"));
    assertTrue(opencode.contains("User-Agent: AndroidCodeStudio/1.0.0"));
    assertTrue(opencode.contains("x-opencode-session: "));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.OPENCODE,
        ClientIdentityTemplates.detectIdentityTemplate(opencode));
    assertNull(ClientIdentityTemplates.findStaleIdentityTemplate(opencode, "1.0.0"));
    ClientIdentityTemplates.StaleIdentity stale =
        ClientIdentityTemplates.findStaleIdentityTemplate(opencode, "2.0.0");
    assertNotNull(stale);
    assertEquals("1.0.0", stale.getSavedVersion());

    String explicit =
        ClientIdentityTemplates.applyIdentityTemplate(
            "", ClientIdentityTemplates.IdentityTemplate.OPENCODE, "1.0.0", "sid-1");
    assertTrue(explicit.contains("x-opencode-session: sid-1"));
  }

  @Test
  public void resolveHeadersSubstitutesPlaceholdersDropsBlockedAndUnsafe() {
    Map<String, String> raw =
        new LinkedHashMap<>(
            ClientIdentityTemplates.parseHeaders(
                ClientIdentityTemplates.codexIdentityHeaders()));
    raw.put("Authorization", "Bearer injected");
    raw.put("Host", "evil.example");
    raw.put("Content-Type", "text/plain");
    raw.put("x-version", "$VERSION");
    raw.put("x-bad", "line1\nline2");
    raw.put("x-empty", "   ");
    raw.put("X-Custom", "$SESSION_ID");

    Map<String, String> resolved =
        ClientIdentityTemplates.resolveHeaders(raw, "conv-123", "1.2.3");
    assertEquals("conv-123", resolved.get("session-id"));
    assertEquals("conv-123", resolved.get("thread-id"));
    assertEquals("conv-123", resolved.get("x-client-request-id"));
    assertEquals("conv-123:0", resolved.get("x-codex-window-id"));
    assertEquals("conv-123", resolved.get("X-Custom"));
    assertEquals("1.2.3", resolved.get("x-version"));
    assertEquals("codex_cli_rs", resolved.get("originator"));
    assertFalse(resolved.containsKey("Authorization"));
    assertFalse(resolved.containsKey("Host"));
    assertFalse(resolved.containsKey("Content-Type"));
    assertFalse(resolved.containsKey("x-bad"));
    assertFalse(resolved.containsKey("x-empty"));
  }

  @Test
  public void resolveHeadersSkipsSessionLinesWithoutSessionId() {
    Map<String, String> resolved =
        ClientIdentityTemplates.resolveHeaders(
            ClientIdentityTemplates.parseHeaders(
                ClientIdentityTemplates.codexIdentityHeaders()),
            "",
            "1.0");
    assertFalse(resolved.containsKey("session-id"));
    assertFalse(resolved.containsKey("thread-id"));
    assertFalse(resolved.containsKey("x-client-request-id"));
    assertFalse(resolved.containsKey("x-codex-window-id"));
    assertTrue(resolved.containsKey("originator"));
    assertEquals(
        "codex_cli_rs/" + ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION
            + " (Windows 11; x86_64) xterm-256color",
        resolved.get("User-Agent"));
  }

  @Test
  public void resolveHeadersDeduplicatesSameHeaderNameCaseInsensitively() {
    Map<String, String> raw = new LinkedHashMap<>();
    raw.put("user-agent", "old-agent/1.0");
    raw.put("User-Agent", "new-agent/2.0");
    Map<String, String> resolved =
        ClientIdentityTemplates.resolveHeaders(raw, "sid", "1.0");
    int userAgentKeys = 0;
    String userAgentValue = null;
    for (Map.Entry<String, String> entry : resolved.entrySet()) {
      if (entry.getKey().equalsIgnoreCase("User-Agent")) {
        userAgentKeys++;
        userAgentValue = entry.getValue();
      }
    }
    assertEquals(1, userAgentKeys);
    assertEquals("new-agent/2.0", userAgentValue);
  }

  @Test
  public void mergeHeaderMapsOverlaysCaseInsensitively() {
    Map<String, String> base = new LinkedHashMap<>();
    base.put("user-agent", "global/1");
    base.put("X-Keep", "1");
    Map<String, String> overlay = new LinkedHashMap<>();
    overlay.put("User-Agent", "provider/2");
    Map<String, String> merged = ClientIdentityTemplates.mergeHeaderMaps(base, overlay);
    assertEquals("provider/2", merged.get("User-Agent"));
    assertEquals("1", merged.get("X-Keep"));
    int userAgentKeys = 0;
    for (String key : merged.keySet()) {
      if (key.equalsIgnoreCase("User-Agent")) {
        userAgentKeys++;
      }
    }
    assertEquals(1, userAgentKeys);
  }

  @Test
  public void agentModelConfigsResolvesHeaderSessionIdWithConversation() {
    Map<String, String> raw =
        new LinkedHashMap<>(
            ClientIdentityTemplates.parseHeaders(
                ClientIdentityTemplates.codexIdentityHeaders()));
    Map<String, String> resolved =
        AgentModelConfigs.resolveOutboundHeaders(raw, "conv-xyz");
    assertEquals("conv-xyz", resolved.get("session-id"));
    assertEquals("conv-xyz", resolved.get("thread-id"));
    assertEquals("conv-xyz:0", resolved.get("x-codex-window-id"));
    assertEquals("codex_cli_rs", resolved.get("originator"));
  }

  @Test
  public void agentModelConfigsGenerateSessionIdWhenCallerHasNone() {
    Map<String, String> raw =
        new LinkedHashMap<>(
            ClientIdentityTemplates.parseHeaders(
                ClientIdentityTemplates.codexIdentityHeaders()));
    Map<String, String> resolved = AgentModelConfigs.resolveOutboundHeaders(raw, "");
    String sessionId = resolved.get("session-id");
    assertNotNull(sessionId);
    assertFalse(sessionId.isEmpty());
    assertFalse(
        ClientIdentityTemplates.SESSION_ID_PLACEHOLDER.equals(sessionId));
    assertEquals(sessionId, resolved.get("thread-id"));
    assertEquals(sessionId, resolved.get("x-client-request-id"));
    assertEquals(sessionId + ":0", resolved.get("x-codex-window-id"));
  }

  @Test
  public void switchingIdentityTemplateDropsPreviousTemplateLines() {
    String custom = "X-Title: myapp";
    String claude =
        ClientIdentityTemplates.applyIdentityTemplate(
            custom, ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE, "1.0.0");
    String codex =
        ClientIdentityTemplates.applyIdentityTemplate(
            claude, ClientIdentityTemplates.IdentityTemplate.CODEX, "1.0.0");
    assertTrue(codex.contains("X-Title: myapp"));
    assertTrue(codex.contains("originator: codex_cli_rs"));
    assertFalse(codex.contains("X-Client-Name"));
    assertFalse(codex.contains("X-Client-Version"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(codex));

    String opencode =
        ClientIdentityTemplates.applyIdentityTemplate(
            codex, ClientIdentityTemplates.IdentityTemplate.OPENCODE, "1.0.0");
    assertTrue(opencode.contains("X-Title: myapp"));
    assertFalse(opencode.contains("originator"));
    assertFalse(opencode.contains("OpenAI-Beta"));
    assertFalse(opencode.contains("session-id"));
    assertTrue(opencode.contains("x-opencode-session: "));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.OPENCODE,
        ClientIdentityTemplates.detectIdentityTemplate(opencode));
  }

  @Test
  public void resolveHeadersFoldsLegacySessionIdAndRejectsUnsafeNames() {
    Map<String, String> raw = new LinkedHashMap<>();
    raw.put("session_id", "legacy-id");
    raw.put("X-Bad:Name", "v");
    raw.put("X-Bad\nName", "v");
    Map<String, String> resolved = ClientIdentityTemplates.resolveHeaders(raw, "", "1.0");

    assertEquals("legacy-id", resolved.get("session-id"));
    assertFalse(resolved.containsKey("session_id"));
    assertEquals(1, resolved.size());
  }

  @Test
  public void agentModelConfigsSubstitutesVersionPlaceholderWithBuildVersion() {
    Map<String, String> raw = new LinkedHashMap<>();
    raw.put("X-App-Version", ClientIdentityTemplates.VERSION_PLACEHOLDER);

    Map<String, String> resolved = AgentModelConfigs.resolveOutboundHeaders(raw, "sid");

    assertEquals(BuildInfo.VERSION_NAME_SIMPLE, resolved.get("X-App-Version"));
  }

  @Test
  public void rotateCodexSessionIdRewritesMalformedWindowId() {
    String rotated =
        ClientIdentityTemplates.rotateCodexSessionId(
            "session-id: old\nx-codex-window-id: not-a-window", "new-session");

    assertNotNull(rotated);
    assertTrue(rotated.contains("x-codex-window-id: new-session:0"));
    assertTrue(rotated.contains("session-id: new-session"));
  }

  @Test
  public void switchingAwayFromPartialCodexTemplateClearsCodexOnlyHeaders() {
    String partial =
        "User-Agent: codex_cli_rs/"
            + ClientIdentityTemplates.CODEX_IDENTITY_TEMPLATE_VERSION
            + " (Windows 11; x86_64) xterm-256color\n"
            + "originator: codex_cli_rs\n"
            + "OpenAI-Beta: responses=experimental\n"
            + "X-Codex-Beta-Features: remote_compaction_v2\n"
            + "session-id: " + ClientIdentityTemplates.SESSION_ID_PLACEHOLDER + "\n"
            + "x-client-request-id: " + ClientIdentityTemplates.SESSION_ID_PLACEHOLDER + "\n"
            + "x-codex-window-id: " + ClientIdentityTemplates.SESSION_ID_PLACEHOLDER + ":0";
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CODEX,
        ClientIdentityTemplates.detectIdentityTemplate(partial));

    String claude =
        ClientIdentityTemplates.applyIdentityTemplate(
            partial, ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE, "1.0.0");

    assertFalse(claude.contains("x-client-request-id"));
    assertFalse(claude.contains("x-codex-window-id"));
    assertFalse(claude.contains("originator"));
    assertTrue(claude.contains("X-Client-Name: Claude Code"));
    assertEquals(
        ClientIdentityTemplates.IdentityTemplate.CLAUDE_CODE,
        ClientIdentityTemplates.detectIdentityTemplate(claude));
  }

  @Test
  public void mergeIdentityHeadersDropsDuplicateOldLines() {
    String merged =
        ClientIdentityTemplates.mergeIdentityHeaders(
            "User-Agent: one\nUser-Agent: two\nX-Keep: yes", "User-Agent: template");

    assertTrue(merged.contains("User-Agent: template"));
    assertFalse(merged.contains("User-Agent: one"));
    assertFalse(merged.contains("User-Agent: two"));
    assertTrue(merged.contains("X-Keep: yes"));
  }
}
