/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** preflight 提取与判定测试：env/命令/占位符提取、缺配置清单、降级建议。 */
final class RedteamPreflightAnalyzerTest {

    private static final String FOFA_BODY = "# FOFA 资产测绘\n"
            + "- API Key：从环境变量 `$FOFA_KEY` 读取\n"
            + "```bash\ncurl -s \"https://fofa.info/api/v1/search/all?key=$FOFA_KEY&qbase64=$(echo -n '<你的查询>' | base64)\"\n"
            + "```\n"
            + "限速：1 请求/秒。";

    private static final String VPS_BODY = "# VPS 反弹\n"
            + "SSH 连接：`ssh -p <端口> user@$REDTEAM_VPS_HOST`，私钥在 `os.environ['REDTEAM_VPS_KEY']`。\n"
            + "未填时提示：请填写 <你的VPS_IP> 与 <你的VPS私钥>。\n"
            + "默认超时 `${REDTEAM_TIMEOUT:-30}` 秒。";

    @Test
    void extractsRequiredEnvFromShellAndPython() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Arrays.asList(FOFA_BODY, VPS_BODY), Collections.emptySet());
        assertTrue(r.requiredEnv.contains("FOFA_KEY"));
        assertTrue(r.requiredEnv.contains("REDTEAM_VPS_HOST"));
        assertTrue(r.requiredEnv.contains("REDTEAM_VPS_KEY"));
        // 带默认值的 ${X:-30} 不算必需
        assertFalse(r.requiredEnv.contains("REDTEAM_TIMEOUT"));
    }

    @Test
    void extractsProcessEnvAndEnvironGet() {
        String js = "const key = process.env.FOFA_KEY;";
        String py = "vps = os.environ.get('REDTEAM_VPS_HOST')";
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Arrays.asList(js, py), Collections.emptySet());
        assertTrue(r.requiredEnv.contains("FOFA_KEY"));
        assertTrue(r.requiredEnv.contains("REDTEAM_VPS_HOST"));
    }

    @Test
    void missingEnvIsProvidedMinusRequired() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList(FOFA_BODY),
                new HashSet<>(Collections.singletonList("FOFA_KEY")));
        assertTrue(r.missingEnv().isEmpty(), "FOFA_KEY 已填，不应再报缺");
        // ready() 还要求占位符清零——FOFA_BODY 里有 <你的查询>，占位符未填不算 ready
        assertFalse(r.ready());
        assertTrue(r.unfilledPlaceholders.contains("<你的查询>"));

        RedteamPreflightAnalyzer.Result r2 = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList(FOFA_BODY), Collections.emptySet());
        assertEquals(Collections.singletonList("FOFA_KEY"), r2.missingEnv());
        assertFalse(r2.ready());
    }

    @Test
    void extractsReferencedTools() {
        String body = "先 `nmap -sV target`，然后 `fscan -h 10.0.0.0/24`；也可以 `curl -I http://x`，"
                + "再用 `python3 scan.py`。";
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList(body), Collections.emptySet());
        assertTrue(r.referencedTools.contains("nmap"));
        assertTrue(r.referencedTools.contains("fscan"));
        assertTrue(r.referencedTools.contains("curl"));
        assertTrue(r.referencedTools.contains("python3"));
    }

    @Test
    void knownUnavailableToolsGetDowngradeSuggestions() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList("跑 `fscan -h x` 与 `suo5 -t http://x`"), Collections.emptySet());
        assertFalse(r.knownUnavailable.isEmpty());
        assertTrue(r.knownUnavailable.containsKey("fscan"));
        assertTrue(r.knownUnavailable.containsKey("suo5"));
        // nmap 是「可装」的，不该进不可用表
        RedteamPreflightAnalyzer.Result r2 = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList("用 `nmap -sV x`"), Collections.emptySet());
        assertFalse(r2.knownUnavailable.containsKey("nmap"));
    }

    @Test
    void detectsUnfilledChinesePlaceholders() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList(VPS_BODY), Collections.emptySet());
        assertTrue(r.unfilledPlaceholders.contains("<你的VPS_IP>"));
        // 模板里的普通尖括号占位符（<host> 这类）不算"未填"——它们由任务书填充
        RedteamPreflightAnalyzer.Result r2 = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList("mysql -h <host> -u <user>"), Collections.emptySet());
        assertTrue(r2.unfilledPlaceholders.isEmpty());
    }

    @Test
    void fixSuggestionsCoverEveryGap() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Arrays.asList(FOFA_BODY, VPS_BODY), Collections.emptySet());
        List<String> fixes = RedteamPreflightAnalyzer.fixSuggestions(r);
        boolean hasEnv = fixes.stream().anyMatch(s -> s.contains("FOFA_KEY") && s.contains("环境适配"));
        assertTrue(hasEnv, "缺 key 的建议必须指向设置页");
        assertTrue(fixes.size() >= r.missingEnv().size());
        // 全齐时输出通过语
        RedteamPreflightAnalyzer.Result ok = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList("只有说明文字"), Collections.emptySet());
        assertEquals(1, RedteamPreflightAnalyzer.fixSuggestions(ok).size());
        assertTrue(RedteamPreflightAnalyzer.fixSuggestions(ok).get(0).contains("预检通过"));
    }

    @Test
    void toolCatalogCovers15Entries() {
        assertEquals(15, RedteamPreflightAnalyzer.TOOL_CATALOG.size());
        for (Map.Entry<String, String> e : RedteamPreflightAnalyzer.TOOL_CATALOG.entrySet()) {
            assertFalse(e.getValue().isEmpty(), e.getKey() + " 的说明不能为空");
        }
    }

    @Test
    void emptyBodyIsSafe() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Arrays.asList("", null), Collections.emptySet());
        assertTrue(r.requiredEnv.isEmpty());
        assertTrue(r.referencedTools.isEmpty());
        assertTrue(r.ready());
    }

    @Test
    void verifiedAvailableFiltersByWhich() {
        RedteamPreflightAnalyzer.Result r = RedteamPreflightAnalyzer.analyze(
                Collections.singletonList("`nmap -sV x` 与 `fscan -h y`"), Collections.emptySet());
        List<String> found = RedteamPreflightAnalyzer.toolsVerifiedAvailable(r,
                new HashSet<>(Collections.singletonList("nmap")));
        assertEquals(Collections.singletonList("nmap"), found);
    }
}
