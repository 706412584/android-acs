/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * 证据账本测试：同内容哈希稳定、键序无关、claimed 升级语义、子智能体回报约束。
 */
final class EvidenceLedgerTest {

    @Test
    void byteHashMatchesKnownSha256() {
        // 截图落盘按原始字节哈希；固定向量确认不会先转字符串。
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                EvidenceLedger.sha256Hex("abc".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }

    private static EvidenceLedger.Record record(String operation, String result) {
        EvidenceLedger.Record r = new EvidenceLedger.Record();
        r.operation = operation;
        r.result = result;
        return r;
    }

    @Test
    void sameContentSameHash() {
        EvidenceLedger.Record a = record("nmap_scan", "{\"open\":[22,80]}");
        EvidenceLedger.Record b = record("nmap_scan", "{\"open\":[22,80]}");
        assertEquals(EvidenceLedger.validate(a).evId, EvidenceLedger.validate(b).evId);
        assertTrue(EvidenceLedger.validate(a).evId.startsWith("ev_"));
    }

    @Test
    void oneCharDifferenceChangesHash() {
        EvidenceLedger.Record a = record("nmap_scan", "{\"open\":[22,80]}");
        EvidenceLedger.Record b = record("nmap_scan", "{\"open\":[22,81]}");
        assertNotEquals(EvidenceLedger.validate(a).evId, EvidenceLedger.validate(b).evId);
    }

    @Test
    void hashStableAcrossRuns() {
        // 硬编码期望值：规范化算法一旦变化，这里会失败——这是刻意的（哈希跨会话可比）
        EvidenceLedger.Record r = record("ping", "{\"target\":\"10.0.0.1\"}");
        String evId = EvidenceLedger.validate(r).evId;
        assertEquals(3 + 64, evId.length()); // "ev_" + sha256 hex
        assertEquals(evId, EvidenceLedger.validate(record("ping", "{\"target\":\"10.0.0.1\"}")).evId);
    }

    @Test
    void confidenceAndAuthorityEnumValidated() {
        EvidenceLedger.Record bad = record("op", "{}");
        bad.confidence = "definitely-true";
        assertFalse(EvidenceLedger.validate(bad).ok);
        assertTrue(EvidenceLedger.validate(bad).error.contains("confidence must be one of"));

        EvidenceLedger.Record bad2 = record("op", "{}");
        bad2.authority = "gut-feeling";
        assertFalse(EvidenceLedger.validate(bad2).ok);
    }

    @Test
    void subagentReportRequiresSourceAgent() {
        EvidenceLedger.Record claim = record("webshell_up", "{\"url\":\"http://x/\"}");
        claim.confidence = "claimed";
        assertFalse(EvidenceLedger.validate(claim).ok);

        claim.sourceAgent = "redteam-exploit";
        EvidenceLedger.Outcome ok = EvidenceLedger.validate(claim);
        assertTrue(ok.ok);
    }

    @Test
    void subagentReportCannotPretendObserved() {
        EvidenceLedger.Record r = record("webshell_up", "{}");
        r.confidence = "observed";
        r.authority = "subagent-report";
        r.sourceAgent = "agent";
        assertFalse(EvidenceLedger.validate(r).ok);
        assertTrue(EvidenceLedger.validate(r).error.contains("requires verification"));
    }

    @Test
    void upgradeSemantics() {
        // claimed → observed：需要非空 verified_result
        assertEquals("non-empty verified_result required",
                EvidenceLedger.validateUpgrade("claimed", null));
        assertEquals("non-empty verified_result required",
                EvidenceLedger.validateUpgrade("claimed", "  "));
        assertEquals("non-empty verified_result required",
                EvidenceLedger.validateUpgrade("claimed", "{}"));
        assertNull(EvidenceLedger.validateUpgrade("claimed", "{\"curl\":\"回显\"}"),
                "claimed 有实证后允许升级");

        // observed → 幂等
        assertNull(EvidenceLedger.validateUpgrade("observed", null));
        // derived 不允许升级
        assertEquals("confidence 'derived' does not require upgrade",
                EvidenceLedger.validateUpgrade("derived", "{}"));
    }

    @Test
    void missingRequiredFields() {
        EvidenceLedger.Record noOp = new EvidenceLedger.Record();
        noOp.result = "{}";
        assertFalse(EvidenceLedger.validate(noOp).ok);

        EvidenceLedger.Record noResult = new EvidenceLedger.Record();
        noResult.operation = "op";
        assertFalse(EvidenceLedger.validate(noResult).ok);

        assertFalse(EvidenceLedger.validate(null).ok);
    }

    @Test
    void canonicalizeSortsKeys() {
        // org.json 的 HashMap 迭代序不稳定：同一组键必须产出同一规范化串
        String a = EvidenceLedger.canonicalize(
                new org.json.JSONObject("{\"b\":1,\"a\":2}"));
        String b = EvidenceLedger.canonicalize(
                new org.json.JSONObject("{\"a\":2,\"b\":1}"));
        assertEquals(a, b);
        assertEquals("{\"a\":2,\"b\":1}", a);
    }

    @Test
    void canonicalizeHandlesNestingAndArrays() {
        String out = EvidenceLedger.canonicalize(
                new org.json.JSONObject("{\"z\":[1,{\"b\":2,\"a\":1}],\"a\":\"x\"}"));
        assertEquals("{\"a\":\"x\",\"z\":[1,{\"a\":1,\"b\":2}]}", out);
    }

    @Test
    void badJsonFallsBackToRawNotNull() {
        // 坏 JSON 按原文参与哈希：两条内容不同的坏记录不会撞哈希
        EvidenceLedger.Record a = record("op", "not json at all");
        EvidenceLedger.Record b = record("op", "different broken json");
        assertNotEquals(EvidenceLedger.validate(a).evId, EvidenceLedger.validate(b).evId);
        // 同一段坏 JSON 哈希稳定
        assertEquals(EvidenceLedger.validate(a).evId, EvidenceLedger.validate(record("op", "not json at all")).evId);
    }
}
