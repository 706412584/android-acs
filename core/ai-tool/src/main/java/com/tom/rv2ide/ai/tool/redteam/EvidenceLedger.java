/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; redteam evidence ledger originally from
 * Jueze-2019/dsh-redteam-mode. Modifications for AndroidCodeStudio are
 * licensed under GPLv3 or later.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tom.rv2ide.ai.tool.redteam;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 红队证据账本（移植自 dsh-purge {@code lib/redteam/evidence-ledger.mjs}）。
 *
 * <p>四档置信度的红队语义：
 * <ul>
 *   <li>{@code claimed}  = 子智能体口头报告的"我拿到了"——<b>指挥者绝不能直接信</b></li>
 *   <li>{@code observed} = 实际工具回显/库记录证实的——核对后才采信</li>
 *   <li>{@code derived}  = 从 observed 证据推理出来的</li>
 *   <li>{@code inferred} = 推测，必须标注</li>
 * </ul>
 *
 * <p>每条 evidence 有 {@code ev_id = "ev_" + sha256(规范化语义)}——同一内容哈希必同，
 * 改一字哈希就变，落库时可验"子智能体说 A、库里记的是不是真的 A"。
 *
 * <p><b>为什么规范化要用 TreeMap 而不是任意 Map</b>：JSON 键序不同语义相同，
 * 规范化必须键按字典序排列，否则同一条证据两次计算会得到不同哈希，
 * "哈希必同"的验证语义就塌了。
 */
public final class EvidenceLedger {

    /** 四档置信度，按"可信度从低到可以采信"排列（顺序即展示顺序）。 */
    public static final List<String> CONFIDENCE =
            Collections.unmodifiableList(Arrays.asList("claimed", "observed", "derived", "inferred"));

    /** 六种权威来源。 */
    public static final List<String> AUTHORITY = Collections.unmodifiableList(Arrays.asList(
            "tool-output",      // 直接工具回显（nmap/fscan/curl 原始输出）
            "database-record",  // 库里已有的行
            "screenshot",       // 现场截图
            "request-replay",   // HTTP 原始请求重放成功
            "subagent-report",  // 子智能体回报（= claimed，必须核对）
            "operator-input")); // 用户/操作者提供

    /** 子智能体回报必须经过核实才能升级为 observed。 */
    public static final Set<String> REQUIRES_VERIFICATION =
            Collections.unmodifiableSet(new java.util.HashSet<>(Arrays.asList("claimed", "inferred")));

    /* ------------------------------------------------------------------ 哈希 */

    /**
     * 规范化 JSON：键按码点排序，语义相同哈希必同。
     *
     * <p>org.json 的 {@link JSONObject} 内部用 HashMap，迭代序不稳定，
     * 因此不能 {@code toString()} 了事；必须逐键取值递归成 TreeMap 再序列化。
     */
    public static String canonicalize(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "null";
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (String key : obj.keySet()) {
                sorted.put(key, obj.get(key));
            }
            StringBuilder sb = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<String, Object> e : sorted.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(quote(e.getKey())).append(':').append(canonicalize(e.getValue()));
            }
            return sb.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < arr.length(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(canonicalize(arr.get(i)));
            }
            return sb.append(']').toString();
        }
        if (value instanceof String) {
            return quote((String) value);
        }
        return value.toString(); // 数字/布尔：org.json 序列化即规范形
    }

    private static String quote(String s) {
        return JSONObject.quote(s);
    }

    /** 计算 evidence 的语义哈希（{@code ev_} 前缀的 hex）。 */
    public static String evidenceId(Object semantic) {
        return "ev_" + sha256Hex(canonicalize(semantic));
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /** 字节级 SHA-256：截图等二进制内容必须按原始字节哈希（不能先转字符串）。 */
    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(data == null ? new byte[0] : data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 必备算法；真走到这里说明运行环境已损坏，抛出来比静默哈希错好
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /* ------------------------------------------------------------------ DDL */

    /** 证据账本三张表（独立于业务 schema），照搬原版 EVIDENCE_LEDGER_DDL。 */
    public static final String DDL = "\n"
            + "CREATE TABLE IF NOT EXISTS evidence (\n"
            + "  ev_id TEXT PRIMARY KEY,\n"
            + "  confidence TEXT NOT NULL CHECK(confidence IN ('claimed','observed','derived','inferred')),\n"
            + "  authority TEXT NOT NULL,\n"
            + "  operation TEXT NOT NULL,\n"
            + "  parameters TEXT NOT NULL DEFAULT '{}',\n"
            + "  result TEXT NOT NULL,\n"
            + "  raw_ref TEXT,\n"
            + "  limitations TEXT NOT NULL DEFAULT '[]',\n"
            + "  supporting_ev_ids TEXT NOT NULL DEFAULT '[]',\n"
            + "  recorded_by TEXT,\n"
            + "  recorded_at TEXT,\n"
            + "  source_agent TEXT,\n"
            + "  engagement_id TEXT\n"
            + ");\n"
            + "CREATE INDEX IF NOT EXISTS ix_evidence_operation ON evidence(operation);\n"
            + "CREATE INDEX IF NOT EXISTS ix_evidence_confidence ON evidence(confidence);\n"
            + "CREATE INDEX IF NOT EXISTS ix_evidence_engagement ON evidence(engagement_id);\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS evidence_verification (\n"
            + "  claim_id TEXT PRIMARY KEY REFERENCES evidence(ev_id),\n"
            + "  observation_id TEXT NOT NULL REFERENCES evidence(ev_id)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS residual_unknown (\n"
            + "  unk_id TEXT PRIMARY KEY,\n"
            + "  revision INTEGER NOT NULL DEFAULT 1,\n"
            + "  question TEXT NOT NULL,\n"
            + "  status TEXT NOT NULL DEFAULT 'open'\n"
            + "    CHECK(status IN ('open','investigating','blocked','contradicted','resolved','withdrawn')),\n"
            + "  severity TEXT NOT NULL DEFAULT 'medium'\n"
            + "    CHECK(severity IN ('low','medium','high','critical')),\n"
            + "  domain TEXT NOT NULL DEFAULT 'general',\n"
            + "  scope_digest TEXT,\n"
            + "  supporting_ev_ids TEXT NOT NULL DEFAULT '[]',\n"
            + "  contradicting_ev_ids TEXT NOT NULL DEFAULT '[]',\n"
            + "  required_authority TEXT,\n"
            + "  required_confidence TEXT,\n"
            + "  recommended_probe TEXT,\n"
            + "  resolution TEXT,\n"
            + "  recorded_by TEXT,\n"
            + "  recorded_at TEXT,\n"
            + "  resolved_at TEXT,\n"
            + "  engagement_id TEXT\n"
            + ");\n"
            + "CREATE INDEX IF NOT EXISTS ix_unknown_status ON residual_unknown(status);\n"
            + "CREATE INDEX IF NOT EXISTS ix_unknown_engagement ON residual_unknown(engagement_id);\n";

    /* ------------------------------------------------------------------ 记录请求与结果 */

    /** 一条 evidence 记录请求（字段语义见原版 record() 注释）。 */
    public static final class Record {
        public String operation;
        public String parameters = "{}";
        public String result;
        public String confidence = "inferred";
        public String authority = "tool-output";
        public List<String> limitations = Collections.emptyList();
        public List<String> supportingEvIds = Collections.emptyList();
        public String recordedBy;
        public String sourceAgent;
        public String engagementId;
        public String rawRef;
    }

    /** record/verify/upgrade 的结果。 */
    public static final class Outcome {
        public final boolean ok;
        public final String evId;
        public final boolean duplicate;
        public final String error;
        public final boolean matched;      // verify 用
        public final String expectedEvId;  // verify 用
        public final String note;

        private Outcome(boolean ok, String evId, boolean duplicate, String error,
                boolean matched, String expectedEvId, String note) {
            this.ok = ok;
            this.evId = evId;
            this.duplicate = duplicate;
            this.error = error;
            this.matched = matched;
            this.expectedEvId = expectedEvId;
            this.note = note;
        }

        public static Outcome ok(String evId, boolean duplicate) {
            return new Outcome(true, evId, duplicate, null, false, null, null);
        }

        public static Outcome fail(String error) {
            return new Outcome(false, null, false, error, false, null, null);
        }

        public static Outcome matched(String evId, String note) {
            return new Outcome(true, null, false, null, true, evId, note);
        }

        public static Outcome unmatched(String expectedEvId, String note) {
            return new Outcome(false, null, false, null, false, expectedEvId, note);
        }
    }

    /* ------------------------------------------------------------------ 校验（纯函数，JVM 可测） */

    /**
     * 记录前的参数校验 + 语义哈希计算。与存储解耦：实现方（app 层 SQLite）先调这里拿
     * {@code evId}，校验失败的错误文案与原版逐字一致。
     */
    public static Outcome validate(Record input) {
        if (input == null || input.operation == null || input.operation.isEmpty()) {
            return Outcome.fail("operation is required and must be a string");
        }
        if (input.result == null) {
            return Outcome.fail("result is required");
        }
        if (!CONFIDENCE.contains(input.confidence)) {
            return Outcome.fail("confidence must be one of " + String.join(",", CONFIDENCE));
        }
        if (!AUTHORITY.contains(input.authority)) {
            return Outcome.fail("authority must be one of " + String.join(",", AUTHORITY));
        }
        boolean claimedLike = "claimed".equals(input.confidence)
                || "subagent-report".equals(input.authority);
        if (claimedLike && (input.sourceAgent == null || input.sourceAgent.trim().isEmpty())) {
            return Outcome.fail("source_agent required for claims and subagent reports");
        }
        if ("observed".equals(input.confidence) && "subagent-report".equals(input.authority)) {
            return Outcome.fail("subagent-report requires verification");
        }
        String evId = semanticId(input);
        return Outcome.ok(evId, false);
    }

    /** 一条记录的语义哈希（operation/parameters/result/confidence/authority/limitations/supporting）。 */
    public static String semanticId(Record input) {
        Map<String, Object> semantic = new LinkedHashMap<>();
        semantic.put("operation", input.operation);
        semantic.put("parameters", parseOrRaw(input.parameters));
        semantic.put("result", parseOrRaw(input.result));
        semantic.put("confidence", input.confidence);
        semantic.put("authority", input.authority);
        semantic.put("limitations", new ArrayList<>(input.limitations));
        semantic.put("supporting_ev_ids", new ArrayList<>(input.supportingEvIds));
        return evidenceId(semantic);
    }

    /**
     * JSON 字符串解析为结构化值参与哈希；解析失败按原文参与（不会把坏 JSON 静默变成 "null"，
     * 否则两条内容不同的坏记录会撞哈希）。
     */
    private static Object parseOrRaw(String json) {
        if (json == null) {
            return JSONObject.NULL;
        }
        String trimmed = json.trim();
        if (trimmed.isEmpty()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(trimmed);
        } catch (Exception e) {
            try {
                return new JSONArray(trimmed);
            } catch (Exception e2) {
                return json;
            }
        }
    }

    /**
     * 升级前校验：claimed/inferred → observed 需要**非空**的 verified_result。
     * 语义与原版 upgrade() 一致：observed 不需要升级、derived 不允许升级。
     */
    public static String validateUpgrade(String existingConfidence, String verifiedResult) {
        if ("observed".equals(existingConfidence)) {
            return null; // 已是目标档位，幂等成功
        }
        if (!REQUIRES_VERIFICATION.contains(existingConfidence)) {
            return "confidence '" + existingConfidence + "' does not require upgrade";
        }
        if (verifiedResult == null || verifiedResult.trim().isEmpty()
                || "{}".equals(verifiedResult.trim())) {
            return "non-empty verified_result required";
        }
        return null;
    }

    private EvidenceLedger() {}
}
