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
import org.json.JSONObject;

/**
 * 入口与通道族：webshell/tunnel/access/sessions。
 *
 * <p>WebShell 只收加密马（beholder/godzilla 类，即原版 ice/godzilla 语义）；
 * 隧道的 entry_kind 必须如实——self-only（只在自己 VPS/自建侧开的服务）不算突破，
 * 这是计分边界的一部分。
 */
public final class RedteamAccessTools {

    private RedteamAccessTools() {}

    /** webshell_add：登记可控入口。 */
    public static final class WebshellAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_WEBSHELL_ADD; }
        @Override public String getDescription() {
            return "登记已上线的 WebShell（shell_type 如 beholder/godzilla、url、pass_key、privilege）。"
                    + "同一 (url, pass_key) 幂等更新。智能体后续可随时复用——打到最后别忘了还有马。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public boolean isSensitiveCall(JSONObject args) { return true; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("url", "string", "WebShell URL", true),
                RedteamSessionTools.prop("shell_type", "string", "beholder/godzilla/other", true),
                RedteamSessionTools.prop("pass_key", "string", "连接密码/密钥", true),
                RedteamSessionTools.prop("privilege", "string", "www-data/root/…", false),
                RedteamSessionTools.prop("asset_id", "number", "关联资产 id", false),
                RedteamSessionTools.prop("note", "string", "备注", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "url", err) == null
                    || requireString(input, "shell_type", err) == null
                    || requireString(input, "pass_key", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.webshellAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class WebshellList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_WEBSHELL_LIST; }
        @Override public String getDescription() { return "列出已登记 WebShell 与状态。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.webshellList(context.getConversationId()));
        }
    }

    public static final class WebshellUpdate extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_WEBSHELL_UPDATE; }
        @Override public String getDescription() { return "更新 WebShell 上下线状态（status: online/offline/dead）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("id", "number", "WebShell id", true),
                RedteamSessionTools.prop("status", "string", "online/offline/dead", true),
                RedteamSessionTools.prop("note", "string", "状态说明", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("id", -1);
            String status = requireString(input, "status", err);
            if (id <= 0 || status == null) return error(err.toString());
            return mapResult(store.webshellUpdate(context.getConversationId(), id, status,
                    input.optString("note", "")));
        }
    }

    /** tunnel_add：entry_kind 必填（self-only 如实标注）。 */
    public static final class TunnelAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_TUNNEL_ADD; }
        @Override public String getDescription() {
            return "登记内网隧道：kind（suo5/chisel/frp/ssh-r/socks5）、listen（监听地址）、"
                    + "entry（入口）、reach（可达网段）。**entry_kind 必须如实**："
                    + "target-outbound/target-http/target-agent 算跨越靶标边界；"
                    + "self-only（只在自己 VPS/自建侧开的）不算突破，如实标注后不计分。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("kind", "string", "suo5/chisel/frp/ssh-r/socks5", true),
                RedteamSessionTools.prop("listen", "string", "监听地址（如 socks5://127.0.0.1:1080）", true),
                RedteamSessionTools.prop("entry", "string", "入口（WebShell URL 或目标侧端点）", true),
                RedteamSessionTools.prop("entry_kind", "string", "target-outbound/target-http/target-agent/self-only", true),
                RedteamSessionTools.prop("reach", "string", "实测可达的内网网段", false),
                RedteamSessionTools.prop("webshell_id", "number", "关联 WebShell id", false),
                RedteamSessionTools.prop("command", "string", "搭建命令原文", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "kind", err) == null
                    || requireString(input, "listen", err) == null
                    || requireString(input, "entry", err) == null
                    || requireString(input, "entry_kind", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.tunnelAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class TunnelList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_TUNNEL_LIST; }
        @Override public String getDescription() { return "列出隧道（含 entry_kind 与实测状态）。内网渗透开工前先看这里。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.tunnelList(context.getConversationId()));
        }
    }

    public static final class TunnelUpdate extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_TUNNEL_UPDATE; }
        @Override public String getDescription() { return "更新隧道状态（active/dead）与实测可达网段。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("id", "number", "隧道 id", true),
                RedteamSessionTools.prop("status", "string", "active/dead", true),
                RedteamSessionTools.prop("reach", "string", "更新可达网段", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("id", -1);
            String status = requireString(input, "status", err);
            if (id <= 0 || status == null) return error(err.toString());
            return mapResult(store.tunnelUpdate(context.getConversationId(), id, status,
                    input.optString("reach", "")));
        }
    }

    public static final class AccessAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ACCESS_ADD; }
        @Override public String getDescription() {
            return "记录一次成功访问会话（vnc/rdp/ssh/web-shell/db）与权限级别——横向移动的起点。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public boolean isSensitiveCall(JSONObject args) { return true; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("host", "string", "主机", true),
                RedteamSessionTools.prop("method", "string", "vnc/rdp/ssh/web-shell/db", true),
                RedteamSessionTools.prop("username", "string", "使用的账号", false),
                RedteamSessionTools.prop("privilege", "string", "普通/admin/root", false),
                RedteamSessionTools.prop("session_ref", "string", "会话标识/证据引用", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "host", err) == null
                    || requireString(input, "method", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.accessAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** sessions：一屏总览。 */
    public static final class Sessions extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SESSIONS; }
        @Override public String getDescription() {
            return "一屏总览：WebShell/隧道/凭据/访问会话及在线统计。指挥者核对子角色回报、"
                    + "决定下一步派谁时先看这里。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.sessions(context.getConversationId()));
        }
    }
}
