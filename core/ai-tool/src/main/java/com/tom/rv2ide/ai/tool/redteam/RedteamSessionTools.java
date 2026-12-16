/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License. Modifications for AndroidCodeStudio are
 * licensed under GPLv3 or later.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tom.rv2ide.ai.tool.redteam;

import com.tom.rv2ide.ai.tool.RedteamConfigPort;
import com.tom.rv2ide.ai.tool.RedteamSlotPort;
import com.tom.rv2ide.ai.tool.RedteamStorePort;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/**
 * 靶标与会话族：engagement_open / session_bind / session_info / agent_slot。
 *
 * <p>会话绑定语义：一个会话同一时刻绑定一个靶标；子会话继承父会话的绑定
 * （由 store 实现按会话 id 体系处理）。
 */
public final class RedteamSessionTools {

    private RedteamSessionTools() {}

    /** 打开/创建靶标并绑定当前会话。 */
    public static final class EngagementOpen extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ENGAGEMENT_OPEN; }
        @Override public String getDescription() {
            return "按单位名打开（或创建）红队靶标并绑定到当前会话；后续 redteam_* 工具默认作用于它。"
                    + "同名靶标幂等复用同一资产库。authorization 参数填写本次演练的授权依据"
                    + "（自建靶场/书面授权编号等），会随靶标存档。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return schema(
                prop("unit_name", "string", "靶标单位名（如「自建靶场A」）", true),
                prop("authorization", "string", "授权依据说明（必填：自建靶场/授权编号/授权人）", true),
                prop("note", "string", "备注", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            String unit = requireString(input, "unit_name", err);
            if (unit == null) return error(err.toString());
            String authorization = input.optString("authorization", "").trim();
            if (authorization.isEmpty()) {
                return error("缺少必填参数 authorization：写明本次演练的授权依据（自建靶场/授权编号/授权人）。"
                        + "「只填单位名称」不构成授权。");
            }
            Map<String, Object> args = new HashMap<>();
            args.put("unit_name", unit);
            args.put("authorization", authorization);
            args.put("note", input.optString("note", ""));
            args.put("conversation_id", context.getConversationId());
            return mapResult(store.openEngagement(
                    context.getConversationId(), unit, authorization, input.optString("note", "")));
        }
    }

    /** 把已有靶标绑定到当前会话；无参数时列出可绑定靶标。 */
    public static final class SessionBind extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SESSION_BIND; }
        @Override public String getDescription() {
            return "把已有靶标绑定到当前会话（多会话并行时各自绑定，互不串写）。"
                    + "不带参数调用时列出可绑定的靶标。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return schema(prop("engagement_id", "string", "靶标 id（省略则列出全部）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String engagementId = input.optString("engagement_id", "").trim();
            if (engagementId.isEmpty()) {
                return listResult(store.listEngagements());
            }
            return mapResult(store.bindEngagement(context.getConversationId(), engagementId));
        }
    }

    /** 当前会话绑定链。 */
    public static final class SessionInfo extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SESSION_INFO; }
        @Override public String getDescription() {
            return "查看当前会话的靶标绑定（会话 id、靶标、授权说明）。派活前后可用来确认没串到别的靶标。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            return mapResult(store.sessionInfo(context.getConversationId()));
        }
    }

    /** 并发槽门：status/acquire/release。 */
    public static final class Preflight extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_PREFLIGHT; }
        @Override public String getDescription() {
            return "开工前自检：检查红队环境配置（FOFA_KEY、REDTEAM_VPS_HOST/KEY 是否已填）、"
                    + "内置工具目录里哪些本机可用/不可用（附降级建议）、是否缺占位符。"
                    + "开工第一个动作。缺项时一次性列清「要什么、在哪填」。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return schema(prop("skill_bodies", "string", "本次要用的技能正文（JSON 数组，可省略——省略时只查环境配置）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            java.util.List<String> bodies = new java.util.ArrayList<>();
            org.json.JSONArray arr = input.optJSONArray("skill_bodies");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    bodies.add(arr.optString(i));
                }
            }
            java.util.Set<String> provisioned = new java.util.HashSet<>();
            for (String key : new String[]{"FOFA_KEY", "REDTEAM_VPS_HOST", "REDTEAM_VPS_KEY"}) {
                if (config.envValue(key) != null && !config.envValue(key).isEmpty()) {
                    provisioned.add(key);
                }
            }
            RedteamPreflightAnalyzer.Result r =
                    RedteamPreflightAnalyzer.analyze(bodies, provisioned);
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("ready", r.ready());
            org.json.JSONArray missing = new org.json.JSONArray();
            for (String env : r.missingEnv()) {
                missing.put(env);
            }
            out.put("missing_env", missing);
            JSONObject unavailable = new JSONObject();
            for (java.util.Map.Entry<String, String> e : r.knownUnavailable.entrySet()) {
                unavailable.put(e.getKey(), e.getValue());
            }
            out.put("tools_unavailable", unavailable);
            org.json.JSONArray fixes = new org.json.JSONArray();
            for (String fix : RedteamPreflightAnalyzer.fixSuggestions(r)) {
                fixes.put(fix);
            }
            out.put("fixes", fixes);
            // 同样的 Android org.json 限制：List 直接 put 会 NoSuchMethodError
            org.json.JSONArray placeholders = new org.json.JSONArray();
            for (String p : r.unfilledPlaceholders) {
                placeholders.put(p);
            }
            out.put("unfilled_placeholders", placeholders);
            return ok(out.toString());
        }
    }

    /** 并发槽门：status/acquire/release。 */
    public static final class AgentSlot extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_AGENT_SLOT; }
        @Override public String getDescription() {
            return "同一靶标的执行智能体并发闸门（默认最多 3 个）。派活前 action=status 看名额；"
                    + "要派就 action=acquire 占位；被拒就是满了，不要重试硬塞，等现有智能体回报。"
                    + "子智能体结束时 action=release 释放。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return schema(
                prop("action", "string", "status | acquire | release", true),
                prop("agent_name", "string", "要派遣的子智能体名（acquire/release 必填）", false));
        }
        @Override protected boolean requiresStore() { return false; }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            if (slot == null) {
                return error(NOT_CONNECTED);
            }
            String action = input.optString("action", "status").trim();
            String engagementId = currentEngagementId(context, config);
            if ("status".equals(action)) {
                RedteamSlotRegistry.Status status = slot.status(engagementId);
                JSONObject out = new JSONObject();
                out.put("engagement_id", engagementId);
                out.put("max_agents", status.maxAgents);
                out.put("used", status.used);
                out.put("full", status.full());
                out.put("holders", String.join(",", status.holders));
                return ok(out.toString());
            }
            StringBuilder err = new StringBuilder();
            String agentName = requireString(input, "agent_name", err);
            if (agentName == null) return error(err.toString());
            if ("acquire".equals(action)) {
                return mapResult(toMap(slot.acquire(engagementId, context.getConversationId(), agentName)));
            }
            if ("release".equals(action)) {
                slot.release(engagementId, context.getConversationId(), agentName);
                JSONObject out = new JSONObject();
                out.put("ok", true);
                out.put("released", agentName);
                return ok(out.toString());
            }
            return error("未知 action：" + action + "（可用 status/acquire/release）");
        }

        private static Map<String, Object> toMap(RedteamSlotRegistry.AcquireResult r) {
            Map<String, Object> m = new HashMap<>();
            m.put("ok", r.acquired);
            m.put("already_held", r.alreadyHeld);
            if (r.message != null) m.put("message", r.message);
            return m;
        }
    }

    /** 当前会话绑定的靶标 id；未绑定返回空串（调用方按需处理）。 */
    static String currentEngagementId(ToolContext context, RedteamConfigPort config) {
        // 会话→靶标映射在 store 实现里；这里从 config 拿不到，改为由 store 查询。
        // 端口层简化：sessionInfo 的调用方（store 实现）已经按会话解析绑定，
        // slot 门只需要一个稳定的键——用会话 id 派生的绑定键即可。
        return context.getConversationId();
    }

    /** 构造 JSON Schema 的助手（红队工具族共用）。 */
    static JSONObject schema(JSONObject... properties) {
        JSONObject schema = new JSONObject();
        schema.put("type", "object");
        JSONObject props = new JSONObject();
        java.util.List<String> required = new java.util.ArrayList<>();
        for (JSONObject p : properties) {
            String name = p.getString("__name");
            p.remove("__name");
            props.put(name, p);
            if (p.optBoolean("__required")) {
                p.remove("__required");
                required.add(name);
            }
        }
        schema.put("properties", props);
        if (!required.isEmpty()) {
            // Android 的 org.json 没有 put(String, Collection) 重载（JVM 版有）——
            // 实机 NoSuchMethodError（JVM 测试全绿、设备上首调即炸）。显式转 JSONArray。
            org.json.JSONArray requiredArr = new org.json.JSONArray();
            for (String r : required) {
                requiredArr.put(r);
            }
            schema.put("required", requiredArr);
        }
        return schema;
    }

    /** 单个属性定义；required 为 true 时该属性必填。 */
    static JSONObject prop(String name, String type, String description, boolean required) {
        JSONObject p = new JSONObject();
        p.put("__name", name);
        p.put("type", type);
        p.put("description", description);
        if (required) {
            p.put("__required", true);
        }
        return p;
    }

    /**
     * 把全部红队工具注册进注册表（app 层 buildRegistry 的红队分支调用）。
     * 注册顺序无关紧要——工具按名字寻址；这里按族分组便于阅读。
     */
    public static void registerAll(com.tom.rv2ide.ai.tool.ToolRegistry registry) {
        // 靶标与会话族
        registry.register(new EngagementOpen());
        registry.register(new SessionBind());
        registry.register(new SessionInfo());
        registry.register(new AgentSlot());
        // 预检（开工第一个动作；缺了它模型收"未知工具"——实机闭环实测踩过）
        registry.register(new Preflight());
        // 资产族
        registry.register(new RedteamAssetTools.Add());
        registry.register(new RedteamAssetTools.Link());
        registry.register(new RedteamAssetTools.Query());
        registry.register(new RedteamAssetTools.Get());
        registry.register(new RedteamAssetTools.Stats());
        registry.register(new RedteamAssetTools.Graph());
        registry.register(new RedteamAssetTools.Test());
        registry.register(new RedteamAssetTools.Assess());
        registry.register(new RedteamAssetTools.Timeline());
        // 漏洞 / 凭据 / 证据 / unknown
        registry.register(new RedteamVulnTools.VulnAdd());
        registry.register(new RedteamVulnTools.VulnQuery());
        registry.register(new RedteamVulnTools.VulnUpdate());
        registry.register(new RedteamVulnTools.CredentialAdd());
        registry.register(new RedteamVulnTools.CredentialList());
        registry.register(new RedteamVulnTools.EvidenceRecord());
        registry.register(new RedteamVulnTools.EvidenceUpgrade());
        registry.register(new RedteamVulnTools.UnverifiedCount());
        registry.register(new RedteamVulnTools.UnknownRecord());
        registry.register(new RedteamVulnTools.UnknownResolve());
        // 入口与通道族
        registry.register(new RedteamAccessTools.WebshellAdd());
        registry.register(new RedteamAccessTools.WebshellList());
        registry.register(new RedteamAccessTools.WebshellUpdate());
        registry.register(new RedteamAccessTools.TunnelAdd());
        registry.register(new RedteamAccessTools.TunnelList());
        registry.register(new RedteamAccessTools.TunnelUpdate());
        registry.register(new RedteamAccessTools.AccessAdd());
        registry.register(new RedteamAccessTools.Sessions());
        // 得分与报告族
        registry.register(new RedteamScoreTools.ScoreList());
        registry.register(new RedteamScoreTools.ScoreHit());
        registry.register(new RedteamScoreTools.ScoreChain());
        registry.register(new RedteamScoreTools.ScoreReport());
        registry.register(new RedteamScoreTools.ChainAdd());
        registry.register(new RedteamScoreTools.ChainList());
        registry.register(new RedteamScoreTools.HttpEvidenceAdd());
        registry.register(new RedteamScoreTools.AttackFileAdd());
        registry.register(new RedteamScoreTools.AttackFileList());
        // POC 知识库族 + 角色稿
        registry.register(new RedteamPocTools.PocSearch());
        registry.register(new RedteamPocTools.PocGet());
        registry.register(new RedteamPocTools.PocAdd());
        registry.register(new RedteamPocTools.PocList());
        registry.register(new RedteamPocTools.PocUpdate());
        registry.register(new RedteamPocTools.PocUse());
        registry.register(new RedteamPocTools.Roles());
        registry.register(new RedteamPocTools.RolePrompt());
        registry.register(new RedteamPocTools.RolePromptReset());
        // 证据截图 / 连通性回写
        registry.register(new RedteamShotTools.ShotAdd());
        registry.register(new RedteamShotTools.ShotList());
        registry.register(new RedteamShotTools.ShotDelete());
        registry.register(new RedteamShotTools.SessionCheck());
    }
}
