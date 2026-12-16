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
 * 资产族：add / link / query / get / stats / graph / test / assess / timeline。
 * 多数为 store 薄封装；target 参数解析出 engagement（未绑定时报"先开靶标"）。
 */
public final class RedteamAssetTools {

    private RedteamAssetTools() {}

    /** 解析会话当前绑定的靶标；未绑定时返回 null 并把错误写进 err。 */
    static String engagementOf(ToolContext context, StringBuilder err) {
        // store 实现按会话解析绑定；这里透传会话 id，store 侧找不到绑定时报错。
        String conversationId = context.getConversationId();
        if (conversationId == null || conversationId.isEmpty()) {
            err.append("当前会话没有 id，无法定位靶标。");
            return null;
        }
        return conversationId;
    }

    /** asset_add：幂等 upsert 资产 + 端口/服务/指纹。 */
    public static final class Add extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_ADD; }
        @Override public String getDescription() {
            return "登记（幂等 upsert）一个资产：IP、所在 C 段、开放端口与服务指纹。"
                    + "必须标 provenance（passive=被动收集/active=主动探测）与 tool（用哪个工具拿到的）。"
                    + "同一 (segment, ip) 重复登记会更新而不是报错。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("ip", "string", "资产 IP 或域名", true),
                RedteamSessionTools.prop("segment", "string", "所在 C 段（如 10.0.0.0/24）", false),
                RedteamSessionTools.prop("name", "string", "主名称（域名/主机名）", false),
                RedteamSessionTools.prop("provenance", "string", "passive | active", true),
                RedteamSessionTools.prop("tool", "string", "采集工具（curl/nmap/redis-cli…）", true),
                RedteamSessionTools.prop("ports", "string", "端口列表，如 \"80,443,8080\"", false),
                RedteamSessionTools.prop("banner", "string", "服务横幅/标题", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "ip", err) == null
                    || requireString(input, "provenance", err) == null
                    || requireString(input, "tool", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.assetAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** asset_link：关系边。 */
    public static final class Link extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_LINK; }
        @Override public String getDescription() {
            return "写资产关系边：resolves（域名解析）/ exposes（端口暴露）/ contains（包含）"
                    + "/ trusts（信任）/ shares_cert（共享证书）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("src", "string", "源（IP/域名/资产 id）", true),
                RedteamSessionTools.prop("relation", "string", "resolves/exposes/contains/trusts/shares_cert", true),
                RedteamSessionTools.prop("dst", "string", "目标（IP/域名/资产 id）", true),
                RedteamSessionTools.prop("note", "string", "说明", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "src", err) == null
                    || requireString(input, "relation", err) == null
                    || requireString(input, "dst", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.assetLink(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** asset_query：检索。 */
    public static final class Query extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_QUERY; }
        @Override public String getDescription() {
            return "检索资产：按 C 段/端口/服务/指纹/来源（passive/active）/内外网/关键词过滤。"
                    + "子角色回报核对与「先查库避免重复」都走这里。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("segment", "string", "按 C 段过滤", false),
                RedteamSessionTools.prop("keyword", "string", "全文关键词（IP/域名/指纹/标题）", false),
                RedteamSessionTools.prop("port", "number", "按端口过滤", false),
                RedteamSessionTools.prop("scope", "string", "internal | external", false),
                RedteamSessionTools.prop("limit", "number", "最多返回条数（默认 50）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.assetQuery(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** asset_get：单资产详情。 */
    public static final class Get extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_GET; }
        @Override public String getDescription() {
            return "单个资产完整详情：端口、指纹、溯源时间线、关系边。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("asset_id", "number", "资产 id", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("asset_id", -1);
            if (id <= 0) return error("缺少有效的 asset_id。");
            return mapResult(store.assetGet(context.getConversationId(), id));
        }
    }

    /** asset_stats：测绘概览。 */
    public static final class Stats extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_STATS; }
        @Override public String getDescription() {
            return "资产测绘概览：C 段数、资产数、端口/服务/指纹数、被动主动采集条数。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.assetStats(context.getConversationId()));
        }
    }

    /** asset_graph：图谱导出。 */
    public static final class Graph extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_GRAPH; }
        @Override public String getDescription() {
            return "导出资产图谱（C 段→资产→端口→域名解析边）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.assetGraph(context.getConversationId()));
        }
    }

    /** asset_test：测试情况登记（追加式）。 */
    public static final class Test extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_TEST; }
        @Override public String getDescription() {
            return "记录资产的测试情况与攻击面（surface）：状态与说明追加写入，不覆盖历史。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("asset_id", "number", "资产 id", true),
                RedteamSessionTools.prop("status", "string", "测试状态（untested/in-progress/done/blocked）", true),
                RedteamSessionTools.prop("notes", "string", "说明", false),
                RedteamSessionTools.prop("surface", "string", "攻击面摘要", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("asset_id", -1);
            if (id <= 0) return error("缺少有效的 asset_id。");
            String status = requireString(input, "status", err);
            if (status == null) return error(err.toString());
            return mapResult(store.assetTest(context.getConversationId(), id, status,
                    input.optString("notes", ""), input.optString("surface", ""),
                    context.getConversationId()));
        }
    }

    /** asset_assess：易打性评估。 */
    public static final class Assess extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_ASSESS; }
        @Override public String getDescription() {
            return "资产易打性评估：priority（high/medium/low）+ potential（最可能出什么漏洞）"
                    + "+ reason（依据库里真实指纹/端口，不凭域名猜）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("asset_id", "number", "资产 id", true),
                RedteamSessionTools.prop("priority", "string", "high | medium | low", true),
                RedteamSessionTools.prop("potential", "string", "最可能出什么漏洞", true),
                RedteamSessionTools.prop("reason", "string", "判定依据（引用具体指纹/版本/端口）", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("asset_id", -1);
            if (id <= 0) return error("缺少有效的 asset_id。");
            String priority = requireString(input, "priority", err);
            if (priority == null) return error(err.toString());
            return mapResult(store.assetAssess(context.getConversationId(), id, priority,
                    input.optString("potential", ""), input.optString("reason", ""),
                    context.getConversationId()));
        }
    }

    /** asset_timeline：按天聚合发现时间。 */
    public static final class Timeline extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ASSET_TIMELINE; }
        @Override public String getDescription() {
            return "按天聚合资产发现时间（这条什么时候发现的）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (engagementOf(context, err) == null) return error(err.toString());
            // timeline 由 stats 的时间维度承载（接口收敛；原版也是聚合查询）
            return mapResult(store.assetStats(context.getConversationId()));
        }
    }
}
