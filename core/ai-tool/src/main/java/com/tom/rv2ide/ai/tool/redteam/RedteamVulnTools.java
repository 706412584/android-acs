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

import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.RedteamConfigPort;
import com.tom.rv2ide.ai.tool.RedteamSlotPort;
import com.tom.rv2ide.ai.tool.RedteamStorePort;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import org.json.JSONObject;

/**
 * 漏洞与凭据族：vuln_add/query/update、credential_add/list。
 *
 * <p>{@code credential_add} 是<b>敏感档</b>（isSensitiveCall=true）：明文凭据逐次确认、
 * 不可记忆——与 FridaHookTool 同一档位。落库语义（明文进本机库、禁止导出）在
 * RedteamStore 契约里写明。
 */
public final class RedteamVulnTools {

    private RedteamVulnTools() {}

    /** vuln_add：cve 幂等 + 证据必填。 */
    public static final class VulnAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_VULN_ADD; }
        @Override public String getDescription() {
            return "记录漏洞（同 CVE 幂等更新）：severity（critical/high/medium/low/info）、"
                    + "status（candidate=可疑未验证/confirmed=已验证/false_positive/exploited）。"
                    + "**evidence 必填**：原始请求+回显或命令输出——没证据的发现不算数。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("title", "string", "漏洞标题", true),
                RedteamSessionTools.prop("cve", "string", "CVE/CNVD 编号（没有写「无」）", false),
                RedteamSessionTools.prop("severity", "string", "critical/high/medium/low/info", true),
                RedteamSessionTools.prop("status", "string", "candidate/confirmed/false_positive/exploited", true),
                RedteamSessionTools.prop("target", "string", "目标 URL 或 host:port", true),
                RedteamSessionTools.prop("evidence", "string", "证据：原始请求+回显/命令输出（必填）", true),
                RedteamSessionTools.prop("asset_id", "number", "关联资产 id（有就填）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "title", err) == null
                    || requireString(input, "severity", err) == null
                    || requireString(input, "status", err) == null
                    || requireString(input, "evidence", err) == null) {
                return error(err.toString());
            }
            input.put("found_by_agent", "agent");
            input.put("agent", context.getConversationId());
            return mapResult(store.vulnAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** vuln_query：检索。 */
    public static final class VulnQuery extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_VULN_QUERY; }
        @Override public String getDescription() {
            return "检索漏洞：按严重级/状态/CVE/资产/C 段/关键词。"
                    + "exploit 角色开工前先查 status=candidate/confirmed 的候选。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("severity", "string", "按严重级过滤", false),
                RedteamSessionTools.prop("status", "string", "按状态过滤", false),
                RedteamSessionTools.prop("cve", "string", "按 CVE 过滤", false),
                RedteamSessionTools.prop("keyword", "string", "标题/目标关键词", false),
                RedteamSessionTools.prop("limit", "number", "最多返回条数（默认 50）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.vulnQuery(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** vuln_update：状态/级别更新。 */
    public static final class VulnUpdate extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_VULN_UPDATE; }
        @Override public String getDescription() {
            return "更新漏洞状态/级别/证据（验证后 candidate → confirmed 走这里）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("vuln_id", "number", "漏洞 id", true),
                RedteamSessionTools.prop("status", "string", "candidate/confirmed/false_positive/exploited", false),
                RedteamSessionTools.prop("severity", "string", "critical/high/medium/low/info", false),
                RedteamSessionTools.prop("evidence", "string", "补充证据", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            long id = input.optLong("vuln_id", -1);
            if (id <= 0) return error("缺少有效的 vuln_id。");
            return mapResult(store.vulnUpdate(context.getConversationId(), id, RedteamBaseTool.toArgMap(input)));
        }
    }

    /** credential_add：敏感档（明文凭据）。 */
    public static final class CredentialAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_CREDENTIAL_ADD; }
        @Override public String getDescription() {
            return "记录拿到的凭据（host/username/类型/口令）。明文只落本机库（禁止导出/提交），"
                    + "每次登记需要用户确认。同一 (host, username, type) 重复登记会更新。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public boolean isSensitiveCall(JSONObject args) { return true; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("host", "string", "主机/IP:端口", true),
                RedteamSessionTools.prop("username", "string", "用户名", true),
                RedteamSessionTools.prop("secret_type", "string", "password/hash/key/token", true),
                RedteamSessionTools.prop("secret_value", "string", "口令/密钥明文（只落本机库）", true),
                RedteamSessionTools.prop("privilege", "string", "普通/admin/root", false),
                RedteamSessionTools.prop("source", "string", "怎么拿到的（如「爆破」「未授权读取」）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "host", err) == null
                    || requireString(input, "username", err) == null
                    || requireString(input, "secret_type", err) == null
                    || requireString(input, "secret_value", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.credentialAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** credential_list：列出凭据（含明文）。 */
    public static final class CredentialList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_CREDENTIAL_LIST; }
        @Override public String getDescription() {
            return "列出已登记凭据（含明文，便于复用）。仅本机库，不要把内容写进报告正文或导出。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public boolean isSensitiveCall(JSONObject args) { return true; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.credentialList(context.getConversationId()));
        }
    }

    /** 证据账本族（record/verify/upgrade/list/unverified_count）打成一族的私有工具类。 */
    public static final class EvidenceRecord extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_EVIDENCE_RECORD; }
        @Override public String getDescription() {
            return "证据账本：记录一条证据（operation/parameters/result + 置信度）。"
                    + "claimed=子智能体口头报告（指挥者不直接采信）；observed=实测证实；"
                    + "inferred=推测（必须标注）。同一内容哈希必同，重复记录幂等。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("operation", "string", "操作名（如 nmap_scan）", true),
                RedteamSessionTools.prop("result", "string", "JSON 结果", true),
                RedteamSessionTools.prop("parameters", "string", "JSON 参数", false),
                RedteamSessionTools.prop("confidence", "string", "claimed/observed/derived/inferred（默认 inferred）", false),
                RedteamSessionTools.prop("authority", "string", "tool-output/database-record/screenshot/request-replay/subagent-report/operator-input", false),
                RedteamSessionTools.prop("source_agent", "string", "产出的子智能体名（claimed 必填）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            String operation = requireString(input, "operation", err);
            if (operation == null || !input.has("result")) return error(err.toString());
            EvidenceLedger.Record r = new EvidenceLedger.Record();
            r.operation = operation;
            r.result = input.optString("result", "{}");
            r.parameters = input.optString("parameters", "{}");
            r.confidence = input.optString("confidence", "inferred");
            r.authority = input.optString("authority", "tool-output");
            r.sourceAgent = input.optString("source_agent", null);
            r.engagementId = context.getConversationId();
            r.recordedBy = context.getConversationId();
            EvidenceLedger.Outcome outcome = store.evidenceRecord(context.getConversationId(), r);
            if (!outcome.ok) {
                return error(outcome.error);
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("ev_id", outcome.evId);
            out.put("duplicate", outcome.duplicate);
            return ok(out.toString());
        }
    }

    /** evidence_upgrade：claimed → observed。 */
    public static final class EvidenceUpgrade extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_EVIDENCE_UPGRADE; }
        @Override public String getDescription() {
            return "把 claimed/inferred 升级为 observed：子智能体说「拿到了」后，"
                    + "指挥者实测核对，把核验结果（verified_result）写进来升级——"
                    + "没核验的 claimed 永远不进报告。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("claimed_ev_id", "string", "要升级的证据 id", true),
                RedteamSessionTools.prop("verified_result", "string", "实测核验的 JSON 结果（必填，空则拒绝）", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            String evId = requireString(input, "claimed_ev_id", err);
            String verified = input.optString("verified_result", "").trim();
            if (evId == null) return error(err.toString());
            if (verified.isEmpty()) return error("verified_result 必填：写明实测核验的结果，空核验不能升级。");
            return mapResult(store.evidenceUpgrade(context.getConversationId(), evId,
                    context.getConversationId(), verified));
        }
    }

    /** unverified_count：未闭环统计。 */
    public static final class UnverifiedCount extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_UNVERIFIED_COUNT; }
        @Override public String getDescription() {
            return "统计未闭环核实的 claimed/inferred 证据数——复盘时先看这里。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.unverifiedCount(context.getConversationId()));
        }
    }

    /** unknown_record/resolve/list 打包为 unknown 族。 */
    public static final class UnknownRecord extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_UNKNOWN_RECORD; }
        @Override public String getDescription() {
            return "记录作战未解决问题（unknown）：如「22 端口可能是 SSH 但没试出凭据」。"
                    + "severity：low/medium/high/critical。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("question", "string", "未解决的问题", true),
                RedteamSessionTools.prop("severity", "string", "low/medium/high/critical（默认 medium）", false),
                RedteamSessionTools.prop("domain", "string", "领域（web/network/internal/credential…）", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            String question = requireString(input, "question", err);
            if (question == null) return error(err.toString());
            return mapResult(store.unknownRecord(context.getConversationId(), question,
                    input.optString("severity", "medium"),
                    input.optString("domain", "general"),
                    context.getConversationId()));
        }
    }

    public static final class UnknownResolve extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_UNKNOWN_RESOLVE; }
        @Override public String getDescription() {
            return "解决一条作战 unknown：写明结论与证据 id。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("unk_id", "string", "unknown id", true),
                RedteamSessionTools.prop("resolution", "string", "结论（引用证据 id）", true));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            String unkId = requireString(input, "unk_id", err);
            String resolution = requireString(input, "resolution", err);
            if (unkId == null || resolution == null) return error(err.toString());
            return mapResult(store.unknownResolve(context.getConversationId(), unkId, resolution));
        }
    }
}
