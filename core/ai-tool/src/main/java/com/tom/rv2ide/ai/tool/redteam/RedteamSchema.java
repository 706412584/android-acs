/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; redteam store schema originally from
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
import java.util.Collections;
import java.util.List;

/**
 * 红队靶标事实库的 DDL 与迁移（移植自 dsh-purge {@code lib/redteam/schema.js}）。
 *
 * <p><b>为什么单独一个类</b>：DDL 与迁移是"数据形状"的唯一定义处，与"怎么用这些数据"
 * （{@link RedteamStore} 接口）分开，看 schema 不用翻计分逻辑，改表结构也不会误碰业务代码。
 *
 * <p><b>与原版的差异</b>：
 * <ul>
 *   <li>FTS5 → FTS4：Android 平台 SQLite 自带 FTS4（API 16+），FTS5 要 API 30+ 且部分
 *       ROM 裁剪。运行时探测（{@link #ftsSupported(java.sql.Connection)}），缺席时降级
 *       LIKE 检索——与原版 {@code HAS_FTS5} 探测纪律一致：只有 FTS 缺席时才降级，
 *       装了 FTS 的机器行为完全不变。</li>
 *   <li>node:sqlite 的 DDL 文本逐条照搬（含 44 个索引与两个视图），表/列名不变——
 *       报告、计分、工具契约全部按这套形状写，名字漂移会让移植的语义跟着漂。</li>
 *   <li>{@code PRAGMA journal_mode/busy_timeout} 不进 DDL 常量：Android SQLiteOpenHelper
 *       由实现方（app 层 {@code RedteamStoreImpl}）在 {@code onConfigure} 里设置。</li>
 * </ul>
 */
public final class RedteamSchema {

    /* ------------------------------------------------------------------ FTS 虚拟表 DDL */

    /**
     * 资产全文检索虚拟表（FTS4 版，content 表无 UNINDEXED 概念，用 docid 关联）。
     * 与 FTS5 版语义一致：列不做分词、按 docid 与 asset 表关联。
     */
    public static final String ASSET_FTS_DDL = "\n"
            + "CREATE VIRTUAL TABLE IF NOT EXISTS asset_fts USING fts4(\n"
            + "  asset_id, ip, names, banners, titles, fingerprints\n"
            + ");\n";

    public static final String POC_FTS_DDL = "\n"
            + "CREATE VIRTUAL TABLE IF NOT EXISTS poc_fts USING fts4(\n"
            + "  poc_id, title, cve, component, versions, tags, description, content\n"
            + ");\n";

    /* ------------------------------------------------------------------ 靶标库 schema */

    /**
     * 靶标库主 DDL：23 张业务表（不含 FTS 虚拟表与 evidence 账本）+ 44 索引 + 2 视图。
     * 逐条移植自 dsh-purge {@code schema.js} 的 {@code DDL} 常量。
     */
    public static final String DDL = "\n"
            + "CREATE TABLE IF NOT EXISTS scan_run (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  agent_session_id TEXT, tool TEXT, argv TEXT,\n"
            + "  started_at TEXT, finished_at TEXT, status TEXT DEFAULT 'running'\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS segment (\n"
            + "  cidr TEXT PRIMARY KEY, ip_start TEXT, ip_end TEXT,\n"
            + "  org TEXT, asn TEXT, country TEXT, city TEXT,\n"
            + "  source TEXT, first_seen TEXT, last_seen TEXT\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS asset (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  segment_cidr TEXT NOT NULL, ip TEXT NOT NULL, ip_int INTEGER,\n"
            + "  state TEXT DEFAULT 'unknown', primary_name TEXT, confidence REAL,\n"
            + "  first_seen TEXT, last_seen TEXT, discovered_at TEXT,\n"
            + "  test_status TEXT DEFAULT 'untested', test_notes TEXT, test_surface TEXT,\n"
            + "  test_updated_at TEXT, test_updated_by TEXT, blocked_count INTEGER DEFAULT 0,\n"
            + "  priority TEXT, potential TEXT, assess_reason TEXT, assessed_at TEXT, assessed_by TEXT,\n"
            + "  scope TEXT,\n"
            + "  UNIQUE(segment_cidr, ip)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS asset_name (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER NOT NULL, name TEXT NOT NULL, kind TEXT,\n"
            + "  provenance TEXT, tool TEXT, first_seen TEXT, last_seen TEXT,\n"
            + "  UNIQUE(asset_id, name, kind)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS port (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER NOT NULL, proto TEXT DEFAULT 'tcp', port INTEGER NOT NULL,\n"
            + "  state TEXT DEFAULT 'open', provenance TEXT, tool TEXT, banner TEXT,\n"
            + "  url TEXT, title TEXT,\n"
            + "  first_seen TEXT, last_seen TEXT,\n"
            + "  UNIQUE(asset_id, proto, port)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS service (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  port_id INTEGER NOT NULL, name TEXT, product TEXT, version TEXT, cpe TEXT,\n"
            + "  provenance TEXT, tool TEXT, first_seen TEXT, last_seen TEXT\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS fingerprint (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER NOT NULL, port_id INTEGER,\n"
            + "  category TEXT, vendor TEXT, product TEXT, version TEXT,\n"
            + "  evidence TEXT, confidence REAL, provenance TEXT, tool TEXT,\n"
            + "  first_seen TEXT, last_seen TEXT\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS observation (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  entity_kind TEXT NOT NULL, entity_id INTEGER NOT NULL,\n"
            + "  attr TEXT, value TEXT, provenance TEXT, tool TEXT,\n"
            + "  scan_run_id INTEGER, collected_at TEXT, raw_ref TEXT\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS edge (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  src_kind TEXT NOT NULL, src_id TEXT NOT NULL,\n"
            + "  dst_kind TEXT NOT NULL, dst_id TEXT NOT NULL,\n"
            + "  relation TEXT NOT NULL, confidence REAL, scan_run_id INTEGER,\n"
            + "  first_seen TEXT, last_seen TEXT,\n"
            + "  UNIQUE(src_kind, src_id, dst_kind, dst_id, relation)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS tag (\n"
            + "  entity_kind TEXT NOT NULL, entity_id INTEGER NOT NULL, tag TEXT NOT NULL,\n"
            + "  note TEXT, created_by TEXT, created_at TEXT,\n"
            + "  PRIMARY KEY (entity_kind, entity_id, tag)\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS vuln (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER, port_id INTEGER, cve TEXT, title TEXT, severity TEXT,\n"
            + "  source TEXT, confidence REAL, status TEXT, evidence TEXT, target TEXT,\n"
            + "  found_by_agent TEXT, found_at TEXT, gained TEXT, agent TEXT\n"
            + ");\n"
            + "\n"
            + "/* 得分点：来自攻防演练得分规则，用户可编辑（分值、启用、分类） */\n"
            + "CREATE TABLE IF NOT EXISTS score_point (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  code TEXT UNIQUE,\n"
            + "  name TEXT NOT NULL,\n"
            + "  category TEXT,\n"
            + "  points INTEGER DEFAULT 0,\n"
            + "  max_hits INTEGER DEFAULT 1,\n"
            + "  description TEXT,\n"
            + "  enabled INTEGER DEFAULT 1,\n"
            + "  sort_order INTEGER DEFAULT 0,\n"
            + "  created_at TEXT, updated_at TEXT,\n"
            + "  /* rule：规则号（同一 rule 的得分点共用该规则的得分上限）；\n"
            + "     tier：同规则内的档位；cap：该 rule 的累计得分上限（0 = 不设上限）；\n"
            + "     dedup_scope：计分口径；legacy：旧版点保留但停用；\n"
            + "     builtin：1 = 内置点（分值锁定，只能启停）；0 = 用户自建点。 */\n"
            + "  src INTEGER,\n"
            + "  rule INTEGER,\n"
            + "  tier TEXT,\n"
            + "  cap INTEGER DEFAULT 0,\n"
            + "  dedup_scope TEXT DEFAULT 'service',\n"
            + "  legacy INTEGER DEFAULT 0,\n"
            + "  builtin INTEGER DEFAULT 0\n"
            + ");\n"
            + "\n"
            + "/* 作战阶段：全链路攻击路径图的五个阶段（内容可编辑） */\n"
            + "CREATE TABLE IF NOT EXISTS stage (\n"
            + "  code TEXT PRIMARY KEY,\n"
            + "  name TEXT NOT NULL,\n"
            + "  subtitle TEXT,\n"
            + "  color TEXT,\n"
            + "  goal TEXT,\n"
            + "  sections TEXT,\n"
            + "  tools TEXT,\n"
            + "  transition TEXT,\n"
            + "  sort_order INTEGER DEFAULT 0,\n"
            + "  updated_at TEXT\n"
            + ");\n"
            + "\n"
            + "CREATE TABLE IF NOT EXISTS score_hit (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  point_id INTEGER NOT NULL,\n"
            + "  asset_id INTEGER, vuln_id INTEGER, step_id INTEGER, target TEXT,\n"
            + "  evidence TEXT, note TEXT,\n"
            + "  self_created INTEGER DEFAULT 0,\n"
            + "  port INTEGER,\n"
            + "  recorded_by TEXT, recorded_at TEXT,\n"
            + "  /* 本次命中的实际分值（NULL = 用得分点的默认 points）。\n"
            + "     合并版把同一项的多个档位并成一条，档位差异只能落在每一条命中上。 */\n"
            + "  points INTEGER,\n"
            + "  /* 倍率：G5 数据规模翻倍（×2）/ G6 IPv6 成果 ×3，作用在权限分上。 */\n"
            + "  multiplier REAL DEFAULT 1,\n"
            + "  /* 倍率来源：G5 数据规模声明 / G6 IPv6 声明。旧库由 RedteamStoreImpl 补列。 */\n"
            + "  data_scale TEXT, ip_version INTEGER,\n"
            + "  stage_code TEXT\n"
            + ");\n"
            + "\n"
            + "/* 凭据：secret_value 存明文（仅本机，禁止导出/提交），secret_ref 指向证据文件。 */\n"
            + "CREATE TABLE IF NOT EXISTS credential (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER, host TEXT, username TEXT, secret_type TEXT,\n"
            + "  secret_value TEXT, secret_ref TEXT,\n"
            + "  privilege TEXT, source TEXT, tool TEXT, note TEXT,\n"
            + "  found_by_agent TEXT, found_at TEXT, agent TEXT,\n"
            + "  UNIQUE(host, username, secret_type)\n"
            + ");\n"
            + "\n"
            + "/* 访问会话：拿到入口后的一次可控访问记录（横向移动的起点） */\n"
            + "CREATE TABLE IF NOT EXISTS access_session (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER, host TEXT, username TEXT, method TEXT, privilege TEXT,\n"
            + "  session_ref TEXT, note TEXT, found_by_agent TEXT, obtained_at TEXT\n"
            + ");\n"
            + "\n"
            + "/* WebShell：已经上线的可控入口。智能体随时可以复用 */\n"
            + "CREATE TABLE IF NOT EXISTS webshell (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER, url TEXT NOT NULL, shell_type TEXT, pass_key TEXT,\n"
            + "  secret_ref TEXT, privilege TEXT,\n"
            + "  status TEXT DEFAULT 'unknown', last_check TEXT, check_note TEXT, latency_ms INTEGER,\n"
            + "  note TEXT, found_by_agent TEXT, created_at TEXT, updated_at TEXT, agent TEXT,\n"
            + "  UNIQUE(url, pass_key)\n"
            + ");\n"
            + "\n"
            + "/* 内网隧道：记录入口、监听地址与可达网段；entry_kind 判断是否真的跨越靶标边界 */\n"
            + "CREATE TABLE IF NOT EXISTS tunnel (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  asset_id INTEGER, webshell_id INTEGER, kind TEXT, listen TEXT,\n"
            + "  entry TEXT, reach TEXT,\n"
            + "  entry_kind TEXT,\n"
            + "  status TEXT DEFAULT 'unknown', last_check TEXT, check_note TEXT, latency_ms INTEGER,\n"
            + "  pid TEXT, command TEXT, note TEXT, found_by_agent TEXT, created_at TEXT, updated_at TEXT, agent TEXT\n"
            + ");\n"
            + "\n"
            + "/* HTTP 证据：原始请求/响应，可直接粘贴进 Burp Suite / Yakit 复现 */\n"
            + "CREATE TABLE IF NOT EXISTS http_evidence (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  vuln_id INTEGER, asset_id INTEGER, label TEXT,\n"
            + "  method TEXT, url TEXT, status INTEGER,\n"
            + "  request TEXT, response TEXT, note TEXT,\n"
            + "  captured_by TEXT, captured_at TEXT\n"
            + ");\n"
            + "\n"
            + "/* 攻击文件：针对某个目标实际生效的脚本/POC/EXP（只收录验证有效的） */\n"
            + "CREATE TABLE IF NOT EXISTS attack_file (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  target TEXT NOT NULL, target_kind TEXT, name TEXT NOT NULL, kind TEXT,\n"
            + "  path TEXT NOT NULL, description TEXT, evidence TEXT,\n"
            + "  asset_id INTEGER, vuln_id INTEGER, created_by TEXT, created_at TEXT,\n"
            + "  UNIQUE(target, name)\n"
            + ");\n"
            + "\n"
            + "/* 攻击链步骤：报告要写清账号密码怎么来的、隧道怎么搭的，\n"
            + "   靠的就是步骤上的 tool/agent/result 三列。 */\n"
            + "CREATE TABLE IF NOT EXISTS attack_step (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  seq INTEGER, stage TEXT, title TEXT, detail TEXT,\n"
            + "  asset_id INTEGER, vuln_id INTEGER, access_id INTEGER, point_id INTEGER,\n"
            + "  evidence_ref TEXT, tool TEXT, agent TEXT, result TEXT,\n"
            + "  recorded_by TEXT, recorded_at TEXT,\n"
            + "  stage_code TEXT\n"
            + ");\n"
            + "\n"
            + "/* 证据截图：库里只存文件名与元数据，图片不进 SQLite。\n"
            + "   kind：screenshot 现场截图；card 由记录生成的证据摘录卡。 */\n"
            + "CREATE TABLE IF NOT EXISTS shot (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  point_id INTEGER, hit_id INTEGER, asset_id INTEGER, vuln_id INTEGER,\n"
            + "  target TEXT, label TEXT, note TEXT,\n"
            + "  file TEXT NOT NULL,\n"
            + "  kind TEXT DEFAULT 'screenshot',\n"
            + "  mime TEXT, bytes INTEGER, width INTEGER, height INTEGER, sha256 TEXT,\n"
            + "  source_ref TEXT, captured_at TEXT, found_by_agent TEXT, agent TEXT, created_at TEXT,\n"
            + "  UNIQUE(file)\n"
            + ");\n"
            + "\n";

    /** 靶标库索引（44 个，照搬原版）+ 两个汇总视图。 */
    public static final String DDL_INDEXES = "\n"
            + "CREATE INDEX IF NOT EXISTS ix_asset_segment ON asset(segment_cidr);\n"
            + "CREATE INDEX IF NOT EXISTS ix_asset_ip_int ON asset(ip_int);\n"
            + "CREATE INDEX IF NOT EXISTS ix_port_asset ON port(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_port_port ON port(port);\n"
            + "CREATE INDEX IF NOT EXISTS ix_service_port ON service(port_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_service_name ON service(name, product, version);\n"
            + "CREATE INDEX IF NOT EXISTS ix_fp_asset ON fingerprint(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_fp_product ON fingerprint(product, version);\n"
            + "CREATE INDEX IF NOT EXISTS ix_edge_src ON edge(src_kind, src_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_edge_dst ON edge(dst_kind, dst_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_obs_entity ON observation(entity_kind, entity_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_vuln_asset ON vuln(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_vuln_sev ON vuln(severity, status);\n"
            + "CREATE INDEX IF NOT EXISTS ix_vuln_cve ON vuln(cve);\n"
            + "CREATE INDEX IF NOT EXISTS ix_cred_host ON credential(host);\n"
            + "CREATE INDEX IF NOT EXISTS ix_access_host ON access_session(host);\n"
            + "CREATE INDEX IF NOT EXISTS ix_webshell_status ON webshell(status);\n"
            + "CREATE INDEX IF NOT EXISTS ix_tunnel_status ON tunnel(status);\n"
            + "CREATE INDEX IF NOT EXISTS ix_shot_point ON shot(point_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_shot_hit ON shot(hit_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_shot_asset ON shot(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_http_vuln ON http_evidence(vuln_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_http_asset ON http_evidence(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_step_seq ON attack_step(seq, id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_attack_target ON attack_file(target);\n"
            + "CREATE INDEX IF NOT EXISTS ix_score_hit_point ON score_hit(point_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_score_hit_time ON score_hit(recorded_at, id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_score_hit_vuln ON score_hit(vuln_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_score_hit_step ON score_hit(step_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_step_asset ON attack_step(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_step_vuln ON attack_step(vuln_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_step_recorded ON attack_step(recorded_at);\n"
            + "CREATE INDEX IF NOT EXISTS ix_asset_segment_state ON asset(segment_cidr, state);\n"
            + "CREATE INDEX IF NOT EXISTS ix_http_url ON http_evidence(url);\n"
            + "CREATE INDEX IF NOT EXISTS ix_tunnel_asset ON tunnel(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_webshell_asset ON webshell(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_credential_asset ON credential(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_access_asset ON access_session(asset_id);\n"
            + "CREATE INDEX IF NOT EXISTS ix_score_hit_asset ON score_hit(asset_id);\n"
            + "\n"
            + "CREATE VIEW IF NOT EXISTS v_asset_summary AS\n"
            + "SELECT a.id, a.ip, a.segment_cidr, a.state, a.primary_name, a.first_seen, a.last_seen,\n"
            + "  (SELECT COUNT(*) FROM port p WHERE p.asset_id = a.id AND p.state = 'open') AS open_ports,\n"
            + "  (SELECT COUNT(*) FROM observation o WHERE o.entity_kind = 'asset' AND o.entity_id = a.id AND o.provenance = 'passive') AS passive_signals,\n"
            + "  (SELECT COUNT(*) FROM observation o WHERE o.entity_kind = 'asset' AND o.entity_id = a.id AND o.provenance = 'active') AS active_signals\n"
            + "FROM asset a;\n"
            + "\n"
            + "CREATE VIEW IF NOT EXISTS v_asset_service AS\n"
            + "SELECT p.asset_id, p.port, p.proto, p.provenance AS port_provenance,\n"
            + "       s.name AS service, s.product, s.version, s.provenance AS service_provenance\n"
            + "FROM port p LEFT JOIN service s ON s.port_id = p.id;\n";

    /* ------------------------------------------------------------------ 知识库 schema */

    /** POC 知识库（knowledge.db，跨靶标共享），照搬原版 KNOWLEDGE_DDL。 */
    public static final String KNOWLEDGE_DDL = "\n"
            + "CREATE TABLE IF NOT EXISTS poc (\n"
            + "  id INTEGER PRIMARY KEY AUTOINCREMENT,\n"
            + "  code TEXT NOT NULL,\n"
            + "  title TEXT NOT NULL,\n"
            + "  kind TEXT,\n"
            + "  category TEXT,\n"
            + "  cve TEXT,\n"
            + "  component TEXT,\n"
            + "  versions TEXT,\n"
            + "  severity TEXT,\n"
            + "  language TEXT,\n"
            + "  source TEXT,\n"
            + "  source_url TEXT,\n"
            + "  description TEXT,\n"
            + "  usage TEXT,\n"
            + "  content TEXT,\n"
            + "  path TEXT,\n"
            + "  verified INTEGER DEFAULT 0,\n"
            + "  verified_note TEXT,\n"
            + "  hit_count INTEGER DEFAULT 0,\n"
            + "  used_on TEXT,\n"
            + "  engagement_id TEXT,\n"
            + "  engagement_name TEXT,\n"
            + "  asset_target TEXT,\n"
            + "  found_by_agent TEXT,\n"
            + "  tags TEXT,\n"
            + "  created_by TEXT, created_at TEXT, updated_at TEXT,\n"
            + "  UNIQUE(code)\n"
            + ");\n"
            + "CREATE INDEX IF NOT EXISTS ix_poc_cve ON poc(cve);\n"
            + "CREATE INDEX IF NOT EXISTS ix_poc_component ON poc(component);\n"
            + "CREATE INDEX IF NOT EXISTS ix_poc_kind ON poc(kind, verified);\n"
            + "CREATE INDEX IF NOT EXISTS ix_poc_category ON poc(category);\n"
            + "CREATE INDEX IF NOT EXISTS ix_poc_engagement ON poc(engagement_id);\n";

    /* ------------------------------------------------------------------ FTS 能力探测 */

    /**
     * 本机 SQLite 是否支持 FTS4（Android 自带，但极少数 ROM 裁剪过）。
     *
     * <p><b>必须探测</b>：FTS 是编译期选项，不同构建并不一致（与原版 FTS5 探测同一理由）。
     * 语义：只有 FTS 缺席时才降级成 LIKE 检索——支持 FTS 的设备行为完全不变。
     *
     * @param conn 已打开的 JDBC 连接
     * @return true 表示可以建 FTS 虚拟表
     */
    public static boolean ftsSupported(java.sql.Connection conn) {
        java.sql.Statement st = null;
        try {
            st = conn.createStatement();
            st.execute("CREATE VIRTUAL TABLE __fts4_probe USING fts4(x)");
            return true;
        } catch (Exception e) {
            return false;
        } finally {
            if (st != null) {
                try {
                    st.execute("DROP TABLE IF EXISTS __fts4_probe");
                } catch (Exception ignore) {
                    // 探测表清理失败不影响判定
                }
                try {
                    st.close();
                } catch (Exception ignore) {
                    // 连接由调用方关闭
                }
            }
        }
    }

    /* ------------------------------------------------------------------ 组装入口 */

    /**
     * 完整建库脚本，<b>已切成单条 SQL 语句</b>（业务表 + 索引/视图 + evidence 账本；
     * FTS 表按能力探测拼入）。
     *
     * <p><b>为什么必须切</b>：{@code SQLiteDatabase.execSQL} 与 JDBC
     * {@code Statement.execute} 都是<b>单语句语义</b>——整段脚本一次传入只会执行第一条，
     * 后面的表静默不建，首个查询才炸"no such table"（实测踩过）。返回单条列表，
     * 调用方逐条 {@code execSQL} 即可，不必自己再切。
     *
     * <p>SQL 注释（{@code --} 行注释与 {@code /* 块注释 *}{@code /}）在切分前剥离，
     * 避免语句文本里的分号/换行干扰切分。
     *
     * @param fts true 时包含两张 FTS4 虚拟表
     */
    public static List<String> fullDdl(boolean fts) {
        List<String> parts = new ArrayList<>();
        parts.add(DDL);
        parts.add(DDL_INDEXES);
        parts.add(EvidenceLedger.DDL);
        if (fts) {
            parts.add(ASSET_FTS_DDL);
            parts.add(POC_FTS_DDL);
        }
        return statements(parts);
    }

    /** 知识库建库脚本（POC 表 + 索引 + 可选 FTS 表），已切成单条语句。 */
    public static List<String> knowledgeDdl(boolean fts) {
        List<String> parts = new ArrayList<>();
        parts.add(KNOWLEDGE_DDL);
        if (fts) {
            parts.add(POC_FTS_DDL);
        }
        return statements(parts);
    }

    /**
     * 把若干段 DDL 文本剥注释后按语句切分。
     *
     * <p>切分只认语句结束的 {@code ;}（其后是换行/空白/文本结束）。FTS4 建表语句里
     * 不含分号字面量，业务 DDL 的字符串默认值（{@code DEFAULT 'x'}）也不含分号，
     * 因此按分号切分是安全的。
     */
    static List<String> statements(List<String> ddlTexts) {
        List<String> out = new ArrayList<>();
        for (String text : ddlTexts) {
            String stripped = stripSqlComments(text);
            for (String stmt : stripped.split(";")) {
                String trimmed = stmt.trim();
                if (!trimmed.isEmpty()) {
                    out.add(trimmed);
                }
            }
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 剥离 SQL 注释：{@code -- 到行尾} 与 {@code /* ... *}{@code /}。
     * 字符串字面量（{@code 'x'}）内的分号与注释样文本不参与——DDL 的默认值都是
     * 简单词表，不需要完整的字符串状态机，但引号内的内容必须跳过。
     */
    static String stripSqlComments(String sql) {
        StringBuilder sb = new StringBuilder(sql.length());
        int n = sql.length();
        for (int i = 0; i < n; i++) {
            char c = sql.charAt(i);
            if (c == '\'') {
                // 字符串字面量：原样复制到闭引号
                int close = sql.indexOf('\'', i + 1);
                if (close < 0) {
                    sb.append(sql.substring(i));
                    break;
                }
                sb.append(sql, i, close + 1);
                i = close;
                continue;
            }
            if (c == '-' && i + 1 < n && sql.charAt(i + 1) == '-') {
                int nl = sql.indexOf('\n', i);
                if (nl < 0) {
                    break;
                }
                i = nl; // 换行保留（下一轮循环写入）
                continue;
            }
            if (c == '/' && i + 1 < n && sql.charAt(i + 1) == '*') {
                int close = sql.indexOf("*/", i + 2);
                if (close < 0) {
                    break;
                }
                i = close + 1;
                continue;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    /** 表名清单（业务表 23 张，不含 FTS/evidence；测试校验 schema 完整性用）。 */
    public static final String[] TABLES = {
        "scan_run", "segment", "asset", "asset_name", "port", "service", "fingerprint",
        "observation", "edge", "tag", "vuln", "score_point", "stage", "score_hit",
        "credential", "access_session", "webshell", "tunnel", "http_evidence",
        "attack_file", "attack_step", "shot",
    };

    /** 知识库表名。 */
    public static final String[] KNOWLEDGE_TABLES = {"poc"};

    private RedteamSchema() {}
}
