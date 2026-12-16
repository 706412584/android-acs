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
 * 得分与报告族：score_list / score_hit / score_chain / score_report / chain_add /
 * chain / http_evidence_add / attack_file_add / attack_file_list。
 *
 * <p>score_hit 的计分判定（25 项规则、档位、G5/G6 倍率、封顶去重）全部在
 * {@link ScoreRules}；被去重/封顶的命中返回原因文案（scoreCapReasonText），
 * 模型能读懂"为什么这条不计分"。
 */
public final class RedteamScoreTools {

    private RedteamScoreTools() {}

    /** score_list：得分面板。 */
    public static final class ScoreList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SCORE_LIST; }
        @Override public String getDescription() {
            return "得分面板：25 项得分点、分值、是否拿下、命中证据、总分。"
                    + "汇报进度与核对成果都以这里的真实数字为准。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.scoreList(context.getConversationId()));
        }
    }

    /** score_hit：记一次得分。 */
    public static final class ScoreHit extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SCORE_HIT; }
        @Override public String getDescription() {
            return "记一次得分。point_code 用 redteam_score_list 里的 code；"
                    + "target 写实际目标（host:port 或 URL）；evidence 引用库里的漏洞/凭据记录。"
                    + "档位差异（普通/管理员）写 points；自建账号必须 self_created=true（不算分）；"
                    + "同目标同口径只计最高那条——被去重的会返回原因。"
                    + "IPv6 目标自动 ×3、大数据规模 data_scale=large 自动 ×2（不突破上限）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("point_code", "string", "得分点 code（见 redteam_score_list）", true),
                RedteamSessionTools.prop("target", "string", "目标（host:port 或完整 URL）", true),
                RedteamSessionTools.prop("evidence", "string", "证据引用（库里的记录 id/原文）", true),
                RedteamSessionTools.prop("points", "number", "本次档位分值（缺省用得分点默认）", false),
                RedteamSessionTools.prop("self_created", "boolean", "是否自建账号（自建不算分）", false),
                RedteamSessionTools.prop("data_scale", "string", "large（超1亿条/10TB）| knowledge-base（G5 翻倍）", false),
                RedteamSessionTools.prop("asset_id", "number", "关联资产 id", false),
                RedteamSessionTools.prop("note", "string", "备注", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "point_code", err) == null
                    || requireString(input, "target", err) == null
                    || requireString(input, "evidence", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.scoreHit(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** score_chain：五阶段攻击链视图。 */
    public static final class ScoreChain extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SCORE_CHAIN; }
        @Override public String getDescription() {
            return "五阶段攻击链视图（信息收集→互联网权限→边界突破→内网权限→靶标权限），"
                    + "含各阶段实际得分与关键步骤。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return mapResult(store.scoreChain(context.getConversationId()));
        }
    }

    /** score_report：复现报告。 */
    public static final class ScoreReport extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_SCORE_REPORT; }
        @Override public String getDescription() {
            return "生成得分链路复现报告（Markdown）：只收已验证/计分成果 + 攻击链 + 复现命令与请求。"
                    + "「账号怎么来的、隧道怎么搭的」来自攻击步骤的 tool/result 原文。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.GENERATE; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            String report = store.scoreReport(context.getConversationId());
            if (report == null || report.isEmpty()) {
                return error("报告为空：还没有已验证的计分成果。");
            }
            return ok(report);
        }
    }

    /** chain_add：写攻击链步骤。 */
    public static final class ChainAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_CHAIN_ADD; }
        @Override public String getDescription() {
            return "写一条攻击链步骤：stage（recon/internet/boundary/internal/target）、"
                    + "title、tool（实际命令/请求原文）、result（实际回显）。"
                    + "报告的「怎么来的」唯一来源——缺步骤的成果写不进报告。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("stage", "string", "recon/internet/boundary/internal/target", true),
                RedteamSessionTools.prop("title", "string", "步骤标题", true),
                RedteamSessionTools.prop("tool", "string", "实际命令/请求原文", true),
                RedteamSessionTools.prop("result", "string", "实际回显/结果", true),
                RedteamSessionTools.prop("asset_id", "number", "关联资产", false),
                RedteamSessionTools.prop("vuln_id", "number", "关联漏洞", false),
                RedteamSessionTools.prop("detail", "string", "补充说明", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "stage", err) == null
                    || requireString(input, "title", err) == null
                    || requireString(input, "tool", err) == null
                    || requireString(input, "result", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.chainAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** chain：读攻击链。 */
    public static final class ChainList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_CHAIN; }
        @Override public String getDescription() { return "读取攻击链步骤（按顺序）。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.chainList(context.getConversationId()));
        }
    }

    /** http_evidence_add：原始报文。 */
    public static final class HttpEvidenceAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_HTTP_EVIDENCE_ADD; }
        @Override public String getDescription() {
            return "保存原始 HTTP 请求/响应——报告会渲染成可直接粘贴 Burp/Yakit 的报文。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("label", "string", "证据标签", true),
                RedteamSessionTools.prop("method", "string", "HTTP 方法", true),
                RedteamSessionTools.prop("url", "string", "完整 URL", true),
                RedteamSessionTools.prop("request", "string", "原始请求报文", true),
                RedteamSessionTools.prop("response", "string", "原始响应报文", false),
                RedteamSessionTools.prop("status", "number", "响应状态码", false),
                RedteamSessionTools.prop("vuln_id", "number", "关联漏洞", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "label", err) == null
                    || requireString(input, "method", err) == null
                    || requireString(input, "url", err) == null
                    || requireString(input, "request", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.httpEvidenceAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    /** attack_file_add / attack_file_list。 */
    public static final class AttackFileAdd extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ATTACK_FILE_ADD; }
        @Override public String getDescription() {
            return "保存实际生效的攻击脚本/POC 到靶标记录（只收验证有效的；target+name 幂等）。";
        }
        @Override public ToolCategory getCategory() { return ToolCategory.WRITE; }
        @Override public JSONObject getParameters() {
            return RedteamSessionTools.schema(
                RedteamSessionTools.prop("target", "string", "目标", true),
                RedteamSessionTools.prop("name", "string", "脚本名", true),
                RedteamSessionTools.prop("kind", "string", "poc/exp/script", false),
                RedteamSessionTools.prop("content", "string", "脚本内容（落盘到靶标目录）", true),
                RedteamSessionTools.prop("description", "string", "说明", false));
        }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            if (requireString(input, "target", err) == null
                    || requireString(input, "name", err) == null
                    || requireString(input, "content", err) == null) {
                return error(err.toString());
            }
            return mapResult(store.attackFileAdd(context.getConversationId(), RedteamBaseTool.toArgMap(input)));
        }
    }

    public static final class AttackFileList extends RedteamBaseTool {
        @Override public String getName() { return ToolNames.REDTEAM_ATTACK_FILE_LIST; }
        @Override public String getDescription() { return "列出已保存的攻击文件。"; }
        @Override public ToolCategory getCategory() { return ToolCategory.READ; }
        @Override public JSONObject getParameters() { return RedteamSessionTools.schema(); }
        @Override protected ToolResult doExecute(JSONObject input, ToolContext context,
                RedteamStorePort store, RedteamSlotPort slot, RedteamConfigPort config) {
            StringBuilder err = new StringBuilder();
            if (RedteamAssetTools.engagementOf(context, err) == null) return error(err.toString());
            return listResult(store.attackFileList(context.getConversationId()));
        }
    }
}
