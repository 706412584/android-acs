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
 * POC 知识库族（跨靶标共享，root 级 knowledge.db）：search/get/add/list/update/use。
 */
public final class RedteamPocTools {

    private RedteamPocTools() {}

    public static final class PocSearch extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_SEARCH; }
        @Override public String getDescription() {
            return "跨靶标搜索 POC/EXP 知识库（按关键词/归类）：先查库避免重复造轮子。"
                    + "category：rce/deserialization/file-upload/sqli/unauthorized/auth-bypass/"
                    + "weak-password/ssrf/xxe/path-traversal/info-leak/privesc/tunnel/other。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("query", "string", "关键词（组件名/CVE/标题）", false),
                RedteamSessionTools.prop("category", "string", "按归类过滤", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            return mapResult(store.pocSearch(
                    input.optString("query", ""), input.optString("category", "")));
        }
    }

    public static final class PocGet extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_GET; }
        @Override public String getDescription() { return "按 code 取一条 POC 全文（含用法与验证标记）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("code", "string", "POC 的稳定 code", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String code = requireString(input, "code", new StringBuilder());
            if (code == null) return error("缺少必填参数 code。");
            return mapResult(store.pocGet(code));
        }
    }

    public static final class PocAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_ADD; }
        @Override public String getDescription() {
            return "新增一条 POC/EXP 到知识库（code 稳定标识，同 code 幂等更新）。"
                    + "写清 component/versions/usage，验证过才置 verified=true 并写 verified_note。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("code", "string", "稳定标识（slug）", true),
                RedteamSessionTools.prop("title", "string", "标题", true),
                RedteamSessionTools.prop("component", "string", "组件/产品", false),
                RedteamSessionTools.prop("versions", "string", "影响版本", false),
                RedteamSessionTools.prop("cve", "string", "CVE 编号", false),
                RedteamSessionTools.prop("category", "string", "归类（见 poc_search）", false),
                RedteamSessionTools.prop("usage", "string", "用法/命令示例", false),
                RedteamSessionTools.prop("content", "string", "正文（脚本/POC/原始请求）", false),
                RedteamSessionTools.prop("verified", "boolean", "是否实测验证过", false),
                RedteamSessionTools.prop("verified_note", "string", "验证证据（哪台目标、什么回显）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            if (requireString(input, "code", new StringBuilder()) == null
                    || requireString(input, "title", new StringBuilder()) == null) {
                return error("缺少必填参数 code / title。");
            }
            return mapResult(store.pocAdd(RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class PocList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_LIST; }
        @Override public String getDescription() { return "列出知识库条目（code/标题/归类/验证状态/复用次数）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            return mapResult(store.pocSearch("", ""));
        }
    }

    public static final class PocUpdate extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_UPDATE; }
        @Override public String getDescription() { return "更新 POC 条目（usage/content/verified 等）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("code", "string", "POC code", true),
                RedteamSessionTools.prop("usage", "string", "更新用法", false),
                RedteamSessionTools.prop("content", "string", "更新正文", false),
                RedteamSessionTools.prop("verified", "boolean", "更新验证状态", false),
                RedteamSessionTools.prop("verified_note", "string", "验证证据", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String code = requireString(input, "code", new StringBuilder());
            if (code == null) return error("缺少必填参数 code。");
            return mapResult(store.pocUpdate(code, RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class PocUse extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_POC_USE; }
        @Override public String getDescription() {
            return "标记某 POC 被用在了哪个靶标/资产上（复用计数 +1，溯源用）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("code", "string", "POC code", true),
                RedteamSessionTools.prop("used_on", "string", "用在哪个靶标/资产", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String code = requireString(input, "code", new StringBuilder());
            String usedOn = requireString(input, "used_on", new StringBuilder());
            if (code == null || usedOn == null) return error("缺少必填参数 code / used_on。");
            return mapResult(store.pocUse(code, usedOn));
        }
    }

    /** 角色稿族：role_prompt / roles。 */
    public static final class Roles extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ROLES; }
        @Override public String getDescription() {
            return "列出红队执行角色与职责标题（recon/assess/vuln-scan/exploit/internal）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            return listResult(store.roles());
        }
    }

    public static final class RolePrompt extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ROLE_PROMPT; }
        @Override public String getDescription() {
            return "查看某角色当前生效的系统提示（只读）：用户改过角色稿时能看到实际生效版本。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("role", "string", "角色 code（recon/assess/vuln-scan/exploit/internal/commander）", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String role = requireString(input, "role", new StringBuilder());
            if (role == null) return error("缺少必填参数 role。");
            return mapResult(store.rolePrompt(role));
        }
    }

    public static final class RolePromptReset extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ROLE_PROMPT_RESET; }
        @Override public String getDescription() {
            return "角色稿恢复内置默认（role 省略时全部恢复）。用户改坏角色稿时的回退入口。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("role", "string", "要恢复的角色（省略=全部）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            String role = input.optString("role", "").trim();
            return mapResult(store.rolePromptReset(role.isEmpty() ? null : role));
        }
    }
}
