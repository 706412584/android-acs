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

import java.util.List;
import java.util.Map;

/**
 * 红队靶标事实库的存储端口。
 *
 * <p><b>为什么是接口而不是类</b>：core/ai-tool 是纯 Java 模块，不能依赖
 * {@code android.database.sqlite}。schema 与业务逻辑（schema/计分/证据/报告/槽门）
 * 都在本模块、可 JVM 单测；Android SQLite 实现放 app 层
 * （{@code RedteamStoreImpl extends SQLiteOpenHelper}），经 {@code ToolContext}
 * 端口注入——与 u2Proxy/signing 端口同一模式。
 *
 * <p>方法词汇对齐 dsh-purge {@code dispatch()} 的 op 名，工具层（T3.2）直接按这套
 * 词汇做薄封装；返回值统一 {@code JSONObject}，让工具层可以原样回给模型。
 *
 * <p>实现约定：
 * <ul>
 *   <li>所有方法<b>不得抛异常</b>表达失败——失败时返回 {@code {"ok": false, "error": ...}}；
 *   <li>写方法幂等的要幂等（asset_add 按唯一键 upsert、credential 按 host+user+type 去重）；</li>
 *   <li>靶标（engagement）按会话绑定：{@link #bindEngagement} 记录会话→靶标映射，
 *       子会话继承父会话的绑定（实现方按会话 id 体系处理）；</li>
 *   <li>明文凭据（credential.secret_value）只落本机库，实现方不得打进任何日志。</li>
 * </ul>
 */
public interface RedteamStore {

    /* ------------------------------------------------------------------ 靶标与会话 */

    /**
     * 打开/创建靶标并绑定到会话；幂等（同名靶标复用同一资产库）。
     *
     * @param authorization 授权依据说明（自建靶场/授权编号/授权人）；必填，
     *                      实现方必须随靶标存档并在 sessionInfo 里可查
     */
    Map<String, Object> openEngagement(String conversationId, String unitName,
            String authorization, String note);

    /** 把已有靶标绑定到当前会话（多会话并行时各自绑定，互不串写）。 */
    Map<String, Object> bindEngagement(String conversationId, String engagementId);

    /** 当前会话的绑定链（会话 id、父会话、靶标）。 */
    Map<String, Object> sessionInfo(String conversationId);

    /** 列出全部靶标（id、单位名、资产数、创建时间）。 */
    List<Map<String, Object>> listEngagements();

    /** 关闭靶标并清空其槽位。 */
    Map<String, Object> closeEngagement(String engagementId);

    /* ------------------------------------------------------------------ 资产 */

    /** 幂等 upsert 资产 + 端口/服务/指纹；必须标 provenance(passive/active) 与 tool。 */
    Map<String, Object> assetAdd(String engagementId, Map<String, Object> args);

    /** 写资产关系边（resolves/exposes/contains/trusts/shares_cert）。 */
    Map<String, Object> assetLink(String engagementId, Map<String, Object> args);

    /** 检索资产（C 段/端口/服务/指纹/来源/内外网/排序/关键词）。 */
    List<Map<String, Object>> assetQuery(String engagementId, Map<String, Object> filter);

    /** 单资产完整详情（端口、指纹、溯源时间线、关系边）。 */
    Map<String, Object> assetGet(String engagementId, long assetId);

    /** 测绘概览（C 段/资产/端口/服务/指纹/被动主动条数）。 */
    Map<String, Object> assetStats(String engagementId);

    /** 导出资产图谱（C 段→资产→端口→域名解析边）。 */
    Map<String, Object> assetGraph(String engagementId);

    /** 记录资产测试情况/surface（追加式）。 */
    Map<String, Object> assetTest(String engagementId, long assetId, String status,
            String notes, String surface, String updatedBy);

    /** 易打性评估：priority/potential/reason。 */
    Map<String, Object> assetAssess(String engagementId, long assetId,
            String priority, String potential, String reason, String assessedBy);

    /* ------------------------------------------------------------------ 漏洞 / 凭据 / 证据 */

    /** 记录漏洞（cve 幂等），severity/status + 证据必填。 */
    Map<String, Object> vulnAdd(String engagementId, Map<String, Object> args);

    /** 按严重级/状态/CVE/资产/C 段/关键词检索漏洞。 */
    List<Map<String, Object>> vulnQuery(String engagementId, Map<String, Object> filter);

    /** 更新漏洞状态/级别/证据。 */
    Map<String, Object> vulnUpdate(String engagementId, long vulnId, Map<String, Object> patch);

    /** 记凭据（secret_value 明文 + secret_ref 指向证据文件）。 */
    Map<String, Object> credentialAdd(String engagementId, Map<String, Object> args);

    /** 列出凭据（含明文——仅本机，禁止导出/提交）。 */
    List<Map<String, Object>> credentialList(String engagementId);

    /** 证据账本（见 {@link EvidenceLedger}）。 */
    EvidenceLedger.Outcome evidenceRecord(String engagementId, EvidenceLedger.Record record);

    /** 把 claimed/inferred 升级为 observed（子智能体回报核对后的动作）。 */
    Map<String, Object> evidenceUpgrade(String engagementId, String claimedEvId,
            String verifiedBy, String verifiedResult);

    /** 统计未闭环核实的 claimed/inferred。 */
    Map<String, Object> unverifiedCount(String engagementId);

    /** 未解决问题（作战 unknown）记录/解决。 */
    Map<String, Object> unknownRecord(String engagementId, String question,
            String severity, String domain, String recordedBy);

    Map<String, Object> unknownResolve(String engagementId, String unkId, String resolution);

    /* ------------------------------------------------------------------ WebShell / 隧道 / 访问会话 */

    /** 登记 WebShell（强制 beholder/godzilla 加密马，url/pass_key/privilege）。 */
    Map<String, Object> webshellAdd(String engagementId, Map<String, Object> args);

    List<Map<String, Object>> webshellList(String engagementId);

    Map<String, Object> webshellUpdate(String engagementId, long id, String status, String note);

    /** 登记/更新内网隧道（entry_kind 判断是否真的跨越靶标边界；self-only 不算突破）。 */
    Map<String, Object> tunnelAdd(String engagementId, Map<String, Object> args);

    List<Map<String, Object>> tunnelList(String engagementId);

    Map<String, Object> tunnelUpdate(String engagementId, long id, String status, String note);

    /** 记录成功访问会话（vnc/rdp/ssh/web-shell/db，privilege）。 */
    Map<String, Object> accessAdd(String engagementId, Map<String, Object> args);

    /** 一屏总览 WebShell/隧道/凭据/访问会话及在线统计。 */
    Map<String, Object> sessions(String engagementId);

    /* ------------------------------------------------------------------ 得分 / 攻击链 / 报告 */

    /** 得分面板（得分点/分值/是否拿下/命中证据/总分）。 */
    Map<String, Object> scoreList(String engagementId);

    /**
     * 记一次得分（25 项规则、多档位、self_created 校验、G5/G6 倍率）。
     * 返回带 capped 标记与原因文案（{@code ScoreRules.scoreCapReasonText}）。
     */
    Map<String, Object> scoreHit(String engagementId, Map<String, Object> args);

    /** 五阶段攻击链视图（信息收集→互联网权限→边界突破→内网权限→靶标权限）。 */
    Map<String, Object> scoreChain(String engagementId);

    /** 得分链路复现报告（只收计分成果，含复现命令/请求）。 */
    String scoreReport(String engagementId);

    /** 写/读攻击链步骤（tool/target/result/evidence，报告"怎么来的"唯一来源）。 */
    Map<String, Object> chainAdd(String engagementId, Map<String, Object> args);

    List<Map<String, Object>> chainList(String engagementId);

    /** 保存原始 HTTP 请求/响应（报告渲染成可粘贴 Burp/Yakit 报文）。 */
    Map<String, Object> httpEvidenceAdd(String engagementId, Map<String, Object> args);

    /** 保存/列出实际生效的攻击脚本到靶标目录。 */
    Map<String, Object> attackFileAdd(String engagementId, Map<String, Object> args);

    List<Map<String, Object>> attackFileList(String engagementId);

    /* ------------------------------------------------------------------ 证据截图 */

    /**
     * 登记证据截图：库里只存元数据（file/sha256/bytes），
     * 图片本体由实现方落盘到 {@code engagements/<id>/shots/}。
     */
    Map<String, Object> shotAdd(String engagementId, Map<String, Object> args);

    List<Map<String, Object>> shotList(String engagementId, Map<String, Object> filter);

    Map<String, Object> shotDelete(String engagementId, long id);

    /* ------------------------------------------------------------------ POC 知识库 */

    Map<String, Object> pocSearch(String query, String category);

    Map<String, Object> pocAdd(Map<String, Object> args);

    Map<String, Object> pocGet(String code);

    Map<String, Object> pocUpdate(String code, Map<String, Object> patch);

    Map<String, Object> pocUse(String code, String usedOn);

    /* ------------------------------------------------------------------ 角色稿 */

    /** 查看某角色当前生效系统提示（只读）。 */
    Map<String, Object> rolePrompt(String role);

    /** 列出角色与职责标题。 */
    List<Map<String, Object>> roles();

    /** 角色稿恢复内置默认（可单个；role 为 null 时全部）。 */
    Map<String, Object> rolePromptReset(String role);
}
