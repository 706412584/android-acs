/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; scoring rules originally from
 * Jueze-2019/dsh-redteam-mode. Modifications for AndroidCodeStudio are
 * licensed under GPLv3 or later.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tom.rv2ide.ai.tool.redteam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 计分规则：判定口径 + 默认得分点（移植自 dsh-purge {@code lib/redteam/score-rules.js}）。
 *
 * <p>这是移植里<b>最该单独读的一份代码</b>：面板 / 报告 / 攻击链三处总分必须一致，
 * 靠的就是 {@link #applyScoreCaps} 是<b>唯一实现</b>——三处各写一遍必然漂移成不同口径。
 *
 * <p>分工：
 * <ul>
 *   <li>{@link #applyScoreCaps} —— 给定命中行，标出哪条计分、哪条被封顶/超上限</li>
 *   <li>{@link ScorePoints} —— 规则文档展开后的 25 项得分点定义（src/rule/cap/dedup_scope）</li>
 *   <li>{@link #scoreMultiplierOf} —— G5 数据规模翻倍 / G6 IPv6 ×3 的倍率计算</li>
 * </ul>
 *
 * <p>通用判定规则（横切全部条目，不单独计分，写进说明与提示词）：
 * <pre>
 * G1 权限取高只计一次      G2 数据成果另行计分      G3 上限针对单个防守单位
 * G4 设备按台（个）计分    G5 数据规模翻倍          G6 IPv6 ×3（不突破原上限）
 * G7 证明材料要求          G8 兜底：其他系统由专项组研判后给分
 * </pre>
 */
public final class ScoreRules {

    /* ------------------------------------------------------------------ 判定规则常量 */

    /**
     * 什么算"真隧道"（算边界突破/内网突破的凭证）：<b>必须跨越了靶标边界</b>。
     * {@code self-only} —— 只在自己 VPS/自建服务器上开的代理或服务端，没碰到目标，不算突破。
     */
    public static final Map<String, String> TUNNEL_ENTRY_KINDS;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("target-outbound", "目标主动连出（反弹 shell / 目标上跑 frp 客户端）");
        m.put("target-http", "经目标 WebShell/HTTP 通道（suo5 / Neo-ReGeorg）");
        m.put("target-agent", "经目标已控进程/会话转发（SSH -R 等）");
        m.put("self-only", "只在自己 VPS/自建服务器上（不算突破）");
        TUNNEL_ENTRY_KINDS = Collections.unmodifiableMap(m);
    }

    /** 这条隧道算不算"跨越了靶标边界"；未声明返回 null，界面按"待确认"显示。 */
    public static Boolean tunnelIsLegit(String entryKind) {
        String k = entryKind == null ? "" : entryKind.trim();
        if (k.isEmpty()) {
            return null;
        }
        return !"self-only".equals(k);
    }

    /**
     * 账号/权限类得分点：<b>自己注册、自己创建的账号不算拿到权限</b>（演练得分针对"拿到别人已有的"）。
     * 这些得分点命中时会要求声明 self_created，避免把自助注册当成战果。
     */
    public static final List<String> ACCOUNT_POINT_CODES = Collections.unmodifiableList(Arrays.asList(
            "web-account-user", "web-account-admin", "server-shell", "db-access",
            "internal-pivot", "core-system"));

    /** 计分口径枚举。 */
    public static final List<String> DEDUP_SCOPES =
            Collections.unmodifiableList(Arrays.asList("service", "system", "target", "none"));

    /** G5 数据规模翻倍的粗判门槛（100 万条/行；正式门槛是超 1 亿条或 10TB）。 */
    public static final long SENSITIVE_DATA_MIN_ROWS = 1000000L;

    /* ------------------------------------------------------------------ target 解析 */

    private static final Pattern URL_AUTHORITY =
            Pattern.compile("^([a-z][a-z0-9+.-]*)://([^/?#\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern BARE_AUTHORITY = Pattern.compile("^([^\\s/?#]+)");
    private static final Pattern TAIL_PORT = Pattern.compile(":(\\d{1,5})$");
    private static final Pattern BRACKET_HOST =
            Pattern.compile("^\\[([^\\]]+)\\](?::(\\d{1,5}))?$");

    /**
     * 从 target 里解析端口：{@code http://h:8080/x}、{@code 10.0.0.5:6379}。
     * 没有端口或解析不出返回 null（<b>不要编造 80/443</b>，否则会把不同服务并成一个）。
     */
    public static Integer parseTargetPort(String target) {
        String t = trim(target);
        if (t.isEmpty()) {
            return null;
        }
        String authority = authorityOf(t);
        if (authority == null) {
            return null;
        }
        Matcher m = TAIL_PORT.matcher(authority);
        if (!m.find()) {
            return null;
        }
        try {
            int n = Integer.parseInt(m.group(1));
            return (n > 0 && n <= 65535) ? n : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * target 的 authority 段：URL 形取 {@code scheme://} 后到第一个 {@code /?#} 的部分；
     * 裸 host[:port] 形取第一段。
     */
    static String authorityOf(String t) {
        Matcher url = URL_AUTHORITY.matcher(t);
        if (url.find()) {
            return url.group(2);
        }
        Matcher bare = BARE_AUTHORITY.matcher(t);
        if (bare.find()) {
            return bare.group(1);
        }
        return null;
    }

    static String schemeOf(String t) {
        Matcher url = URL_AUTHORITY.matcher(t);
        return url.find() ? url.group(1).toLowerCase(Locale.ROOT) : null;
    }

    /**
     * 从 target 里取「服务标识」host[:port]：端口取显式写的那个；没写按协议推默认端口
     * （http→80、https→443、其它不推断）；路径/参数一律丢掉。解析不出 host 返回 null。
     */
    static String targetAuthority(String target) {
        String t = trim(target);
        if (t.isEmpty()) {
            return null;
        }
        String authority = authorityOf(t);
        if (authority == null) {
            return null;
        }
        // 先剥 IPv6 方括号再剥端口（裸 IPv6 带端口必须加方括号）
        Matcher bracket = BRACKET_HOST.matcher(authority);
        String host;
        if (bracket.matches()) {
            host = "[" + bracket.group(1) + "]";
        } else {
            Matcher pm = TAIL_PORT.matcher(authority);
            host = pm.find() ? authority.substring(0, authority.length() - pm.group().length())
                    : authority;
        }
        host = host.toLowerCase(Locale.ROOT);
        if (host.replace("[", "").replace("]", "").isEmpty()) {
            return null;
        }
        Integer port = parseTargetPort(t);
        if (port == null) {
            String scheme = schemeOf(t);
            if ("http".equals(scheme)) {
                port = 80;
            } else if ("https".equals(scheme)) {
                port = 443;
            }
        }
        return port == null ? host : host + ":" + port;
    }

    /**
     * 「服务」键：得分封顶的粒度 = 同一个资产的同一个端口。
     * target 能解析出 host[:port] → {@code t<host:port>}；退到资产 → {@code a<id>:<port>}；
     * 两样都没有 → null（这条不参与封顶）。
     */
    public static String scoreServiceKey(ScoreHit hit) {
        String authority = targetAuthority(hit.target);
        if (authority != null) {
            return "t" + authority;
        }
        Long assetId = hit.assetId;
        if (assetId == null) {
            return null;
        }
        Integer port = normalizePort(hit.port);
        return "a" + assetId + ":" + (port == null ? 0 : port);
    }

    /** 库列的 port 值规范化（null/0/负数/超界 → null）。 */
    static Integer normalizePort(Number value) {
        if (value == null) {
            return null;
        }
        long n = value.longValue();
        return (n > 0 && n <= 65535) ? (int) n : null;
    }

    /** 「服务」的可读标签（{@code ip:port}），给告警/报告用。 */
    public static String serviceLabel(ScoreHit hit, String assetIp) {
        String ip = assetIp != null && !assetIp.isEmpty() ? assetIp
                : (hit.assetIp != null ? hit.assetIp : "");
        Integer port = normalizePort(hit.port);
        if (!ip.isEmpty()) {
            return port == null ? ip : ip + ":" + port;
        }
        String authority = targetAuthority(hit.target);
        if (authority == null) {
            return hit.target != null && !hit.target.isEmpty() ? hit.target : "(未标注服务)";
        }
        if (port != null && TAIL_PORT.matcher(authority).find()) {
            return authority;
        }
        if (port != null) {
            return authority + ":" + port;
        }
        return authority;
    }

    /* ------------------------------------------------------------------ 倍率（G5/G6） */

    private static final Pattern IPV6_LITERAL =
            Pattern.compile("(^|//)(?:\\[[0-9a-f:]+\\]|[0-9a-f]*(?::[0-9a-f]*){2,})",
                    Pattern.CASE_INSENSITIVE);

    /**
     * 这个 target 的主机部分是 IPv6 字面量吗（{@code http://[2001:db8::1]:8080/x}、
     * {@code 2001:db8::1}、{@code [::1]:22}）。
     *
     * <p>不能写"只看冒号和十六进制"的粗糙正则——{@code 2001:db8::1} 里的 db8 含字母，
     * 漏判会让 G6 的 ×3 完全不生效。兜底正则必须含 ≥2 个冒号：
     * {@code dc01:389} 这类"内网主机名:端口"只有一个冒号，不能误判成 IPv6。
     */
    public static boolean targetHasIpv6Host(String target) {
        String text = trim(target);
        if (text.isEmpty()) {
            return false;
        }
        Matcher url = URL_AUTHORITY.matcher(text);
        String authority;
        if (url.find()) {
            authority = url.group(1);
            Matcher bracket = BRACKET_HOST.matcher(authority);
            if (bracket.matches()) {
                return isIpv6(bracket.group(1));
            }
        } else {
            Matcher bare = BARE_AUTHORITY.matcher(text);
            authority = bare.find() ? bare.group(1) : null;
            if (authority == null) {
                return false;
            }
            Matcher bracket = BRACKET_HOST.matcher(authority);
            if (bracket.matches()) {
                return isIpv6(bracket.group(1));
            }
        }
        String host = authority.replaceFirst("^\\[", "").replaceFirst("\\]$", "")
                .replaceFirst(":\\d{1,5}$", "");
        return isIpv6(host);
    }

    /** IPv6 判定：含冒号且全是十六进制字符/冒号/方括号成分（与 cidr/scope 口径共用同一份实现）。 */
    public static boolean isIpv6(String host) {
        String h = trim(host);
        if (h.isEmpty() || !h.contains(":")) {
            return false;
        }
        return h.matches("[0-9a-fA-F:]+") && h.matches(".*::.*|.*(:[0-9a-fA-F]{1,4}){2,}.*");
    }

    /**
     * 把 G5/G6 的倍率规则算成倍率值（只对权限分生效，cap 兜住不突破原上限）。
     * 两者都命中 → 相乘（文档没写禁止叠加，取对演练方有利的解释并如实标注原因）。
     */
    public static Multiplier scoreMultiplierOf(ScoreHit hit) {
        List<String> reasons = new ArrayList<>();
        int multiplier = 1;
        String target = hit.target == null ? "" : hit.target;
        boolean ipv6 = (hit.ipVersion != null && hit.ipVersion == 6)
                || targetHasIpv6Host(target)
                || IPV6_LITERAL.matcher(target).find();
        if (ipv6) {
            multiplier *= 3;
            reasons.add("G6 IPv6 成果 ×3");
        }
        String scale = trim(hit.dataScale).toLowerCase(Locale.ROOT);
        if ("large".equals(scale)) {
            multiplier *= 2;
            reasons.add("G5 数据规模超 1 亿条 / 10TB ×2");
        } else if ("knowledge-base".equals(scale) || "kb".equals(scale)) {
            multiplier *= 2;
            reasons.add("G5 控制知识库相关系统 ×2");
        }
        return new Multiplier(multiplier, reasons);
    }

    /** 倍率计算结果。 */
    public static final class Multiplier {
        public final int multiplier;
        public final List<String> reasons;

        Multiplier(int multiplier, List<String> reasons) {
            this.multiplier = multiplier;
            this.reasons = Collections.unmodifiableList(reasons);
        }
    }

    /* ------------------------------------------------------------------ 数据量解析 */

    private static final Pattern CN_UNIT =
            Pattern.compile("(\\d[\\d,]*(?:\\.\\d+)?)\\s*(亿|千万|百万|十万|万|千)?\\s*(条|行|记录|数据|records?|rows?|entries)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern CN_LEVEL =
            Pattern.compile("(\\d[\\d,]*(?:\\.\\d+)?)\\s*(亿|千万|百万|十万|万|千)");

    /**
     * 从证据文本里解析数据量（行/条/记录数）。
     * <b>只认带量词（条/行/记录/records/rows）或中文量级（亿/万…）的写法</b>——
     * 裸数字不认，否则会把口令里的 {@code 123456}、端口号当成数据量。
     * 解析不出来返回 null（由调用方提示补齐量级，不猜、不编数）。
     */
    public static Long parseRowCount(String evidence) {
        String text = evidence == null ? "" : evidence;
        if (text.trim().isEmpty()) {
            return null;
        }
        Map<String, Long> units = new LinkedHashMap<>();
        units.put("亿", 100000000L);
        units.put("千万", 10000000L);
        units.put("百万", 1000000L);
        units.put("十万", 100000L);
        units.put("万", 10000L);
        units.put("千", 1000L);
        List<Long> nums = new ArrayList<>();
        Matcher cn = CN_UNIT.matcher(text);
        while (cn.find()) {
            Double base = parseNum(cn.group(1));
            if (base == null) {
                continue;
            }
            long mult = cn.group(2) == null ? 1L : units.get(cn.group(2));
            nums.add(Math.round(base * mult));
        }
        if (nums.isEmpty()) {
            Matcher lv = CN_LEVEL.matcher(text);
            while (lv.find()) {
                Double base = parseNum(lv.group(1));
                if (base != null) {
                    nums.add(Math.round(base * units.get(lv.group(2))));
                }
            }
        }
        if (nums.isEmpty()) {
            return null;
        }
        return Collections.max(nums);
    }

    private static Double parseNum(String s) {
        try {
            return Double.parseDouble(s.replace(",", ""));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /* ------------------------------------------------------------------ 计分评估 */

    /** 一条命中行（计分评估的输入）。字段语义与原版 score_hit 行一致。 */
    public static final class ScoreHit {
        public long id;
        public String code;
        /** 本条命中的<b>实际分值</b>（不要传得分点默认值——合并版同一条含多档，传默认值会把哪条计分判反）。 */
        public Integer points;
        public Long assetId;
        public Integer port;
        public String target;
        public boolean selfCreated;
        public String evidence;
        public Integer ipVersion;    // G6：显式声明 IPv6
        public String dataScale;     // G5：large / knowledge-base / kb
        public String systemKey;     // system 口径：调用方显式指定的系统键
        public String assetIp;       // 报告展示用

        /** 计分标记（applyScoreCaps 回填）。 */
        public boolean capped;
        public Long cappedById;
        public Integer cappedByPoints;
        public String cappedReasonKind; // dedup | cap
        public String serviceKey;
        public String capGroup;
        public String dedupScope;
        public Integer rule;
        public int ruleCap;
    }

    /** 得分点元数据（code → 规则号/上限/口径），实现方从 score_point 表读出。 */
    public static final class PointMeta {
        public Integer rule;
        public int cap;
        public String dedupScope;
        public int points;
        public boolean enabled;

        public PointMeta(Integer rule, int cap, String dedupScope, int points, boolean enabled) {
            this.rule = rule;
            this.cap = cap;
            this.dedupScope = dedupScope == null ? "service" : dedupScope;
            this.points = points;
            this.enabled = enabled;
        }
    }

    /** 评估结果：打过标记的行 + 各规则上限用量。 */
    public static final class Evaluation {
        public final List<ScoreHit> items;
        public final Map<String, CapUsage> caps;

        Evaluation(List<ScoreHit> items, Map<String, CapUsage> caps) {
            this.items = items;
            this.caps = caps;
        }
    }

    /** 一条规则的上限用量。 */
    public static final class CapUsage {
        public final Integer rule;
        public final int cap;
        public int used;
        public int cappedCount;

        CapUsage(Integer rule, int cap) {
            this.rule = rule;
            this.cap = cap;
        }
    }

    /**
     * 得分封顶与去重的<b>唯一实现</b>（数据驱动）。
     *
     * <p>判定字段来自得分点本身（rule/cap/dedup_scope），不靠硬编码名单：
     * <ul>
     *   <li>{@code service} —— 同一（资产, 端口）只算分值最高的一条</li>
     *   <li>{@code system}  —— 同一（资产, 端口, 系统名）只算最高权限一条</li>
     *   <li>{@code target}  —— 整个目标只算一次（突破网络边界、IPv6 加成）</li>
     *   <li>{@code none}    —— 不去重，按台/卡/节点数累加</li>
     * </ul>
     * 之后按 rule 分组累计，超过该规则 cap 的部分标 capped（cap = 0 不设上限）。
     * {@code self_created} 的命中本来就不计分，既不参与竞争也不占位。
     *
     * @param rows         命中行（需带 code/points/assetId/port/target/selfCreated）
     * @param pointsByCode code → 元数据；null 时退化为"每个 code 自成一组、只去重不封顶"
     */
    public static Evaluation applyScoreCaps(List<ScoreHit> rows, Map<String, PointMeta> pointsByCode) {
        List<ScoreHit> flagged = new ArrayList<>();
        for (ScoreHit r : rows) {
            ScoreHit copy = copyOf(r);
            PointMeta m = pointsByCode == null || copy.code == null
                    ? null : pointsByCode.get(copy.code);
            Integer rule = m == null ? null : m.rule;
            String legacyScope = legacyCapGroup(copy.code);
            copy.capGroup = rule == null ? "code:" + nullSafe(copy.code) : "rule:" + rule;
            copy.ruleCap = m != null && m.cap > 0 ? m.cap : 0;
            copy.dedupScope = m != null ? m.dedupScope : (legacyScope != null ? legacyScope : "none");
            copy.rule = rule;
            // 实际分值 = 命中自带分值（缺省回落得分点默认）× 倍率
            copy.points = hitPointsOf(copy, m);
            flagged.add(copy);
        }

        // ① 计分口径去重：同一口径键内只保留分值最高的一条（同分取更早记的）
        Map<String, List<ScoreHit>> buckets = new LinkedHashMap<>();
        for (ScoreHit r : flagged) {
            if (r.selfCreated) {
                continue;
            }
            String scope = r.dedupScope;
            if ("none".equals(scope) || scope == null) {
                continue;
            }
            String key;
            if ("target".equals(scope)) {
                key = "target";
            } else if ("system".equals(scope)) {
                key = "sys:" + nullSafe(systemKeyOf(r, pointsByCode));
            } else {
                // service 口径必须有真正的服务键。拿不到服务信息时不参与去重——
                // 宁可少封顶也不能错封（原版实测教训：62 条无 target 的命中被错封到只剩 1 条）。
                String svc = scoreServiceKey(r);
                if (svc == null || svc.isEmpty()) {
                    continue;
                }
                key = "svc:" + svc;
            }
            if (key.isEmpty() || "svc:null".equals(key) || "sys:null".equals(key)) {
                continue;
            }
            String bucketKey = r.capGroup + "|" + key;
            List<ScoreHit> bucket = buckets.get(bucketKey);
            if (bucket == null) {
                bucket = new ArrayList<>();
                buckets.put(bucketKey, bucket);
            }
            bucket.add(r);
        }
        int capped = 0;
        for (List<ScoreHit> list : buckets.values()) {
            if (list.size() < 2) {
                continue;
            }
            ScoreHit best = pickBestHit(list);
            for (ScoreHit r : list) {
                if (r == best) {
                    continue;
                }
                r.capped = true;
                r.cappedById = best.id;
                r.cappedByPoints = best.points;
                r.cappedReasonKind = "dedup";
                capped++;
            }
        }

        // ② 规则上限：同一 rule 的计分命中累计不得超过 cap（按分值从高到低累计）
        Map<String, CapUsage> caps = new LinkedHashMap<>();
        Map<String, List<ScoreHit>> byRule = new LinkedHashMap<>();
        for (ScoreHit r : flagged) {
            if (r.capped || r.selfCreated) {
                continue;
            }
            if (r.ruleCap <= 0) {
                continue;
            }
            List<ScoreHit> list = byRule.get(r.capGroup);
            if (list == null) {
                list = new ArrayList<>();
                byRule.put(r.capGroup, list);
            }
            list.add(r);
        }
        for (Map.Entry<String, List<ScoreHit>> entry : byRule.entrySet()) {
            List<ScoreHit> list = entry.getValue();
            int cap = list.get(0).ruleCap;
            List<ScoreHit> ordered = new ArrayList<>(list);
            ordered.sort((a, b) -> {
                int pa = pointsOf(a);
                int pb = pointsOf(b);
                if (pb != pa) {
                    return pb - pa;
                }
                return Long.compare(a.id, b.id);
            });
            CapUsage usage = new CapUsage(list.get(0).rule, cap);
            int used = 0;
            int nCapped = 0;
            for (ScoreHit r : ordered) {
                int pts = pointsOf(r);
                if (used + pts > cap) {
                    r.capped = true;
                    r.cappedReasonKind = "cap";
                    r.cappedByPoints = null;
                    nCapped++;
                    capped++;
                } else {
                    used += pts;
                }
            }
            usage.used = used;
            usage.cappedCount = nCapped;
            caps.put(entry.getKey(), usage);
        }
        return new Evaluation(flagged, caps);
    }

    private static int pointsOf(ScoreHit r) {
        return r.points == null ? 0 : r.points;
    }

    private static ScoreHit copyOf(ScoreHit r) {
        ScoreHit c = new ScoreHit();
        c.id = r.id;
        c.code = r.code;
        c.points = r.points;
        c.assetId = r.assetId;
        c.port = r.port;
        c.target = r.target;
        c.selfCreated = r.selfCreated;
        c.evidence = r.evidence;
        c.ipVersion = r.ipVersion;
        c.dataScale = r.dataScale;
        c.systemKey = r.systemKey;
        c.assetIp = r.assetIp;
        return c;
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    /**
     * 本条命中的实际分值 = 档位分值 × 倍率。
     * 档位分值：命中自带优先（合并版同一条含多档），缺省回落到得分点默认分值。
     */
    static Integer hitPointsOf(ScoreHit hit, PointMeta meta) {
        int base = 0;
        if (hit.points != null) {
            base = hit.points;
        } else if (meta != null) {
            base = meta.points;
        }
        Multiplier mult = scoreMultiplierOf(hit);
        return (int) Math.round(base * (mult.multiplier > 0 ? mult.multiplier : 1));
    }

    /**
     * 参与 system 口径去重的"系统键"（判定顺序见原版 systemKeyOf）：
     * ① 调用方显式指定且带服务键校验 → ② 资产名 + 服务键 → ③ 服务键 → ④ 本条命中自己的 id。
     * 三/四条兜底的原则：<b>宁可少封顶也不能错封</b>。
     */
    static String systemKeyOf(ScoreHit hit, Map<String, PointMeta> pointsByCode) {
        // pointsByCode 这里只用于类型签名对齐；资产名映射由调用方合入 hit.systemKey。
        // （原版把 nameByAsset 作为独立参数传进来；Java 版调用方（store）在预造命中行时
        //   已把资产名并进 system_key 的候选值，见 evaluateScoreBoard 的等价逻辑。）
        String svc = scoreServiceKey(hit);
        String svcText = svc == null ? "" : svc;

        String explicit = trim(hit.systemKey);
        if (!explicit.isEmpty() && (svcText.isEmpty() || explicit.contains(svcText))) {
            String head = explicit.split("\\|")[0].trim();
            if (!svcText.isEmpty() || !head.isEmpty()) {
                return explicit;
            }
        }
        if (!svcText.isEmpty()) {
            return svcText;
        }
        // 没有任何可判别信息：退回本条命中的 id（互不相同，各算各的）。
        // 不能用随机数：同一命中在两次调用里必须拿到相同的键，口径才稳定。
        return "#hit" + hit.id;
    }

    /** 从一组同口径命中里挑"计分的那一条"：分值最高，同分取更早记的（id 小的）。 */
    static ScoreHit pickBestHit(List<ScoreHit> list) {
        ScoreHit best = list.get(0);
        for (ScoreHit r : list) {
            int pa = pointsOf(best);
            int pb = pointsOf(r);
            if (pb > pa || (pb == pa && r.id < best.id)) {
                best = r;
            }
        }
        return best;
    }

    /** 旧口径分组（兼容：账号类与数据库类按"同资产同端口"封顶）。 */
    static String legacyCapGroup(String code) {
        String c = trim(code);
        if (c.isEmpty()) {
            return null;
        }
        return ACCOUNT_POINT_CODES.contains(c) ? "service" : null;
    }

    /**
     * 这条命中为什么不计分（告警/界面/报告共用一句话，避免多处口径写歪）。
     */
    public static String scoreCapReasonText(ScoreHit hit, Integer bestPoints) {
        String label = serviceLabel(hit, null);
        if ("cap".equals(hit.cappedReasonKind)) {
            return "「" + label + "」这条不计分："
                    + (hit.rule == null ? "" : "规则 " + hit.rule + " ")
                    + "的累计得分已达该规则上限（" + hit.ruleCap + " 分）——同一规则超出上限的部分不再累加。"
                    + "把精力换到别的规则或别的资产上，不要在已达上限的规则里继续刷。";
        }
        return "「" + label + "」这个目标上的权限已经拿满（计分口径：同一目标只算分值最高的那条"
                + (bestPoints == null ? "" : "，+" + bestPoints + " 分")
                + "）——这条按规则不再计分，只作过程留痕；换目标或换规则推进，不要在同一个目标上刷同类成果。";
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private ScoreRules() {}
}
