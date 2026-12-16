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
 * 证据截图族（shot_add/list/delete）。
 *
 * <p>与原版语义一致：库里只存元数据，图片本体落盘到靶标目录——Android 侧由
 * RedteamStore 实现（app 层）负责把 {@code content}（base64 或文件路径）落到
 * {@code engagements/<id>/shots/}，库里只记 file/sha256/bytes。
 *
 * <p>{@code session_check}（真实 TCP/HTTP 实测连通性）也归本族：它不是 store 操作，
 * 需要 host 侧网络探测——Android 侧实现走 {@code shell_execute} 的后端（curl），
 * 这里只做登记状态更新，探测本身由实现方的 {@code sessionCheck} 完成或由模型
 * 直接调 shell_execute 后用 {@code webshell_update}/{@code tunnel_update} 回写。
 */
public final class RedteamShotTools {

    private RedteamShotTools() {}

    public static final class ShotAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SHOT_ADD; }
        @Override public String getDescription() {
            return "登记得分证据截图：kind=screenshot（现场截图）或 card（由记录生成的证据摘录卡，"
                    + "报告里分开标注）。content 传 base64 图像或本机文件路径；库里只存元数据与哈希。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("label", "string", "截图说明", true),
                RedteamSessionTools.prop("content", "string", "base64 图像或本机文件路径", true),
                RedteamSessionTools.prop("kind", "string", "screenshot | card（默认 screenshot）", false),
                RedteamSessionTools.prop("point_code", "string", "关联得分点 code", false),
                RedteamSessionTools.prop("asset_id", "number", "关联资产", false),
                RedteamSessionTools.prop("vuln_id", "number", "关联漏洞", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "label", err) == null
                    || requireString(input, "content", err) == null) {
                return error(err.toString());
            }
            Map<String, Object> args = RedteamBaseTool.toArgMap(input);
            args.put("recorded_by", context.getConversationId());
            return mapResult(store.shotAdd(context.getConversationId(), args));
        }
    }

    public static final class ShotList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SHOT_LIST; }
        @Override public String getDescription() { return "列出证据截图（元数据；按得分点/资产/漏洞过滤）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("point_code", "string", "按得分点过滤", false),
                RedteamSessionTools.prop("asset_id", "number", "按资产过滤", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.shotList(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class ShotDelete extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SHOT_DELETE; }
        @Override public String getDescription() { return "删除一条证据截图记录（文件保留，记录移除）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("id", "number", "截图记录 id", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("id", -1);
            if (id <= 0) return error("缺少有效的 id。");
            return mapResult(store.shotDelete(context.getConversationId(), id));
        }
    }

    /**
     * session_check：连通性实测的登记入口。
     * 说明文案引导模型用 shell_execute 做真实探测，本工具只做批量状态回写。
     */
    public static final class SessionCheck extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SESSION_CHECK; }
        @Override public String getDescription() {
            return "回写实测连通性结果：先自己用 shell_execute（curl / nc）实测各 WebShell 与隧道，"
                    + "然后把结果（id + status + latency_ms + note）列表传入，本工具批量更新状态。"
                    + "隧道要能真的访问到内网目标才算打通。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            JSONObject items = new JSONObject();
            items.put("type", "array");
            items.put("description", "实测结果列表");
            JSONObject item = new JSONObject();
            item.put("type", "object");
            JSONObject itemProps = new JSONObject();
            itemProps.put("kind", new JSONObject().put("type", "string").put("description", "webshell | tunnel"));
            itemProps.put("id", new JSONObject().put("type", "number"));
            itemProps.put("status", new JSONObject().put("type", "string").put("description", "online/offline/active/dead"));
            itemProps.put("latency_ms", new JSONObject().put("type", "number"));
            itemProps.put("note", new JSONObject().put("type", "string"));
            item.put("properties", itemProps);
            items.put("items", item);
            JSONObject schema = RedteamSessionTools.schema();
            schema.getJSONObject("properties").put("results", items);
            schema.put("required", new org.json.JSONArray().put("results"));
            return schema;
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            org.json.JSONArray results = input.optJSONArray("results");
            if (results == null || results.length() == 0) {
                return error("results 必填：先实测（shell_execute curl/nc），再回写结果列表。");
            }
            int updated = 0;
            StringBuilder problems = new StringBuilder();
            for (int i = 0; i < results.length(); i++) {
                JSONObject item = results.optJSONObject(i);
                if (item == null) continue;
                String kind = item.optString("kind", "");
                long id = item.optLong("id", -1);
                String status = item.optString("status", "");
                if (id <= 0 || status.isEmpty()) {
                    problems.append("第 ").append(i + 1).append(" 条缺 kind/id/status；");
                    continue;
                }
                Map<String, Object> m = new HashMap<>();
                m.put("latency_ms", item.optLong("latency_ms", -1));
                m.put("note", item.optString("note", ""));
                boolean ok;
                if ("webshell".equals(kind)) {
                    ok = store.webshellUpdate(context.getConversationId(), id, status,
                            item.optString("note", "")).get("ok") != Boolean.FALSE;
                } else if ("tunnel".equals(kind)) {
                    ok = store.tunnelUpdate(context.getConversationId(), id, status,
                            item.optString("reach", "")).get("ok") != Boolean.FALSE;
                } else {
                    problems.append("未知 kind: ").append(kind).append("；");
                    continue;
                }
                if (ok) updated++;
            }
            JSONObject out = new JSONObject();
            out.put("ok", problems.length() == 0);
            out.put("updated", updated);
            if (problems.length() > 0) out.put("problems", problems.toString());
            java.util.Map<String, Object> result = new HashMap<>();
            for (String key : out.keySet()) {
                result.put(key, out.get(key));
            }
            return mapResult(result);
        }
    }
}
