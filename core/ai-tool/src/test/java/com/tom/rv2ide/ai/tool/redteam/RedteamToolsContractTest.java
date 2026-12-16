/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import com.tom.rv2ide.ai.tool.RedteamConfigPort;
import com.tom.rv2ide.ai.tool.RedteamSlotPort;
import com.tom.rv2ide.ai.tool.RedteamStorePort;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;

/**
 * 红队工具契约测试：授权门（未授权/未注入一律拒绝）、参数校验、敏感档、store 薄封装。
 * store 用内存假实现——契约是"工具层做校验与包装"，SQLite 细节在 app 层实现验证。
 */
final class RedteamToolsContractTest {

    /* ------------------------------------------------------------------ 假实现 */

    static class FakeConfig implements RedteamConfigPort {
        boolean authorized = true;

        @Override public boolean isAuthorized() { return authorized; }
        @Override public String authorizationNote(String conversationId) { return null; }
        @Override public String envValue(String key) { return null; }
        @Override public int maxAgents() { return 3; }
    }

    static class FakeStore implements RedteamStorePort {
        final List<String> calls = new ArrayList<>();
        Map<String, Object> lastArgs;

        Map<String, Object> ok(String op) {
            calls.add(op);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", true);
            m.put("op", op);
            return m;
        }

        Map<String, Object> fail(String op, String error) {
            calls.add(op);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ok", false);
            m.put("error", error);
            return m;
        }

        @Override public Map<String, Object> openEngagement(String c, String unit, String auth, String note) {
            lastArgs = new HashMap<>();
            lastArgs.put("unit", unit);
            lastArgs.put("authorization", auth);
            return ok("openEngagement");
        }
        @Override public Map<String, Object> bindEngagement(String c, String e) { return ok("bind"); }
        @Override public Map<String, Object> sessionInfo(String c) { return ok("sessionInfo"); }
        @Override public List<Map<String, Object>> listEngagements() {
            calls.add("listEngagements");
            List<Map<String, Object>> l = new ArrayList<>();
            l.add(new LinkedHashMap<>());
            return l;
        }
        @Override public Map<String, Object> closeEngagement(String e) { return ok("close"); }
        @Override public Map<String, Object> assetAdd(String e, Map<String, Object> a) {
            lastArgs = a;
            return ok("assetAdd");
        }
        @Override public Map<String, Object> assetLink(String e, Map<String, Object> a) { return ok("assetLink"); }
        @Override public List<Map<String, Object>> assetQuery(String e, Map<String, Object> f) {
            return new ArrayList<>();
        }
        @Override public Map<String, Object> assetGet(String e, long id) { return ok("assetGet"); }
        @Override public Map<String, Object> assetStats(String e) { return ok("assetStats"); }
        @Override public Map<String, Object> assetGraph(String e) { return ok("assetGraph"); }
        @Override public Map<String, Object> assetTest(String e, long id, String s, String n, String sf, String by) {
            return ok("assetTest");
        }
        @Override public Map<String, Object> assetAssess(String e, long id, String p, String po, String r, String by) {
            return ok("assetAssess");
        }
        @Override public Map<String, Object> vulnAdd(String e, Map<String, Object> a) {
            lastArgs = a;
            return ok("vulnAdd");
        }
        @Override public List<Map<String, Object>> vulnQuery(String e, Map<String, Object> f) {
            return new ArrayList<>();
        }
        @Override public Map<String, Object> vulnUpdate(String e, long id, Map<String, Object> p) { return ok("vulnUpdate"); }
        @Override public Map<String, Object> credentialAdd(String e, Map<String, Object> a) {
            lastArgs = a;
            return ok("credentialAdd");
        }
        @Override public List<Map<String, Object>> credentialList(String e) { return new ArrayList<>(); }
        @Override public EvidenceLedger.Outcome evidenceRecord(String e, EvidenceLedger.Record r) {
            EvidenceLedger.Outcome o = EvidenceLedger.validate(r);
            return o.ok ? EvidenceLedger.Outcome.ok(o.evId, false) : o;
        }
        @Override public Map<String, Object> evidenceUpgrade(String e, String ev, String by, String result) {
            return ok("evidenceUpgrade");
        }
        @Override public Map<String, Object> unverifiedCount(String e) { return ok("unverified"); }
        @Override public Map<String, Object> unknownRecord(String e, String q, String sev, String d, String by) {
            return ok("unknownRecord");
        }
        @Override public Map<String, Object> unknownResolve(String e, String id, String r) { return ok("unknownResolve"); }
        @Override public Map<String, Object> webshellAdd(String e, Map<String, Object> a) { return ok("webshellAdd"); }
        @Override public List<Map<String, Object>> webshellList(String e) { return new ArrayList<>(); }
        @Override public Map<String, Object> webshellUpdate(String e, long id, String s, String n) { return ok("wsUpdate"); }
        @Override public Map<String, Object> tunnelAdd(String e, Map<String, Object> a) { return ok("tunnelAdd"); }
        @Override public List<Map<String, Object>> tunnelList(String e) { return new ArrayList<>(); }
        @Override public Map<String, Object> tunnelUpdate(String e, long id, String s, String n) { return ok("tunnelUpdate"); }
        @Override public Map<String, Object> accessAdd(String e, Map<String, Object> a) { return ok("accessAdd"); }
        @Override public Map<String, Object> sessions(String e) { return ok("sessions"); }
        @Override public Map<String, Object> scoreList(String e) { return ok("scoreList"); }
        @Override public Map<String, Object> scoreHit(String e, Map<String, Object> a) {
            lastArgs = a;
            return ok("scoreHit");
        }
        @Override public Map<String, Object> scoreChain(String e) { return ok("scoreChain"); }
        @Override public String scoreReport(String e) { calls.add("scoreReport"); return "# 报告"; }
        @Override public Map<String, Object> chainAdd(String e, Map<String, Object> a) { return ok("chainAdd"); }
        @Override public List<Map<String, Object>> chainList(String e) { return new ArrayList<>(); }
        @Override public Map<String, Object> httpEvidenceAdd(String e, Map<String, Object> a) { return ok("httpAdd"); }
        @Override public Map<String, Object> attackFileAdd(String e, Map<String, Object> a) { return ok("fileAdd"); }
        @Override public List<Map<String, Object>> attackFileList(String e) { return new ArrayList<>(); }
        @Override public Map<String, Object> shotAdd(String e, Map<String, Object> a) { return ok("shotAdd"); }
        @Override public List<Map<String, Object>> shotList(String e, Map<String, Object> f) { return new ArrayList<>(); }
        @Override public Map<String, Object> shotDelete(String e, long id) { return ok("shotDelete"); }
        @Override public Map<String, Object> pocSearch(String q, String c) { return ok("pocSearch"); }
        @Override public Map<String, Object> pocAdd(Map<String, Object> a) { return ok("pocAdd"); }
        @Override public Map<String, Object> pocGet(String code) { return ok("pocGet"); }
        @Override public Map<String, Object> pocUpdate(String c, Map<String, Object> p) { return ok("pocUpdate"); }
        @Override public Map<String, Object> pocUse(String c, String u) { return ok("pocUse"); }
        @Override public Map<String, Object> rolePrompt(String role) { return ok("rolePrompt"); }
        @Override public List<Map<String, Object>> roles() { return new ArrayList<>(); }
        @Override public Map<String, Object> rolePromptReset(String role) { return ok("roleReset"); }
    }

    static final class FakeSlot implements RedteamSlotPort {
        final RedteamSlotRegistry delegate = new RedteamSlotRegistry();

        @Override public RedteamSlotRegistry.Status status(String e) { return delegate.status(e); }
        @Override public RedteamSlotRegistry.AcquireResult acquire(String e, String c, String a) {
            return delegate.acquire(e, c, a);
        }
        @Override public void release(String e, String c, String a) { delegate.release(e, c, a); }
    }

    static ToolContext context(FakeConfig config, FakeStore store, FakeSlot slot) {
        ToolContext.Builder b = ToolContext.builder()
                .homePath("/w")
                .conversationId("conv-1")
                .redteamConfig(config);
        if (store != null) b.redteamStore(store);
        if (slot != null) b.redteamSlot(slot);
        return b.build();
    }

    static boolean isError(ToolResult r) {
        return r.isError();
    }

    /* ------------------------------------------------------------------ 授权门 */

    @Test
    void unauthorizedBlocksEveryToolFamily() {
        FakeConfig config = new FakeConfig();
        config.authorized = false;
        FakeStore store = new FakeStore();
        ToolContext ctx = context(config, store, new FakeSlot());

        RedteamBaseTool[] tools = {
            new RedteamSessionTools.EngagementOpen(),
            new RedteamAssetTools.Add(),
            new RedteamVulnTools.VulnAdd(),
            new RedteamAccessTools.WebshellAdd(),
            new RedteamScoreTools.ScoreList(),
            new RedteamPocTools.PocSearch(),
        };
        for (RedteamBaseTool tool : tools) {
            ToolResult r = tool.execute(new JSONObject(), ctx);
            assertTrue(r.isError(), tool.getName());
            assertTrue(r.getContent().contains("未授权"), tool.getName() + " 应指向授权门");
        }
        assertTrue(store.calls.isEmpty(), "未授权时不得触达存储层");
    }

    @Test
    void missingStorePortBlocksStoreToolsButNotSlot() {
        FakeConfig config = new FakeConfig();
        ToolContext ctx = context(config, null, new FakeSlot());

        ToolResult r = new RedteamAssetTools.Add().execute(new JSONObject(), ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("未接入"));

        // slot 门不需要 store：仍可用
        JSONObject slotInput = new JSONObject("{\"action\":\"status\"}");
        ToolResult slotResult = new RedteamSessionTools.AgentSlot().execute(slotInput, ctx);
        assertFalse(slotResult.isError(), "slot 门不依赖 store");
    }

    @Test
    void missingConfigMeansUnauthorized() {
        ToolContext ctx = ToolContext.builder().homePath("/w").conversationId("c")
                .redteamStore(new FakeStore()).build();
        ToolResult r = new RedteamScoreTools.ScoreList().execute(new JSONObject(), ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("未授权"));
    }

    /* ------------------------------------------------------------------ 参数校验 */

    @Test
    void engagementOpenRequiresAuthorizationNote() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamSessionTools.EngagementOpen().execute(
                new JSONObject("{\"unit_name\":\"自建靶场A\"}"), ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("authorization"));
        // 正确带授权依据时放行
        ToolResult ok = new RedteamSessionTools.EngagementOpen().execute(
                new JSONObject("{\"unit_name\":\"自建靶场A\",\"authorization\":\"自建靶场\"}"), ctx);
        assertFalse(ok.isError());
        assertEquals("自建靶场", store.lastArgs.get("authorization"), "授权依据必须存档");
    }

    @Test
    void vulnAddRequiresEvidence() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamVulnTools.VulnAdd().execute(
                new JSONObject("{\"title\":\"x\",\"severity\":\"high\",\"status\":\"candidate\"}"), ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("evidence"), "证据必填是核心军规");
    }

    @Test
    void tunnelAddRequiresEntryKind() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamAccessTools.TunnelAdd().execute(
                new JSONObject("{\"kind\":\"suo5\",\"listen\":\"socks5://127.0.0.1:1080\",\"entry\":\"http://x/\"}"),
                ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("entry_kind"), "entry_kind 必填（self-only 不算突破的计分边界）");
    }

    /* ------------------------------------------------------------------ 敏感档 */

    @Test
    void credentialToolsAreSensitive() {
        assertTrue(new RedteamVulnTools.CredentialAdd().isSensitiveCall(new JSONObject()));
        assertTrue(new RedteamVulnTools.CredentialList().isSensitiveCall(new JSONObject()));
        assertTrue(new RedteamAccessTools.WebshellAdd().isSensitiveCall(new JSONObject()));
        assertTrue(new RedteamAccessTools.AccessAdd().isSensitiveCall(new JSONObject()));
        // 普通查询不是敏感档
        assertFalse(new RedteamAssetTools.Query().isSensitiveCall(new JSONObject()));
        assertFalse(new RedteamScoreTools.ScoreList().isSensitiveCall(new JSONObject()));
    }

    /* ------------------------------------------------------------------ 薄封装与结果包装 */

    @Test
    void storeErrorsPropagateAsToolErrors() {
        FakeStore store = new FakeStore() {
            @Override public Map<String, Object> scoreList(String e) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", false);
                m.put("error", "靶标不存在");
                return m;
            }
        };
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamScoreTools.ScoreList().execute(new JSONObject(), ctx);
        assertTrue(r.isError());
        assertTrue(r.getContent().contains("靶标不存在"));
    }

    @Test
    void toolExceptionsDoNotEscape() {
        FakeConfig config = new FakeConfig();
        ToolContext ctx = context(config, new FakeStore(), new FakeSlot());
        // 坏 JSON 输入（数字字段塞字符串）不应抛出
        assertDoesNotThrow(() -> new RedteamAssetTools.Test().execute(
                new JSONObject("{\"asset_id\":\"not-a-number\",\"status\":\"x\"}"), ctx));
    }

    @Test
    void listResultsSerializeAsJsonArray() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamAssetTools.Query().execute(new JSONObject(), ctx);
        assertFalse(r.isError());
        assertTrue(r.getContent().trim().startsWith("["),
                "list 结果应是 JSON 数组: " + r.getContent().substring(0, Math.min(40, r.getContent().length())));
    }

    @Test
    void evidenceRecordReturnsEvId() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        JSONObject input = new JSONObject("{\"operation\":\"nmap_scan\",\"result\":\"{\\\"open\\\":22}\"}");
        ToolResult r = new RedteamVulnTools.EvidenceRecord().execute(input, ctx);
        assertFalse(r.isError());
        assertTrue(r.getContent().contains("ev_"), "必须返回 ev_id");
        // claimed 无 source_agent 应被拒
        ToolResult claim = new RedteamVulnTools.EvidenceRecord().execute(
                new JSONObject("{\"operation\":\"op\",\"result\":\"{}\",\"confidence\":\"claimed\"}"), ctx);
        assertTrue(claim.isError());
        assertTrue(claim.getContent().contains("source_agent"));
    }

    @Test
    void scoreReportReturnsMarkdown() {
        FakeStore store = new FakeStore();
        ToolContext ctx = context(new FakeConfig(), store, new FakeSlot());
        ToolResult r = new RedteamScoreTools.ScoreReport().execute(new JSONObject(), ctx);
        assertFalse(r.isError());
        assertTrue(r.getContent().contains("# 报告"));
    }

    /* ------------------------------------------------------------------ ToolNames 前缀 */

    @Test
    void redteamToolNamesSharePrefix() {
        for (String name : new String[] {
            ToolNames.REDTEAM_ENGAGEMENT_OPEN, ToolNames.REDTEAM_ASSET_ADD,
            ToolNames.REDTEAM_SCORE_HIT, ToolNames.REDTEAM_POC_USE,
            ToolNames.REDTEAM_ROLE_PROMPT,
        }) {
            assertTrue(ToolNames.isRedteamToolName(name), name);
        }
        // 内置红队角色工具（agentb_redteam-recon 等）同样属于红队族：
        // 未绑定项目的红队会话要能看到它们，否则无法派活。
        assertTrue(ToolNames.isRedteamToolName("agentb_redteam-recon"));
        assertFalse(ToolNames.isRedteamToolName("file_read"));
        assertFalse(ToolNames.isRedteamToolName(null));
    }

    @Test
    void allRegisteredRedteamToolNamesAreUnique() {
        // 常量池去重：64 个工具名的字面量必须互不相同（写错复制粘贴会静默覆盖注册）
        java.util.Set<String> names = new java.util.HashSet<>();
        java.lang.reflect.Field[] fields = ToolNames.class.getDeclaredFields();
        for (java.lang.reflect.Field f : fields) {
            if (f.getName().startsWith("REDTEAM_")) {
                try {
                    assertTrue(names.add((String) f.get(null)), "重复工具名: " + f.getName());
                } catch (IllegalAccessException e) {
                    fail(e.getMessage());
                }
            }
        }
        assertTrue(names.size() >= 60, "红队工具应不少于 60 个常量，实际 " + names.size());
        // shot 族常量在契约内（工具实现随后补齐）
        assertTrue(names.contains("redteam_shot_add"), "缺 shot 族常量");
    }
}
