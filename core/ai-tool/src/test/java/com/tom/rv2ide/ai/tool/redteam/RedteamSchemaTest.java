/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Schema 完整性：全部 DDL 可在真实 SQLite 引擎上执行、表/索引/视图/FTS 齐全、可重复执行。
 * JVM 上用 sqlite-jdbc 验证，语义与 Android framework SQLite 同源。
 */
final class RedteamSchemaTest {

    static {
        // gradle 测试类路径下 ServiceLoader 偶发不注册（JDBC4 SPI 探测依赖
        // DriverManager 的调用方类加载器上下文），显式加载最稳。
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("sqlite-jdbc not on test classpath", e);
        }
    }

    private static Connection open(boolean fts) throws Exception {
        Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
        try (Statement st = conn.createStatement()) {
            for (String ddl : RedteamSchema.fullDdl(fts)) {
                st.execute(ddl);
            }
        }
        return conn;
    }

    @Test
    void fullDdlExecutesAndCreatesAllTables() throws Exception {
        try (Connection conn = open(true)) {
            for (String table : RedteamSchema.TABLES) {
                assertTrue(tableExists(conn, table), "missing table: " + table);
            }
            assertTrue(tableExists(conn, "evidence"));
            assertTrue(tableExists(conn, "evidence_verification"));
            assertTrue(tableExists(conn, "residual_unknown"));
            assertTrue(viewExists(conn, "v_asset_summary"));
            assertTrue(viewExists(conn, "v_asset_service"));
        }
    }

    @Test
    void ftsTablesCreatedWhenSupported() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:")) {
            boolean fts = RedteamSchema.ftsSupported(conn);
            try (Statement st = conn.createStatement()) {
                for (String ddl : RedteamSchema.fullDdl(fts)) {
                    st.execute(ddl);
                }
            }
            assertEquals(fts, tableExists(conn, "asset_fts"));
            assertEquals(fts, tableExists(conn, "poc_fts"));
        }
    }

    @Test
    void ddlIsIdempotent() throws Exception {
        // 重复执行全量 DDL 不抛错（CREATE IF NOT EXISTS 纪律）
        try (Connection conn = open(true); Statement st = conn.createStatement()) {
            assertDoesNotThrow(() -> {
                for (String ddl : RedteamSchema.fullDdl(true)) {
                    st.execute(ddl);
                }
            });
        }
    }

    @Test
    void knowledgeDdlCreatesPocTable() throws Exception {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite::memory:");
                Statement st = conn.createStatement()) {
            for (String ddl : RedteamSchema.knowledgeDdl(false)) {
                st.execute(ddl);
            }
            assertTrue(tableExists(conn, "poc"));
        }
    }

    @Test
    void insertAndQueryAcrossCoreTables() throws Exception {
        try (Connection conn = open(false); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO segment(cidr, ip_start, ip_end, source) "
                    + "VALUES('10.0.0.0/24','10.0.0.1','10.0.0.254','manual')");
            st.execute("INSERT INTO asset(segment_cidr, ip, state) "
                    + "VALUES('10.0.0.0/24','10.0.0.5','unknown')");
            st.execute("INSERT INTO port(asset_id, proto, port, state) "
                    + "VALUES(1,'tcp',8080,'open')");
            st.execute("INSERT INTO vuln(asset_id, cve, title, severity, status, evidence) "
                    + "VALUES(1,'CVE-2024-1234','测试漏洞','high','candidate','回显文本')");
            st.execute("INSERT INTO score_point(code, name, points, cap, dedup_scope, rule) "
                    + "VALUES('server-host','服务器主机权限',50,600,'system',3)");
            st.execute("INSERT INTO score_hit(point_id, asset_id, target, points, multiplier) "
                    + "VALUES(1,1,'10.0.0.5:8080',50,1)");

            ResultSet rs = st.executeQuery(
                    "SELECT a.ip, p.port, v.cve FROM asset a "
                    + "JOIN port p ON p.asset_id = a.id "
                    + "JOIN vuln v ON v.asset_id = a.id");
            assertTrue(rs.next());
            assertEquals("10.0.0.5", rs.getString(1));
            assertEquals(8080, rs.getInt(2));
            assertEquals("CVE-2024-1234", rs.getString(3));

            rs = st.executeQuery("SELECT COUNT(*) FROM v_asset_summary WHERE ip = '10.0.0.5'");
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
        }
    }

    @Test
    void evidenceLedgerTablesAcceptRows() throws Exception {
        try (Connection conn = open(false); Statement st = conn.createStatement()) {
            st.execute("INSERT INTO evidence(ev_id, confidence, authority, operation, result) "
                    + "VALUES('ev_abc','claimed','subagent-report','nmap_scan','{\"open\":22}')");
            st.execute("INSERT INTO evidence_verification(claim_id, observation_id) "
                    + "VALUES('ev_abc','ev_def')");
            st.execute("INSERT INTO residual_unknown(unk_id, question) "
                    + "VALUES('unk_1','22 端口是不是 SSH')");
            ResultSet rs = st.executeQuery(
                    "SELECT e.confidence, u.status FROM evidence e, residual_unknown u");
            assertTrue(rs.next());
            assertEquals("claimed", rs.getString(1));
            assertEquals("open", rs.getString(2));
        }
    }

    @Test
    void fullDdlReturnsIndividualStatements() {
        // execSQL/execute 是单语句语义：返回值必须是切好的单条列表，且每条不含分号结尾
        List<String> stmts = RedteamSchema.fullDdl(true);
        assertTrue(stmts.size() >= 45, "23 表 + 40 索引 + 2 视图 + evidence 3 表 → 远超 45 条");
        for (String s : stmts) {
            assertFalse(s.contains(";"), "语句内不应再含分号: " + s.substring(0, Math.min(60, s.length())));
            assertTrue(s.toUpperCase().contains("CREATE"),
                    "每条都应是 CREATE: " + s.substring(0, Math.min(60, s.length())));
        }
        // FTS 开关只影响虚拟表条数
        List<String> noFts = RedteamSchema.fullDdl(false);
        assertEquals(stmts.size() - 2, noFts.size());
    }

    @Test
    void stripSqlCommentsRemovesBlockAndLineComments() {
        String sql = "-- 行注释\nCREATE TABLE t1 (a INT /* 块\n注释 */ , b TEXT); -- 尾注释\n"
                + "CREATE TABLE t2 (c TEXT DEFAULT 'a;b');";
        String stripped = RedteamSchema.stripSqlComments(sql);
        assertFalse(stripped.contains("行注释"));
        assertFalse(stripped.contains("块"));
        // 字符串字面量里的分号必须保留
        assertTrue(stripped.contains("'a;b'"));
    }

    private static boolean tableExists(Connection conn, String name) throws Exception {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, name, null)) {
            return rs.next();
        }
    }

    private static boolean viewExists(Connection conn, String name) throws Exception {
        try (ResultSet rs = conn.getMetaData().getTables(null, null, name,
                new String[] {"VIEW"})) {
            return rs.next();
        }
    }
}
