/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 计分规则引擎测试：对齐原版 25 项得分点 + 每条 G 规则至少一例（含 IPv6×3 与封顶去重）。
 */
final class ScoreRulesTest {

    private static ScoreRules.ScoreHit hit(long id, String code, Integer points,
            Long assetId, Integer port, String target, boolean selfCreated) {
        ScoreRules.ScoreHit h = new ScoreRules.ScoreHit();
        h.id = id;
        h.code = code;
        h.points = points;
        h.assetId = assetId;
        h.port = port;
        h.target = target;
        h.selfCreated = selfCreated;
        return h;
    }

    private static Map<String, ScoreRules.PointMeta> defaultMeta() {
        Map<String, ScoreRules.PointMeta> m = new HashMap<>();
        for (ScorePoints.Point p : ScorePoints.all()) {
            m.put(p.code, new ScoreRules.PointMeta(p.rule, p.cap, p.dedupScope, p.points, true));
        }
        return m;
    }

    /* ------------------------------------------------------------------ 得分点表完整性 */

    @Test
    void scorePointCountAndUniqueness() {
        // 25 条规则 = 25 个唯一 rule 号（合并行共用 src 但 rule 唯一）
        long distinctRules = ScorePoints.all().stream().mapToInt(p -> p.rule).distinct().count();
        assertEquals(ScorePoints.all().size(), distinctRules, "rule 必须唯一");
        assertEquals(25, ScorePoints.all().size());
        for (ScorePoints.Point p : ScorePoints.all()) {
            assertNotNull(p.code);
            assertFalse(p.name.isEmpty());
            assertTrue(p.cap >= 0);
            assertTrue(ScoreRules.DEDUP_SCOPES.contains(p.dedupScope), p.code);
        }
    }

    @Test
    void keyCodesPresent() {
        assertNotNull(ScorePoints.byCode("server-host"));
        assertEquals(3, ScorePoints.byCode("server-host").rule);
        assertEquals(600, ScorePoints.byCode("server-host").cap);
        assertEquals(50, ScorePoints.byCode("server-host").points);
        assertNotNull(ScorePoints.byCode("boundary-physical"));
        assertEquals(30000, ScorePoints.byCode("boundary-physical").points);
        assertEquals("target", ScorePoints.byCode("boundary-physical").dedupScope);
        assertNull(ScorePoints.byCode("no-such-code"));
    }

    @Test
    void eightGroupsAllUsed() {
        for (String group : ScorePoints.GROUPS) {
            assertTrue(ScorePoints.all().stream().anyMatch(p -> p.group.equals(group)),
                    "group unused: " + group);
        }
    }

    /* ------------------------------------------------------------------ G1：同口径取高只计一次 */

    @Test
    void dedupKeepsHighestPointsPerService() {
        // 同一（资产,端口）两条 server-host：50 分的计分、10 分的标 dedup
        ScoreRules.ScoreHit admin = hit(1, "server-host", 50, 10L, 8080, "10.0.0.5:8080", false);
        ScoreRules.ScoreHit normal = hit(2, "server-host", 10, 10L, 8080, "10.0.0.5:8080", false);
        ScoreRules.Evaluation e = ScoreRules.applyScoreCaps(java.util.List.of(admin, normal), defaultMeta());
        ScoreRules.ScoreHit[] items = e.items.toArray(new ScoreRules.ScoreHit[0]);
        // 分值高的（admin）计分
        ScoreRules.ScoreHit best = items[0].points >= items[1].points ? items[0] : items[1];
        ScoreRules.ScoreHit other = best == items[0] ? items[1] : items[0];
        assertFalse(best.capped);
        assertTrue(other.capped);
        assertEquals("dedup", other.cappedReasonKind);
        assertEquals(best.id, other.cappedById);
    }

    @Test
    void selfCreatedNeverCountsAndNeverCompetes() {
        // self_created 不计分也不占位：同服务的自建账号顶不掉真实成果
        ScoreRules.ScoreHit self = hit(1, "web-app", 100, 10L, 443, "https://oa.target.com/", true);
        ScoreRules.ScoreHit real = hit(2, "web-app", 50, 10L, 443, "https://oa.target.com/", false);
        ScoreRules.Evaluation e = ScoreRules.applyScoreCaps(java.util.List.of(self, real), defaultMeta());
        for (ScoreRules.ScoreHit r : e.items) {
            if (r.selfCreated) {
                // self_created 不参与去重竞争，但它本来就不该被采信——这里验证它不把 real 顶掉
                assertFalse(r.cappedById != null && r.cappedById == real.id);
            }
        }
        ScoreRules.ScoreHit realFlagged = e.items.get(1);
        assertFalse(realFlagged.capped, "真实成果不该被自建账号顶掉");
    }

    /* ------------------------------------------------------------------ G3：规则上限 */

    @Test
    void ruleCapAccumulatesAndCapsOverflow() {
        // server-host rule=3 cap=600：12 台 × 50 = 600 满；第 13 台 capped
        java.util.List<ScoreRules.ScoreHit> hits = new java.util.ArrayList<>();
        for (int i = 0; i < 13; i++) {
            hits.add(hit(i + 1, "server-host", 50, (long) (100 + i), 22,
                    "10.0.1." + i + ":22", false));
        }
        ScoreRules.Evaluation e = ScoreRules.applyScoreCaps(hits, defaultMeta());
        int counted = 0;
        int cappedByCap = 0;
        for (ScoreRules.ScoreHit r : e.items) {
            if (r.capped) {
                assertEquals("cap", r.cappedReasonKind);
                cappedByCap++;
            } else {
                counted++;
            }
        }
        assertEquals(12, counted);
        assertEquals(1, cappedByCap);
        ScoreRules.CapUsage usage = e.caps.get("rule:3");
        assertNotNull(usage);
        assertEquals(600, usage.used);
        assertEquals(1, usage.cappedCount);
    }

    @Test
    void capZeroMeansNoLimit() {
        // boundary-physical cap=0：多条都计分
        ScoreRules.ScoreHit h1 = hit(1, "boundary-physical", 30000, 1L, null, "core.target.com", false);
        ScoreRules.ScoreHit h2 = hit(2, "boundary-physical", 30000, 2L, null, "bank2.target.com", false);
        ScoreRules.Evaluation e = ScoreRules.applyScoreCaps(java.util.List.of(h1, h2), defaultMeta());
        // target 口径整个目标只算一次 → 两条里只有一条计分（dedup 而不是 cap）
        long cappedCount = e.items.stream().filter(r -> r.capped).count();
        assertEquals(1, cappedCount);
        assertEquals("dedup", e.items.stream().filter(r -> r.capped)
                .findFirst().get().cappedReasonKind);
    }

    /* ------------------------------------------------------------------ G5/G6：倍率 */

    @Test
    void ipv6MultiplierTimesThree() {
        ScoreRules.ScoreHit h = hit(1, "server-host", 50, 1L, 22, "http://[2001:db8::1]:8080/", false);
        ScoreRules.Multiplier m = ScoreRules.scoreMultiplierOf(h);
        assertEquals(3, m.multiplier);
        assertTrue(m.reasons.stream().anyMatch(r -> r.contains("G6")));

        ScoreRules.ScoreHit h2 = hit(2, "server-host", 50, 1L, 22, "2001:db8::1", false);
        assertEquals(3, ScoreRules.scoreMultiplierOf(h2).multiplier);
    }

    @Test
    void hostnameWithPortNotMistakenAsIpv6() {
        // dc01:389 只有一个冒号——不是 IPv6，不能 ×3（原版实测教训）
        assertEquals(1, ScoreRules.scoreMultiplierOf(
                hit(1, "server-host", 50, 1L, 389, "dc01:389", false)).multiplier);
        assertEquals(1, ScoreRules.scoreMultiplierOf(
                hit(2, "server-host", 50, 1L, 8080, "ad01:8080", false)).multiplier);
    }

    @Test
    void dataScaleDoublesAndStacks() {
        ScoreRules.ScoreHit kb = hit(1, "model-compute", 500, 1L, null, "kb.target.com", false);
        kb.dataScale = "knowledge-base";
        ScoreRules.Multiplier m = ScoreRules.scoreMultiplierOf(kb);
        assertEquals(2, m.multiplier);

        // IPv6 + 大数据 → ×6（原版：文档没写禁止叠加，取对演练方有利的解释并标注原因）
        ScoreRules.ScoreHit both = hit(2, "model-compute", 500, 1L, null,
                "http://[2001:db8::5]/", false);
        both.dataScale = "large";
        ScoreRules.Multiplier m2 = ScoreRules.scoreMultiplierOf(both);
        assertEquals(6, m2.multiplier);
        assertEquals(2, m2.reasons.size());
    }

    @Test
    void multiplierAppliesInHitPoints() {
        // hitPointsOf：500 × 3 = 1500，且随上限一起被 cap 约束
        Map<String, ScoreRules.PointMeta> meta = defaultMeta();
        ScoreRules.ScoreHit h = hit(1, "model-compute", null, 1L, null, "http://[2001:db8::9]/", false);
        ScoreRules.Evaluation e = ScoreRules.applyScoreCaps(java.util.List.of(h), meta);
        assertEquals(1500, e.items.get(0).points.intValue());
    }

    /* ------------------------------------------------------------------ 服务键 */

    @Test
    void serviceKeyNormalizesUrlForms() {
        // http://h/x 与 http://h:80/y 归到同一服务（默认端口补全）
        ScoreRules.ScoreHit a = hit(1, "web-app", 100, null, null, "http://oa.target.com/", false);
        ScoreRules.ScoreHit b = hit(2, "web-app", 100, null, null, "http://oa.target.com:80/x", false);
        assertEquals(ScoreRules.scoreServiceKey(a), ScoreRules.scoreServiceKey(b));
    }

    @Test
    void serviceKeyFallsBackToAssetPort() {
        // "不是URL" 的 head token 被当 host（原版行为：认不出的形态只取第一段），
        // 所以走 target 分支而不是资产回退；真正退到资产的是"无 target"的情况
        ScoreRules.ScoreHit h = hit(1, "web-app", 100, 42L, 8080, null, false);
        assertEquals("a42:8080", ScoreRules.scoreServiceKey(h));
        // 无资产无 target → null（不参与封顶）
        assertNull(ScoreRules.scoreServiceKey(hit(2, "web-app", 100, null, null, null, false)));
    }

    @Test
    void parseTargetPortNeverInventsDefaults() {
        assertEquals(8080, ScoreRules.parseTargetPort("http://h:8080/x"));
        assertEquals(6379, ScoreRules.parseTargetPort("10.0.0.5:6379"));
        assertNull(ScoreRules.parseTargetPort("http://h/x"), "不编造 80/443");
        assertNull(ScoreRules.parseTargetPort(null));
        assertNull(ScoreRules.parseTargetPort(""));
    }

    /* ------------------------------------------------------------------ 数据量解析（G5 量级自检） */

    @Test
    void parseRowCountReadsChineseUnits() {
        assertEquals(1200000L, ScoreRules.parseRowCount("导出 120 万条记录"));
        assertEquals(13000000L, ScoreRules.parseRowCount("1,300万行"));
        assertEquals(1200000L, ScoreRules.parseRowCount("1,200,000 条记录"));
        assertEquals(100000000L, ScoreRules.parseRowCount("共 1 亿条"));
        assertNull(ScoreRules.parseRowCount("密码是 123456"), "裸数字不能当数据量");
        assertNull(ScoreRules.parseRowCount(""));
    }

    /* ------------------------------------------------------------------ 隧道判定 */

    @Test
    void tunnelLegitRequiresCrossingBoundary() {
        assertEquals(Boolean.TRUE, ScoreRules.tunnelIsLegit("target-outbound"));
        assertEquals(Boolean.TRUE, ScoreRules.tunnelIsLegit("target-http"));
        assertEquals(Boolean.FALSE, ScoreRules.tunnelIsLegit("self-only"),
                "自建 VPS 上的代理不算突破");
        assertNull(ScoreRules.tunnelIsLegit(null), "未声明按待确认处理");
    }

    /* ------------------------------------------------------------------ 原因文案 */

    @Test
    void capReasonTextExplainsWhy() {
        ScoreRules.ScoreHit h = hit(1, "server-host", 50, 10L, 8080, "10.0.0.5:8080", false);
        h.cappedReasonKind = "cap";
        h.rule = 3;
        h.ruleCap = 600;
        String text = ScoreRules.scoreCapReasonText(h, null);
        assertTrue(text.contains("规则 3"));
        assertTrue(text.contains("600"));

        h.cappedReasonKind = "dedup";
        String text2 = ScoreRules.scoreCapReasonText(h, 50);
        assertTrue(text2.contains("+50"));
    }
}
