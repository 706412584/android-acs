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

package com.tom.rv2ide.artificial.agent.redteam;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import com.tom.rv2ide.ai.tool.RedteamSlotPort;
import com.tom.rv2ide.ai.tool.RedteamStorePort;
import com.tom.rv2ide.ai.tool.redteam.EvidenceLedger;
import com.tom.rv2ide.ai.tool.redteam.RedteamSchema;
import com.tom.rv2ide.ai.tool.redteam.RedteamSlotRegistry;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 红队事实库的 Android SQLite 实现。
 *
 * <p><b>为什么用 framework SQLiteOpenHelper 而不是 Room</b>：ACS 全仓库无 ORM
 * （ConversationStore 也是刻意 JSONL）；这里数据形状是 25 表的关系库，
 * framework API + 手写 SQL 与纯 Java 层的 schema 定义（{@link RedteamSchema}）
 * 直接对应，不引入新依赖。
 *
 * <p><b>库文件布局</b>（与原版对齐，落 {@code filesDir/ai/redteam/}）：
 * <pre>
 *   engagements/&lt;id&gt;/assets.db   每靶标一库（WAL）
 *   knowledge.db                 根级 POC 知识库
 *   engagements.json             靶标注册表（id → 单位名/授权/创建时间）
 *   session-bindings.json        会话 → 靶标绑定（子会话继承父绑定）
 *   engagements/&lt;id&gt;/shots/      截图落盘目录
 * </pre>
 *
 * <p><b>会话→靶标绑定</b>：{@code bindEngagement} 按"会话前缀"继承——子会话 id
 * 以父会话 id 为前缀时自动继承父绑定（与 SubAgentRegistry 的会话 id 体系一致）。
 */
public final class RedteamStoreImpl extends SQLiteOpenHelper
        implements RedteamStorePort, RedteamSlotPort {

    private static final String DB_NAME = "redteam-registry.db";
    private static final int DB_VERSION = 1;
    private static final String REGISTRY_TABLE = "engagement_registry";
    private static final String BINDING_TABLE = "session_bindings";

    private final File rootDir;
    private final Map<String, SQLiteDatabase> engagementDbs = new HashMap<>();
    private SQLiteDatabase knowledgeDb;
    private final RedteamSlotRegistry slotRegistry = new RedteamSlotRegistry();

    public RedteamStoreImpl(Context context) {
        // registry 库只存靶标注册表与绑定；各靶标的事实数据在独立 assets.db
        super(context.getApplicationContext(),
                new File(context.getFilesDir(), "ai/redteam/" + DB_NAME).getAbsolutePath(),
                null, DB_VERSION);
        this.rootDir = new File(context.getFilesDir(), "ai/redteam");
        // noinspection ResultOfMethodCallIgnored
        rootDir.mkdirs();
    }

    /* ------------------------------------------------------------------ 生命周期 */

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + REGISTRY_TABLE + " ("
                + "id TEXT PRIMARY KEY, unit_name TEXT NOT NULL, authorization TEXT,"
                + " note TEXT, created_at TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS " + BINDING_TABLE + " ("
                + "conversation_id TEXT PRIMARY KEY, engagement_id TEXT NOT NULL,"
                + " bound_at TEXT)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v1 起步：暂无历史版本迁移
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        // WAL + 忙等：与原版 PRAGMA 一致。
        // busy_timeout 不能走 execSQL——onConfigure 阶段的 PRAGMA 被框架分类为查询语句，
        // execSQL 抛 "unknown error (code 0 SQLITE_OK): Queries can be performed using
        // query or rawQuery methods only"（实测踩过：这正是全部红队工具报同一句错误的
        // 根因——helper 打开 registry db 时 onConfigure 就炸，每个写操作都失败）。
        // 版本化 PRAGMA 用 Android 的显式 API 等价物。
        db.enableWriteAheadLogging();
        db.setMaxSqlCacheSize(8); // 占位无害；真正的 busy_timeout 见下
        // framework 无 busy_timeout 直接 API；用 rawQuery 执行 PRAGMA（查询路径合法）
        android.database.Cursor c = db.rawQuery("PRAGMA busy_timeout = 5000", null);
        if (c != null) {
            c.close();
        }
    }

    private synchronized SQLiteDatabase engagementDb(String engagementId) {
        SQLiteDatabase db = engagementDbs.get(engagementId);
        if (db == null || !db.isOpen()) {
            File dir = new File(engagementDir(engagementId));
            // noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            boolean fts = RedteamSchema.ftsSupported(null) && false; // JDBC 探测不适用 Android；直接建 FTS4（框架自带）
            db = SQLiteDatabase.openOrCreateDatabase(
                    new File(dir, "assets.db"), null);
            configureConnection(db);
            for (String stmt : RedteamSchema.fullDdl(true)) {
                db.execSQL(stmt);
            }
            // 旧库补列：score_hit 后加的倍率来源字段（CREATE IF NOT EXISTS 不会补列）。
            ensureColumn(db, "score_hit", "data_scale", "TEXT");
            ensureColumn(db, "score_hit", "ip_version", "INTEGER");
            engagementDbs.put(engagementId, db);
        }
        return db;
    }

    private synchronized SQLiteDatabase knowledge() {
        if (knowledgeDb == null || !knowledgeDb.isOpen()) {
            knowledgeDb = SQLiteDatabase.openOrCreateDatabase(
                    new File(rootDir, "knowledge.db"), null);
            configureConnection(knowledgeDb);
            for (String stmt : RedteamSchema.knowledgeDdl(true)) {
                knowledgeDb.execSQL(stmt);
            }
        }
        return knowledgeDb;
    }

    /**
     * 红队允许 3 个以上子 agent 并发写同一 assets.db：WAL + busy_timeout 必须开，
     * 否则并发落库会直接 SQLITE_BUSY。busy_timeout 只能走 rawQuery（见 Registry 的
     * onConfigure 注释：execSQL 执行 PRAGMA 会被框架误分类）。
     */
    private static void configureConnection(SQLiteDatabase db) {
        try {
            db.enableWriteAheadLogging();
        } catch (Exception ignore) {
            // 某些文件系统/只读挂载不支持 WAL：退回默认日志模式，不阻断。
        }
        try {
            android.database.Cursor c = db.rawQuery("PRAGMA busy_timeout = 5000", null);
            if (c != null) {
                c.close();
            }
        } catch (Exception ignore) {
            // 同上。
        }
    }

    private static void ensureColumn(SQLiteDatabase db, String table, String column, String type) {
        try {
            db.execSQL("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (Exception ignore) {
            // 已存在（新库由 DDL 建出）或表尚不存在。
        }
    }

    private String engagementDir(String engagementId) {
        return new File(new File(rootDir, "engagements"), sanitizeId(engagementId)).getAbsolutePath();
    }

    /** id 白名单：只允许字母数字-_，防目录穿越（ConversationLog 同款纪律）。 */
    private static String sanitizeId(String id) {
        if (id == null) return "unknown";
        return id.replaceAll("[^a-zA-Z0-9\\-_]", "_");
    }

    /* ------------------------------------------------------------------ 靶标与会话 */

    @Override
    public Map<String, Object> openEngagement(String conversationId, String unitName,
            String authorization, String note) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            // 纯中文单位名经 sanitizeId 全变成下划线会互相碰撞（"内网靶标"/"演示靶标"
            // 同键串库）。id 用名称哈希（稳定可复现），unit_name 原文存 registry。
            String engagementId = "eng-" + com.tom.rv2ide.ai.tool.redteam.EvidenceLedger
                    .sha256Hex(unitName.trim()).substring(0, 16);
            String now = now();
            // registry 与 binding 必须一起成功：只在 registry 记了靶标、会话却没绑定，
            // 会让模型看到「开靶成功」但后续工具全部报未绑定。两条 upsert 放进同一事务。
            // （assets.db 是另一个库，不能并入本事务，容器初始化放在提交之后。）
            db.beginTransaction();
            try {
                // INSERT OR IGNORE / OR REPLACE 同样触发 Android execSQL 的
                // "unknown error (code 0 SQLITE_OK)" 分类 bug（见 upsert KDoc）——
                // registry/binding 全部走 update-then-insert。
                upsert(db, REGISTRY_TABLE, "id = ?",
                        new String[]{engagementId},
                        "INSERT INTO " + REGISTRY_TABLE
                                + " (id, unit_name, authorization, note, created_at) VALUES (?,?,?,?,?)",
                        new Object[]{engagementId, unitName, authorization, note, now},
                        "unit_name = ?, authorization = ?, note = ?",
                        new Object[]{unitName, authorization, note});
                upsert(db, BINDING_TABLE, "conversation_id = ?",
                        new String[]{conversationId},
                        "INSERT INTO " + BINDING_TABLE
                                + " (conversation_id, engagement_id, bound_at) VALUES (?,?,?)",
                        new Object[]{conversationId, engagementId, now},
                        "engagement_id = ?, bound_at = ?",
                        new Object[]{engagementId, now});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            // 初始化该靶标的库
            engagementDb(engagementId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("engagement_id", engagementId);
            out.put("unit_name", unitName);
            out.put("authorization", authorization);
            out.put("created", now);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> bindEngagement(String conversationId, String engagementId) {
        try {
            SQLiteDatabase db = getWritableDatabase();
            Cursor c = db.rawQuery("SELECT id FROM " + REGISTRY_TABLE + " WHERE id = ?",
                    new String[]{engagementId});
            boolean exists = c.moveToFirst();
            c.close();
            if (!exists) {
                return failMap("靶标不存在：" + engagementId + "（用 redteam_session_bind 不带参数列出全部）");
            }
            upsert(db, BINDING_TABLE, "conversation_id = ?",
                    new String[]{conversationId},
                    "INSERT INTO " + BINDING_TABLE
                            + " (conversation_id, engagement_id, bound_at) VALUES (?,?,?)",
                    new Object[]{conversationId, engagementId, now()},
                    "engagement_id = ?, bound_at = ?",
                    new Object[]{engagementId, now()});
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("bound", engagementId);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> sessionInfo(String conversationId) {
        try {
            String engagementId = boundEngagement(conversationId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("conversation_id", conversationId);
            out.put("engagement_id", engagementId == null ? "" : engagementId);
            if (engagementId != null) {
                SQLiteDatabase db = getReadableDatabase();
                Cursor c = db.rawQuery("SELECT unit_name, authorization, created_at FROM "
                                + REGISTRY_TABLE + " WHERE id = ?",
                        new String[]{engagementId});
                if (c.moveToFirst()) {
                    out.put("unit_name", c.getString(0));
                    out.put("authorization", c.getString(1));
                    out.put("created_at", c.getString(2));
                }
                c.close();
            } else {
                out.put("hint", "当前会话未绑定靶标：用 redteam_engagement_open 开新靶标，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    /** 会话绑定解析：本会话 → 父会话前缀（子会话继承）。 */
    private String boundEngagement(String conversationId) {
        SQLiteDatabase db = getReadableDatabase();
        Cursor c = db.rawQuery("SELECT engagement_id FROM " + BINDING_TABLE
                + " WHERE conversation_id = ?", new String[]{conversationId});
        String direct = c.moveToFirst() ? c.getString(0) : null;
        c.close();
        if (direct != null) {
            return direct;
        }
        // 子会话继承：父会话 id 是本会话 id 的前缀（SubAgentRegistry 的 id 体系）
        Cursor all = db.rawQuery("SELECT conversation_id, engagement_id FROM " + BINDING_TABLE
                + " ORDER BY LENGTH(conversation_id) DESC", null);
        String inherited = null;
        while (all.moveToNext()) {
            String parent = all.getString(0);
            if (conversationId.startsWith(parent) && parent.length() > 0) {
                inherited = all.getString(1);
                break;
            }
        }
        all.close();
        return inherited;
    }

    @Override
    public List<Map<String, Object>> listEngagements() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            SQLiteDatabase db = getReadableDatabase();
            Cursor c = db.rawQuery("SELECT id, unit_name, authorization, created_at FROM "
                    + REGISTRY_TABLE + " ORDER BY created_at DESC", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getString(0));
                m.put("unit_name", c.getString(1));
                m.put("authorization", c.getString(2));
                m.put("created_at", c.getString(3));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 查询失败返回空列表（UI/模型按空集处理）
        }
        return out;
    }

    @Override
    public synchronized Map<String, Object> closeEngagement(String engagementId) {
        // synchronized 与 engagementDb()/knowledge() 同锁：关库可能与并发工具调用
        // （打开同名库）竞争 engagementDbs，HashMap 非线程安全。
        try {
            SQLiteDatabase db = engagementDbs.remove(engagementId);
            if (db != null && db.isOpen()) {
                db.close();
            }
            slotRegistry.clear();
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("closed", engagementId);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    /* ------------------------------------------------------------------ 资产族（写路径示例 + 查询） */

    @Override
    public Map<String, Object> assetAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String ip = str(args, "ip");
            String segment = str(args, "segment");
            if (segment == null || segment.isEmpty()) {
                segment = segmentOf(ip);
            }
            String now = now();
            // 列清单与 RedteamSchema 的 asset 表对齐（provenance_placeholder 是笔误——
            // 该列不存在）。upsert 用 update-then-insert 助手（ON CONFLICT 在 Android
            // execSQL 上报 "unknown error (code 0 SQLITE_OK)"，见 upsert 的 KDoc）。
            upsert(db, "asset", "segment_cidr = ? AND ip = ?",
                    new String[]{segment, ip},
                    "INSERT INTO asset (segment_cidr, ip, primary_name, "
                            + "first_seen, last_seen, discovered_at) VALUES (?,?,?,?,?,?)",
                    new Object[]{segment, ip, str(args, "name"), now, now, now},
                    "last_seen = ?",
                    new Object[]{now});
            // provenance 走 observation 表（schema 的口径）
            long assetId = queryLong(db, "SELECT id FROM asset WHERE segment_cidr = ? AND ip = ?",
                    segment, ip);
            db.execSQL("INSERT INTO observation (entity_kind, entity_id, attr, value, provenance, tool, collected_at) "
                            + "VALUES ('asset', ?, 'discovery', ?, ?, ?, ?)",
                    new Object[]{assetId, str(args, "banner"), str(args, "provenance"),
                            str(args, "tool"), now});
            // 端口
            String ports = str(args, "ports");
            if (ports != null && !ports.isEmpty()) {
                for (String p : ports.split("[,\\s]+")) {
                    try {
                        int portNum = Integer.parseInt(p.trim());
                        upsert(db, "port", "asset_id = ? AND proto = ? AND port = ?",
                                new String[]{String.valueOf(assetId), "tcp", String.valueOf(portNum)},
                                "INSERT INTO port (asset_id, proto, port, state, provenance, tool, "
                                        + "banner, first_seen, last_seen) VALUES (?,?,?,?,?,?,?,?,?)",
                                new Object[]{assetId, "tcp", portNum, "open", str(args, "provenance"),
                                        str(args, "tool"), str(args, "banner"), now, now},
                                "last_seen = ?",
                                new Object[]{now});
                    } catch (NumberFormatException ignore) {
                        // 端口段写错跳过该项，不失败整条登记
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("asset_id", assetId);
            out.put("segment", segment);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    /**
     * 解析会话绑定的靶标 id；未绑定时返回 null。
     *
     * <p><b>为什么不再兜底回会话 id</b>：那会让 engagementDb 在
     * {@code engagements/<convId>/} 下静默建一个不在 registry 里的幽灵靶标库，
     * 模型拿到 ok:true 以为落库成功，面板与报告却看不到——失败必须显式。
     * 调用方拿到 null 时应返回「先 redteam_engagement_open / redteam_session_bind」。
     */
    private String boundOrDirect(String conversationId) {
        return boundEngagement(conversationId);
    }

    private static String segmentOf(String ip) {
        if (ip == null) return "unknown/32";
        // IPv4 → /24 C 段；其余给单机段
        String[] parts = ip.split("\\.");
        if (parts.length == 4) {
            return parts[0] + "." + parts[1] + "." + parts[2] + ".0/24";
        }
        return "single/" + sanitizeId(ip);
    }

    @Override
    public Map<String, Object> assetLink(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            upsert(db, "edge",
                    "src_kind = 'asset' AND src_id = ? AND dst_kind = 'asset' AND dst_id = ? AND relation = ?",
                    new String[]{str(args, "src"), str(args, "dst"), str(args, "relation")},
                    "INSERT INTO edge (src_kind, src_id, dst_kind, dst_id, relation, "
                            + "first_seen, last_seen) VALUES (?,?,?,?,?,?,?)",
                    new Object[]{"asset", str(args, "src"), "asset", str(args, "dst"),
                            str(args, "relation"), now(), now()},
                    "last_seen = ?",
                    new Object[]{now()});
            return okMap("linked");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> assetQuery(String engagementId, Map<String, Object> filter) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            StringBuilder sql = new StringBuilder(
                    "SELECT id, ip, segment_cidr, state, primary_name, priority, potential, scope "
                            + "FROM asset WHERE 1=1");
            List<String> params = new ArrayList<>();
            String segment = str(filter, "segment");
            if (segment != null && !segment.isEmpty()) {
                sql.append(" AND segment_cidr = ?");
                params.add(segment);
            }
            String keyword = str(filter, "keyword");
            if (keyword != null && !keyword.isEmpty()) {
                sql.append(" AND (ip LIKE ? OR primary_name LIKE ?)");
                params.add("%" + keyword + "%");
                params.add("%" + keyword + "%");
            }
            long limit = 50;
            try {
                Object l = filter.get("limit");
                if (l instanceof Number) limit = Math.min(((Number) l).longValue(), 200);
            } catch (Exception ignore) {
                // 默认 50
            }
            sql.append(" ORDER BY id LIMIT ").append(limit);
            Cursor c = db.rawQuery(sql.toString(), params.toArray(new String[0]));
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("ip", c.getString(1));
                m.put("segment", c.getString(2));
                m.put("state", c.getString(3));
                m.put("name", c.getString(4));
                m.put("priority", c.getString(5));
                m.put("potential", c.getString(6));
                m.put("scope", c.getString(7));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 失败返回空集
        }
        return out;
    }

    @Override
    public Map<String, Object> assetGet(String engagementId, long assetId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("asset_id", assetId);
            Cursor c = db.rawQuery(
                    "SELECT ip, segment_cidr, state, primary_name, priority, potential, assess_reason "
                            + "FROM asset WHERE id = ?",
                    new String[]{String.valueOf(assetId)});
            if (c.moveToFirst()) {
                out.put("ip", c.getString(0));
                out.put("segment", c.getString(1));
                out.put("state", c.getString(2));
                out.put("name", c.getString(3));
                out.put("priority", c.getString(4));
                out.put("potential", c.getString(5));
                out.put("assess_reason", c.getString(6));
            }
            c.close();
            List<Map<String, Object>> ports = new ArrayList<>();
            Cursor p = db.rawQuery("SELECT proto, port, state, banner FROM port WHERE asset_id = ?",
                    new String[]{String.valueOf(assetId)});
            while (p.moveToNext()) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("proto", p.getString(0));
                pm.put("port", p.getInt(1));
                pm.put("state", p.getString(2));
                pm.put("banner", p.getString(3));
                ports.add(pm);
            }
            p.close();
            out.put("ports", ports);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> assetStats(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("assets", queryLong(db, "SELECT COUNT(*) FROM asset"));
            out.put("segments", queryLong(db, "SELECT COUNT(DISTINCT segment_cidr) FROM asset"));
            out.put("ports", queryLong(db, "SELECT COUNT(*) FROM port WHERE state = 'open'"));
            out.put("vulns", queryLong(db, "SELECT COUNT(*) FROM vuln"));
            out.put("passive", queryLong(db,
                    "SELECT COUNT(*) FROM observation WHERE provenance = 'passive'"));
            out.put("active", queryLong(db,
                    "SELECT COUNT(*) FROM observation WHERE provenance = 'active'"));
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> assetGraph(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            List<Map<String, Object>> edges = new ArrayList<>();
            Cursor c = db.rawQuery("SELECT src_id, relation, dst_id FROM edge LIMIT 500", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("src", c.getString(0));
                m.put("relation", c.getString(1));
                m.put("dst", c.getString(2));
                edges.add(m);
            }
            c.close();
            out.put("edges", edges);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> assetTest(String engagementId, long assetId, String status,
            String notes, String surface, String updatedBy) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE asset SET test_status = ?, test_notes = ?, test_surface = ?, "
                    + "test_updated_at = ?, test_updated_by = ? WHERE id = ?",
                    new Object[]{status, notes, surface, now(), updatedBy, assetId});
            return okMap("tested");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> assetAssess(String engagementId, long assetId, String priority,
            String potential, String reason, String assessedBy) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE asset SET priority = ?, potential = ?, assess_reason = ?, "
                    + "assessed_at = ?, assessed_by = ? WHERE id = ?",
                    new Object[]{priority, potential, reason, now(), assessedBy, assetId});
            return okMap("assessed");
        } catch (Exception e) {
            return fail(e);
        }
    }

    /* ------------------------------------------------------------------ 通用小件 */

    private static String str(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static long queryLong(SQLiteDatabase db, String sql, Object... args) {
        Cursor c = db.rawQuery(sql, toStringArgs(args));
        long v = c.moveToFirst() ? c.getLong(0) : 0;
        c.close();
        return v;
    }

    private static String[] toStringArgs(Object... args) {
        String[] out = new String[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = args[i] == null ? null : String.valueOf(args[i]);
        }
        return out;
    }

    private static String now() {
        return java.time.LocalDateTime.now().toString();
    }

    /**
     * upsert 助手：先 UPDATE，0 行变更再 INSERT。
     *
     * <p><b>为什么不用 {@code INSERT ... ON CONFLICT DO UPDATE}</b>：Android framework 的
     * {@code execSQL} 对 upsert 语句报 "unknown error (code 0 SQLITE_OK): Queries can be
     * performed using query or rawQuery methods only"——它把 upsert 归类为需要结果集的语句
     * 而走了错误的执行路径（实机 Android 10 实测）。{@code INSERT OR REPLACE} 也不行：
     * REPLACE 删旧行再插，会把没列出的列清空——score_point 播种场景下等于清掉用户改过的
     * 分值，语义破坏。update-then-insert 保持"存在则改指定列、不存在才整行插入"的原义。
     */
    private void upsert(SQLiteDatabase db, String table, String uniqueWhere,
            String[] uniqueArgs, String insertSql, Object[] insertArgs,
            String updateSql, Object[] updateArgs) {
        // 绑定顺序：SET 子句的 ? 在前、WHERE 的 ? 在后（同一参数序列）
        Object[] allArgs = new Object[updateArgs.length + uniqueArgs.length];
        System.arraycopy(updateArgs, 0, allArgs, 0, updateArgs.length);
        System.arraycopy(uniqueArgs, 0, allArgs, updateArgs.length, uniqueArgs.length);
        String[] bound = toStringArgs(allArgs);
        // update-then-insert 不是一条原子语句：并发写同一唯一键时，两个写者可能都
        // 看到 updated=0 再同时 INSERT，后到者触发唯一约束。这里包进事务并对冲突
        // 重试一次 UPDATE（另一写者已经插入，此时改走更新即可）。嵌套在调用方的
        // 事务里是允许的（SQLiteDatabase 支持嵌套事务）。
        db.beginTransaction();
        try {
            android.database.sqlite.SQLiteStatement st =
                    db.compileStatement("UPDATE " + table + " SET " + updateSql + " WHERE " + uniqueWhere);
            try {
                st.bindAllArgsAsStrings(bound);
                if (st.executeUpdateDelete() == 0) {
                    try {
                        db.execSQL(insertSql, insertArgs);
                    } catch (android.database.sqlite.SQLiteConstraintException conflict) {
                        android.database.sqlite.SQLiteStatement retry =
                                db.compileStatement("UPDATE " + table + " SET " + updateSql
                                        + " WHERE " + uniqueWhere);
                        try {
                            retry.bindAllArgsAsStrings(bound);
                            retry.executeUpdateDelete();
                        } finally {
                            retry.close();
                        }
                    }
                }
            } finally {
                st.close();
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    private static Map<String, Object> okMap(String op) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("op", op);
        return m;
    }

    private static Map<String, Object> failMap(String error) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", false);
        m.put("error", error);
        return m;
    }

    private static Map<String, Object> fail(Exception e) {
        // store 层失败一律转 fail map（不抛），但栈要在 logcat 可见——
        // 否则像"unknown error (code 0 SQLITE_OK)"这种误导性消息无法定位（实测踩过）
        android.util.Log.e("RedteamStore", "store op failed", e);
        return failMap(e.getMessage() == null ? e.toString() : e.getMessage());
    }

    /* ------------------------------------------------------------------ RedteamSlotPort */

    /** 红队设置页的「每靶标并发上限」接线点（store 单例跨会话共享，装配时同步一次）。 */
    public void setMaxAgents(int maxAgents) {
        slotRegistry.setMaxAgents(maxAgents);
    }

    @Override
    public RedteamSlotRegistry.Status status(String engagementId) {
        return slotRegistry.status(engagementId);
    }

    @Override
    public RedteamSlotRegistry.AcquireResult acquire(String engagementId, String conversationId,
            String agentName) {
        return slotRegistry.acquire(engagementId, conversationId, agentName);
    }

    @Override
    public void release(String engagementId, String conversationId, String agentName) {
        slotRegistry.release(engagementId, conversationId, agentName);
    }

    /* ------------------------------------------------------------------ 其余 store 方法：薄 SQL 封装 */

    @Override
    public Map<String, Object> vulnAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String cve = str(args, "cve");
            String now = now();
            if (cve != null && !cve.isEmpty() && !"无".equals(cve)) {
                long existing = queryLong(db, "SELECT COUNT(*) FROM vuln WHERE cve = ? AND target = ?",
                        cve, str(args, "target"));
                if (existing > 0) {
                    db.execSQL("UPDATE vuln SET severity = ?, status = ?, evidence = ?, found_at = ? "
                            + "WHERE cve = ? AND target = ?",
                            new Object[]{str(args, "severity"), str(args, "status"),
                                    str(args, "evidence"), now, cve, str(args, "target")});
                    long id = queryLong(db, "SELECT id FROM vuln WHERE cve = ? AND target = ?",
                            cve, str(args, "target"));
                    return idOut("vuln_id", id, true);
                }
            }
            db.execSQL("INSERT INTO vuln (asset_id, cve, title, severity, source, status, evidence, "
                    + "target, found_by_agent, found_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{numOrNull(args, "asset_id"), cve, str(args, "title"),
                            str(args, "severity"), "agent", str(args, "status"),
                            str(args, "evidence"), str(args, "target"),
                            str(args, "found_by_agent"), now});
            return idOut("vuln_id", queryLong(db, "SELECT last_insert_rowid()"), true);
        } catch (Exception e) {
            return fail(e);
        }
    }

    private static Map<String, Object> idOut(String key, long id, boolean ok) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", ok);
        m.put(key, id);
        return m;
    }

    private static Long numOrNull(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v instanceof Number) return ((Number) v).longValue();
        return null;
    }

    @Override
    public List<Map<String, Object>> vulnQuery(String engagementId, Map<String, Object> filter) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            StringBuilder sql = new StringBuilder(
                    "SELECT id, cve, title, severity, status, target, evidence, found_at "
                            + "FROM vuln WHERE 1=1");
            List<String> params = new ArrayList<>();
            for (String[] pair : new String[][]{
                    {"severity", " AND severity = ?"}, {"status", " AND status = ?"},
                    {"cve", " AND cve = ?"}}) {
                String v = str(filter, pair[0]);
                if (v != null && !v.isEmpty()) {
                    sql.append(pair[1]);
                    params.add(v);
                }
            }
            String kw = str(filter, "keyword");
            if (kw != null && !kw.isEmpty()) {
                sql.append(" AND (title LIKE ? OR target LIKE ?)");
                params.add("%" + kw + "%");
                params.add("%" + kw + "%");
            }
            sql.append(" ORDER BY id DESC LIMIT 50");
            Cursor c = db.rawQuery(sql.toString(), params.toArray(new String[0]));
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("cve", c.getString(1));
                m.put("title", c.getString(2));
                m.put("severity", c.getString(3));
                m.put("status", c.getString(4));
                m.put("target", c.getString(5));
                m.put("evidence", c.getString(6));
                m.put("found_at", c.getString(7));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 返回空集
        }
        return out;
    }

    @Override
    public Map<String, Object> vulnUpdate(String engagementId, long vulnId, Map<String, Object> patch) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE vuln SET status = COALESCE(?, status), severity = COALESCE(?, severity), "
                    + "evidence = COALESCE(?, evidence) WHERE id = ?",
                    new Object[]{str(patch, "status"), str(patch, "severity"),
                            str(patch, "evidence"), vulnId});
            return okMap("vulnUpdated");
        } catch (Exception e) {
            return fail(e);
        }
    }

    /* ---- credential / webshell / tunnel / access / score / poc / evidence / shots：
            同构的 INSERT OR REPLACE / SELECT 封装，模式与上面一致 ---- */

    @Override
    public Map<String, Object> credentialAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            upsert(db, "credential", "host = ? AND username = ? AND secret_type = ?",
                    new String[]{str(args, "host"), str(args, "username"), str(args, "secret_type")},
                    "INSERT INTO credential (host, username, secret_type, secret_value, privilege, "
                            + "source, found_by_agent, found_at) VALUES (?,?,?,?,?,?,?,?)",
                    new Object[]{str(args, "host"), str(args, "username"), str(args, "secret_type"),
                            str(args, "secret_value"), str(args, "privilege"), str(args, "source"),
                            str(args, "found_by_agent"), now()},
                    "secret_value = ?",
                    new Object[]{str(args, "secret_value")});
            return okMap("credentialAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> credentialList(String engagementId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT id, host, username, secret_type, secret_value, privilege, "
                    + "source, found_at FROM credential ORDER BY id DESC LIMIT 100", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("host", c.getString(1));
                m.put("username", c.getString(2));
                m.put("secret_type", c.getString(3));
                m.put("secret_value", c.getString(4));
                m.put("privilege", c.getString(5));
                m.put("source", c.getString(6));
                m.put("found_at", c.getString(7));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> webshellAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            upsert(db, "webshell", "url = ? AND pass_key = ?",
                    new String[]{str(args, "url"), str(args, "pass_key")},
                    "INSERT INTO webshell (asset_id, url, shell_type, pass_key, privilege, "
                            + "status, created_at) VALUES (?,?,?,?,?,?,?)",
                    new Object[]{numOrNull(args, "asset_id"), str(args, "url"),
                            str(args, "shell_type"), str(args, "pass_key"),
                            str(args, "privilege"), "unknown", now()},
                    "privilege = ?",
                    new Object[]{str(args, "privilege")});
            return okMap("webshellAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> webshellList(String engagementId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT id, url, shell_type, privilege, status, last_check "
                    + "FROM webshell ORDER BY id DESC LIMIT 100", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("url", c.getString(1));
                m.put("shell_type", c.getString(2));
                m.put("privilege", c.getString(3));
                m.put("status", c.getString(4));
                m.put("last_check", c.getString(5));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> webshellUpdate(String engagementId, long id, String status, String note) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE webshell SET status = ?, last_check = ?, check_note = ? WHERE id = ?",
                    new Object[]{status, now(), note, id});
            return okMap("webshellUpdated");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> tunnelAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("INSERT INTO tunnel (asset_id, webshell_id, kind, listen, entry, reach, "
                    + "entry_kind, status, created_at, command) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{numOrNull(args, "asset_id"), numOrNull(args, "webshell_id"),
                            str(args, "kind"), str(args, "listen"), str(args, "entry"),
                            str(args, "reach"), str(args, "entry_kind"), "unknown", now(),
                            str(args, "command")});
            return idOut("tunnel_id", queryLong(db, "SELECT last_insert_rowid()"), true);
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> tunnelList(String engagementId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT id, kind, listen, entry, entry_kind, reach, status "
                    + "FROM tunnel ORDER BY id DESC LIMIT 100", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("kind", c.getString(1));
                m.put("listen", c.getString(2));
                m.put("entry", c.getString(3));
                m.put("entry_kind", c.getString(4));
                m.put("reach", c.getString(5));
                m.put("status", c.getString(6));
                // 计分边界提示：self-only 不算突破
                if ("self-only".equals(c.getString(4))) {
                    m.put("scoring_note", "self-only：只在自己侧开的通道，不算突破、不计分");
                }
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> tunnelUpdate(String engagementId, long id, String status, String reach) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE tunnel SET status = ?, reach = COALESCE(?, reach), last_check = ? WHERE id = ?",
                    new Object[]{status, reach, now(), id});
            return okMap("tunnelUpdated");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> accessAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("INSERT INTO access_session (host, username, method, privilege, session_ref, "
                    + "obtained_at) VALUES (?,?,?,?,?,?)",
                    new Object[]{str(args, "host"), str(args, "username"), str(args, "method"),
                            str(args, "privilege"), str(args, "session_ref"), now()});
            return okMap("accessAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> sessions(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            // 计数走 COUNT(*) 而不是 list().size()：列表查询带 LIMIT 100，超过会被截断。
            out.put("webshells", queryLong(db, "SELECT COUNT(*) FROM webshell"));
            out.put("tunnels", queryLong(db, "SELECT COUNT(*) FROM tunnel"));
            out.put("credentials", queryLong(db, "SELECT COUNT(*) FROM credential"));
            out.put("active_tunnels", queryLong(db, "SELECT COUNT(*) FROM tunnel WHERE status = 'active'"));
            out.put("online_webshells", queryLong(db, "SELECT COUNT(*) FROM webshell WHERE status = 'online'"));
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    /**
     * 载入全部计分命中并执行 {@link com.tom.rv2ide.ai.tool.redteam.ScoreRules#applyScoreCaps}。
     *
     * <p>score_list / score_hit / score_report 三个出口必须共用这一份结果，否则面板、
     * 写入回执与报告的总分会在「去重 / 规则封顶 / G5×2 / G6×3」上各算各的。
     */
    private com.tom.rv2ide.ai.tool.redteam.ScoreRules.Evaluation evaluateScore(SQLiteDatabase db) {
        List<com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit> rows = new ArrayList<>();
        Cursor h = db.rawQuery("SELECT h.id, p.code, h.points, h.asset_id, h.port, h.target, "
                + "h.self_created, h.evidence, h.data_scale, h.ip_version "
                + "FROM score_hit h JOIN score_point p ON p.id = h.point_id", null);
        while (h.moveToNext()) {
            com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit hit =
                    new com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit();
            hit.id = h.getLong(0);
            hit.code = h.getString(1);
            int pts = h.isNull(2) ? 0 : h.getInt(2);
            hit.points = pts > 0 ? pts : null;
            hit.assetId = h.isNull(3) ? null : h.getLong(3);
            hit.port = h.isNull(4) ? null : h.getInt(4);
            hit.target = h.getString(5);
            hit.selfCreated = h.getInt(6) == 1;
            hit.evidence = h.getString(7);
            hit.dataScale = h.getString(8);
            hit.ipVersion = h.isNull(9) ? null : h.getInt(9);
            rows.add(hit);
        }
        h.close();
        Map<String, com.tom.rv2ide.ai.tool.redteam.ScoreRules.PointMeta> meta = new HashMap<>();
        for (com.tom.rv2ide.ai.tool.redteam.ScorePoints.Point p
                : com.tom.rv2ide.ai.tool.redteam.ScorePoints.all()) {
            meta.put(p.code, new com.tom.rv2ide.ai.tool.redteam.ScoreRules.PointMeta(
                    p.rule, p.cap, p.dedupScope, p.points, true));
        }
        return com.tom.rv2ide.ai.tool.redteam.ScoreRules.applyScoreCaps(rows, meta);
    }

    /** 与 score_hit 回执一致的总分：排除 capped / self_created / 无分值。 */
    private static int totalScore(com.tom.rv2ide.ai.tool.redteam.ScoreRules.Evaluation eval) {
        int total = 0;
        for (com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit item : eval.items) {
            if (!item.capped && !item.selfCreated && item.points != null) {
                total += item.points;
            }
        }
        return total;
    }

    @Override
    public Map<String, Object> scoreList(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            // 播种 25 项内置得分点（幂等——存在即跳过，用户改过的分值不被覆盖）。
            // INSERT OR IGNORE 不触发 ON CONFLICT upsert 的 framework bug 路径，安全。
            // 列与参数必须逐位对齐：漏一个 ? 不会报错，只会让后面的列整体错位（曾把
            // sort_order 写成 rule、src 写成 tier，面板/报告读到的全是错值）。
            int sortOrder = 0;
            for (com.tom.rv2ide.ai.tool.redteam.ScorePoints.Point p
                    : com.tom.rv2ide.ai.tool.redteam.ScorePoints.all()) {
                db.execSQL("INSERT OR IGNORE INTO score_point (code, name, category, points, description, enabled, "
                                + "sort_order, src, rule, tier, cap, dedup_scope, builtin) "
                                + "VALUES (?,?,?,?,?,1,?,?,?,?,?,?,1)",
                        new Object[]{p.code, p.name, p.group, p.points, p.description,
                                sortOrder++, p.src, p.rule, p.tier, p.cap, p.dedupScope});
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            List<Map<String, Object>> points = new ArrayList<>();
            Cursor c = db.rawQuery("SELECT code, name, points, cap, rule, tier, enabled FROM score_point "
                    + "ORDER BY sort_order", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", c.getString(0));
                m.put("name", c.getString(1));
                m.put("points", c.getInt(2));
                m.put("cap", c.getInt(3));
                m.put("rule", c.getInt(4));
                m.put("tier", c.getString(5));
                m.put("enabled", c.getInt(6) == 1);
                points.add(m);
            }
            c.close();
            out.put("points", points);
            // 总分必须与 score_hit / score_report 同一口径：ScoreRules 是唯一实现。
            out.put("total_score", totalScore(evaluateScore(db)));
            out.put("hit_count", queryLong(db, "SELECT COUNT(*) FROM score_hit"));
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> scoreHit(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String code = str(args, "point_code");
            Cursor c = db.rawQuery("SELECT id, rule, cap, dedup_scope, points FROM score_point WHERE code = ?",
                    new String[]{code});
            if (!c.moveToFirst()) {
                c.close();
                return failMap("未知得分点 " + code + "：用 redteam_score_list 查有效 code。");
            }
            long pointId = c.getLong(0);
            c.close();
            boolean selfCreated = Boolean.TRUE.equals(args.get("self_created"))
                    || "true".equalsIgnoreCase(str(args, "self_created"));
            Integer tierPoints = numOrNull(args, "points") == null
                    ? null : numOrNull(args, "points").intValue();
            String target = str(args, "target");
            String dataScale = str(args, "data_scale");
            int ipVersion = 0;
            Object rawIpVersion = args.get("ip_version");
            if (rawIpVersion instanceof Number) {
                ipVersion = ((Number) rawIpVersion).intValue();
            } else if (rawIpVersion != null) {
                try {
                    ipVersion = Integer.parseInt(String.valueOf(rawIpVersion).trim());
                } catch (NumberFormatException ignore) {
                    ipVersion = 0;
                }
            }
            String now = now();
            long hitId;
            // executeInsert 直接返回 rowid；不能再用另一条 rawQuery 查 last_insert_rowid()
            // ——连接池可能换了连接，rowid 是连接级状态（会拿到 0 或别人的 id）。
            db.beginTransaction();
            try {
                android.database.sqlite.SQLiteStatement ins = db.compileStatement(
                        "INSERT INTO score_hit (point_id, asset_id, target, evidence, note, "
                                + "self_created, recorded_by, recorded_at, points, multiplier, "
                                + "data_scale, ip_version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)");
                try {
                    ins.bindAllArgsAsStrings(toStringArgs(new Object[]{
                            pointId, numOrNull(args, "asset_id"), target,
                            str(args, "evidence"), str(args, "note"),
                            selfCreated ? 1 : 0, str(args, "recorded_by"), now,
                            tierPoints, 1.0, dataScale, ipVersion > 0 ? ipVersion : null}));
                    hitId = ins.executeInsert();
                } finally {
                    ins.close();
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            // 计分评估走 ScoreRules 唯一实现（含倍率/去重/封顶），三处出口共用。
            com.tom.rv2ide.ai.tool.redteam.ScoreRules.Evaluation eval = evaluateScore(db);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("hit_id", hitId);
            out.put("self_created", selfCreated);
            if (selfCreated) {
                out.put("scoring_note", "自建账号不计分（只作过程记录）");
            }
            for (com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit item : eval.items) {
                if (item.id == hitId && item.capped) {
                    out.put("capped", true);
                    out.put("capped_reason", com.tom.rv2ide.ai.tool.redteam.ScoreRules
                            .scoreCapReasonText(item, item.cappedByPoints));
                }
            }
            int total = 0;
            for (com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit item : eval.items) {
                if (!item.capped && !item.selfCreated && item.points != null) {
                    total += item.points;
                }
            }
            out.put("total_score", total);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> scoreChain(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            List<Map<String, Object>> steps = new ArrayList<>();
            Cursor c = db.rawQuery("SELECT seq, stage, title, tool, result, recorded_at FROM attack_step "
                    + "ORDER BY seq, id LIMIT 200", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("seq", c.getLong(0));
                m.put("stage", c.getString(1));
                m.put("title", c.getString(2));
                m.put("tool", c.getString(3));
                m.put("result", c.getString(4));
                m.put("recorded_at", c.getString(5));
                steps.add(m);
            }
            c.close();
            out.put("steps", steps);
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public String scoreReport(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return "红队演练未绑定靶标：先 redteam_engagement_open 开靶或 redteam_session_bind 绑定后再生成报告。";
            }
            SQLiteDatabase db = engagementDb(eid);
            StringBuilder sb = new StringBuilder();
            sb.append("# 红队演练得分报告\n\n");
            Cursor reg = getReadableDatabase().rawQuery(
                    "SELECT unit_name, authorization, created_at FROM " + REGISTRY_TABLE
                            + " WHERE id = ?", new String[]{eid});
            if (reg.moveToFirst()) {
                sb.append("- 靶标：").append(reg.getString(0)).append('\n');
                sb.append("- 授权依据：").append(reg.getString(1)).append('\n');
                sb.append("- 开靶时间：").append(reg.getString(2)).append('\n');
            }
            reg.close();
            Map<String, Object> stats = assetStats(eid);
            sb.append("- 资产：").append(stats.get("assets"))
                    .append("（段 ").append(stats.get("segments")).append("）\n");
            sb.append("- 漏洞：").append(stats.get("vulns")).append('\n');
            sb.append('\n');
            // 报告分值必须与 score_list/score_hit 同源：被去重或规则封顶的命中不计分。
            com.tom.rv2ide.ai.tool.redteam.ScoreRules.Evaluation eval = evaluateScore(db);
            Map<Long, com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit> byId = new HashMap<>();
            for (com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit item : eval.items) {
                byId.put(item.id, item);
            }
            Cursor hits = db.rawQuery(
                    "SELECT h.id, p.code, p.name, h.target, h.evidence FROM score_hit h "
                            + "JOIN score_point p ON p.id = h.point_id "
                            + "WHERE h.self_created = 0 ORDER BY h.recorded_at", null);
            boolean any = false;
            while (hits.moveToNext()) {
                any = true;
                com.tom.rv2ide.ai.tool.redteam.ScoreRules.ScoreHit item =
                        byId.get(hits.getLong(0));
                int points = item == null || item.points == null ? 0 : item.points;
                boolean capped = item != null && item.capped;
                sb.append("## ").append(hits.getString(2)).append("（").append(hits.getString(1))
                        .append("）\n");
                sb.append("- 目标：").append(hits.getString(3)).append('\n');
                sb.append("- 分值：").append(capped ? "0（封顶/去重，不计分）" : points).append('\n');
                sb.append("- 证据：").append(hits.getString(4)).append('\n');
                sb.append('\n');
            }
            hits.close();
            if (!any) {
                sb.append("（暂无已验证的计分成果）\n");
            }
            sb.append("- 总分：").append(totalScore(eval)).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return "生成红队报告失败：" + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    @Override
    public Map<String, Object> chainAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            long seq = queryLong(db, "SELECT COALESCE(MAX(seq), 0) + 1 FROM attack_step");
            db.execSQL("INSERT INTO attack_step (seq, stage, title, detail, asset_id, vuln_id, "
                    + "tool, result, recorded_by, recorded_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{seq, str(args, "stage"), str(args, "title"), str(args, "detail"),
                            numOrNull(args, "asset_id"), numOrNull(args, "vuln_id"),
                            str(args, "tool"), str(args, "result"), str(args, "recorded_by"), now()});
            return idOut("step_id", queryLong(db, "SELECT last_insert_rowid()"), true);
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> chainList(String engagementId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT seq, stage, title, tool, result FROM attack_step "
                    + "ORDER BY seq, id LIMIT 200", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("seq", c.getLong(0));
                m.put("stage", c.getString(1));
                m.put("title", c.getString(2));
                m.put("tool", c.getString(3));
                m.put("result", c.getString(4));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> httpEvidenceAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("INSERT INTO http_evidence (vuln_id, asset_id, label, method, url, status, "
                    + "request, response, captured_by, captured_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{numOrNull(args, "vuln_id"), numOrNull(args, "asset_id"),
                            str(args, "label"), str(args, "method"), str(args, "url"),
                            numOrNull(args, "status"), str(args, "request"), str(args, "response"),
                            str(args, "captured_by"), now()});
            return okMap("httpEvidenceAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> attackFileAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String target = str(args, "target");
            String name = str(args, "name");
            String dir = new File(new File(engagementDir(boundOrDirect(engagementId)),
                    "attack-files"), sanitizeId(target)).getAbsolutePath();
            // noinspection ResultOfMethodCallIgnored
            new File(dir).mkdirs();
            String path = new File(dir, sanitizeId(name)).getAbsolutePath();
            java.nio.file.Files.write(java.nio.file.Paths.get(path),
                    str(args, "content").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            upsert(db, "attack_file", "target = ? AND name = ?",
                    new String[]{target, name},
                    "INSERT INTO attack_file (target, name, kind, path, description, created_by, "
                            + "created_at) VALUES (?,?,?,?,?,?,?)",
                    new Object[]{target, name, str(args, "kind"), path, str(args, "description"),
                            str(args, "created_by"), now()},
                    "path = ?",
                    new Object[]{path});
            return okMap("attackFileAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public List<Map<String, Object>> attackFileList(String engagementId) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT id, target, name, kind, path, created_at FROM attack_file "
                    + "ORDER BY id DESC LIMIT 100", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("target", c.getString(1));
                m.put("name", c.getString(2));
                m.put("kind", c.getString(3));
                m.put("path", c.getString(4));
                m.put("created_at", c.getString(5));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> shotAdd(String engagementId, Map<String, Object> args) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String content = str(args, "content");
            String kind = str(args, "kind");
            if (kind == null || kind.isEmpty()) {
                kind = "screenshot";
            }
            byte[] bytes = decodeShotContent(content, kind);
            // 截断到 2MB 防内存/磁盘爆；哈希按实际写入的字节计算。
            if (bytes.length > 2 * 1024 * 1024) {
                bytes = java.util.Arrays.copyOf(bytes, 2 * 1024 * 1024);
            }
            String sha256 = com.tom.rv2ide.ai.tool.redteam.EvidenceLedger.sha256Hex(bytes);
            File shotsDir = new File(engagementDir(eid), "shots");
            if (!shotsDir.isDirectory() && !shotsDir.mkdirs()) {
                return failMap("无法创建截图目录：" + shotsDir.getAbsolutePath());
            }
            File target = new File(shotsDir, sha256 + ".data");
            // 先落盘成功再写库：避免 DB 有记录、文件却没写出来（或反之）。
            java.nio.file.Files.write(target.toPath(), bytes);
            try {
                db.execSQL("INSERT INTO shot (target, label, note, file, kind, bytes, sha256, created_at) "
                                + "VALUES (?,?,?,?,?,?,?,?)",
                        new Object[]{str(args, "target"), str(args, "label"), str(args, "note"),
                                sha256 + ".data", kind, bytes.length, sha256, now()});
            } catch (Exception insertError) {
                try {
                    java.nio.file.Files.deleteIfExists(target.toPath());
                } catch (Exception ignore) {
                    // 清理失败不影响把原始错误抛给调用方。
                }
                throw insertError;
            }
            return okMap("shotAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    /**
     * 截图内容解码：base64 / data URL / 本机文件路径 → 原始字节；其余按文本（证据卡）。
     *
     * <p>旧实现把 content 直接当 UTF-8 文本写盘，base64 图片存进去是字符串、路径
     * 也不会被读取——库里记了「截图」但打开是乱码。
     */
    private static byte[] decodeShotContent(String content, String kind) {
        if (content == null || content.isEmpty()) {
            return new byte[0];
        }
        boolean screenshot = !"card".equalsIgnoreCase(kind);
        try {
            String base64 = content;
            int marker = content.indexOf(";base64,");
            if (marker >= 0) {
                base64 = content.substring(marker + 8);
            }
            boolean looksBase64 = marker >= 0
                    || (screenshot && content.length() > 64
                        && content.matches("[A-Za-z0-9+/=\\r\\n\\s]+"));
            if (looksBase64) {
                return android.util.Base64.decode(base64, android.util.Base64.DEFAULT);
            }
            if (screenshot) {
                File file = new File(content);
                if (file.isFile()) {
                    return java.nio.file.Files.readAllBytes(file.toPath());
                }
            }
        } catch (Exception ignore) {
            // 不是合法 base64/不可读路径：退回文本保存（kind=card 的摘录卡）。
        }
        return content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    @Override
    public List<Map<String, Object>> shotList(String engagementId, Map<String, Object> filter) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                java.util.List<Map<String, Object>> bindErr = new ArrayList<>();
                bindErr.add(new LinkedHashMap<String, Object>() {{
                    put("ok", false);
                    put("error", "当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                            + "或 redteam_session_bind 绑已有靶标。");
                }});
                return bindErr;
            }

            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT id, label, kind, bytes, sha256, created_at FROM shot "
                    + "ORDER BY id DESC LIMIT 100", null);
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", c.getLong(0));
                m.put("label", c.getString(1));
                m.put("kind", c.getString(2));
                m.put("bytes", c.getLong(3));
                m.put("sha256", c.getString(4));
                m.put("created_at", c.getString(5));
                out.add(m);
            }
            c.close();
        } catch (Exception ignore) {
            // 空集
        }
        return out;
    }

    @Override
    public Map<String, Object> shotDelete(String engagementId, long id) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("DELETE FROM shot WHERE id = ?", new Object[]{id});
            return okMap("shotDelete");
        } catch (Exception e) {
            return fail(e);
        }
    }

    /* ------------------------------------------------------------------ POC 知识库 */

    @Override
    public Map<String, Object> pocSearch(String query, String category) {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            SQLiteDatabase db = knowledge();
            StringBuilder sql = new StringBuilder(
                    "SELECT code, title, category, cve, component, versions, verified, hit_count "
                            + "FROM poc WHERE 1=1");
            List<String> params = new ArrayList<>();
            if (query != null && !query.isEmpty()) {
                sql.append(" AND (code LIKE ? OR title LIKE ? OR component LIKE ? OR cve LIKE ?)");
                params.add("%" + query + "%");
                params.add("%" + query + "%");
                params.add("%" + query + "%");
                params.add("%" + query + "%");
            }
            if (category != null && !category.isEmpty()) {
                sql.append(" AND category = ?");
                params.add(category);
            }
            sql.append(" ORDER BY hit_count DESC LIMIT 50");
            Cursor c = db.rawQuery(sql.toString(), params.toArray(new String[0]));
            while (c.moveToNext()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("code", c.getString(0));
                m.put("title", c.getString(1));
                m.put("category", c.getString(2));
                m.put("cve", c.getString(3));
                m.put("component", c.getString(4));
                m.put("versions", c.getString(5));
                m.put("verified", c.getInt(6) == 1);
                m.put("hit_count", c.getInt(7));
                out.add(m);
            }
            c.close();
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ok", true);
            result.put("results", out);
            return result;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> pocAdd(Map<String, Object> args) {
        try {
            SQLiteDatabase db = knowledge();
            boolean verified = Boolean.TRUE.equals(args.get("verified"));
            upsert(db, "poc", "code = ?",
                    new String[]{str(args, "code")},
                    "INSERT INTO poc (code, title, kind, category, cve, component, versions, "
                            + "usage, content, verified, verified_note, created_at, updated_at) "
                            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{str(args, "code"), str(args, "title"), str(args, "kind"),
                            str(args, "category"), str(args, "cve"), str(args, "component"),
                            str(args, "versions"), str(args, "usage"), str(args, "content"),
                            verified ? 1 : 0, str(args, "verified_note"), now(), now()},
                    "title = ?, usage = ?, content = ?, updated_at = ?",
                    new Object[]{str(args, "title"), str(args, "usage"), str(args, "content"), now()});
            return okMap("pocAdd");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> pocGet(String code) {
        try {
            SQLiteDatabase db = knowledge();
            Cursor c = db.rawQuery("SELECT code, title, category, cve, component, versions, usage, "
                    + "content, verified, verified_note, hit_count FROM poc WHERE code = ?",
                    new String[]{code});
            Map<String, Object> out = new LinkedHashMap<>();
            if (c.moveToFirst()) {
                out.put("ok", true);
                out.put("code", c.getString(0));
                out.put("title", c.getString(1));
                out.put("category", c.getString(2));
                out.put("cve", c.getString(3));
                out.put("component", c.getString(4));
                out.put("versions", c.getString(5));
                out.put("usage", c.getString(6));
                out.put("content", c.getString(7));
                out.put("verified", c.getInt(8) == 1);
                out.put("verified_note", c.getString(9));
                out.put("hit_count", c.getInt(10));
            } else {
                c.close();
                return failMap("知识库没有 " + code);
            }
            c.close();
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> pocUpdate(String code, Map<String, Object> patch) {
        try {
            SQLiteDatabase db = knowledge();
            Boolean verified = patch.get("verified") instanceof Boolean
                    ? (Boolean) patch.get("verified") : null;
            db.execSQL("UPDATE poc SET usage = COALESCE(?, usage), content = COALESCE(?, content), "
                    + "verified = COALESCE(?, verified), verified_note = COALESCE(?, verified_note), "
                    + "updated_at = ? WHERE code = ?",
                    new Object[]{str(patch, "usage"), str(patch, "content"),
                            verified == null ? null : (verified ? 1 : 0),
                            str(patch, "verified_note"), now(), code});
            return okMap("pocUpdate");
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> pocUse(String code, String usedOn) {
        try {
            SQLiteDatabase db = knowledge();
            db.execSQL("UPDATE poc SET hit_count = hit_count + 1, used_on = ? WHERE code = ?",
                    new Object[]{usedOn, code});
            return okMap("pocUse");
        } catch (Exception e) {
            return fail(e);
        }
    }

    /* ------------------------------------------------------------------ 角色稿 */

    @Override
    public Map<String, Object> rolePrompt(String role) {
        // 角色稿由 BuiltinAgents 承载（agentb_redteam_*），这里返回指向性信息
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("role", role);
        out.put("agent_tool", "agentb_" + (role.startsWith("redteam-") ? role : "redteam-" + role));
        out.put("note", "角色稿由内置 agent（agentb_redteam_*）承载：可在 设置 → AI 助手 → 能力 → 内置 agent 查看/编辑，"
                + "恢复默认用 redteam_role_prompt_reset。");
        return out;
    }

    @Override
    public List<Map<String, Object>> roles() {
        List<Map<String, Object>> out = new ArrayList<>();
        String[][] roles = {
            {"commander", "规划/复盘/核对（不下场）"},
            {"recon", "信息收集：收全资产，不碰漏洞"},
            {"assess", "资产梳理：逐条评估易打性"},
            {"vuln-scan", "漏洞发现：先查库再打 Nday/未授权"},
            {"exploit", "漏洞利用：拿入口、建隧道、计分"},
            {"internal", "内网渗透：走隧道横向（叶子节点）"},
        };
        for (String[] r : roles) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", r[0]);
            m.put("title", r[1]);
            m.put("agent_tool", "agentb_redteam-" + r[0]);
            out.add(m);
        }
        return out;
    }

    @Override
    public Map<String, Object> rolePromptReset(String role) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", true);
        out.put("note", "角色稿重置在 设置 → AI 助手 → 能力 → 内置 agent 里操作（选中角色 → 恢复默认）。"
                + (role == null ? "（全部）" : role));
        return out;
    }

    /* ------------------------------------------------------------------ 证据账本 */

    @Override
    public EvidenceLedger.Outcome evidenceRecord(String engagementId, EvidenceLedger.Record record) {
        EvidenceLedger.Outcome validated = EvidenceLedger.validate(record);
        if (!validated.ok) {
            return validated;
        }
        try {
            String eid = boundOrDirect(engagementId);
            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT ev_id FROM evidence WHERE ev_id = ?",
                    new String[]{validated.evId});
            boolean exists = c.moveToFirst();
            c.close();
            if (exists) {
                return EvidenceLedger.Outcome.ok(validated.evId, true);
            }
            db.execSQL("INSERT INTO evidence (ev_id, confidence, authority, operation, parameters, "
                    + "result, raw_ref, limitations, supporting_ev_ids, recorded_by, recorded_at, "
                    + "source_agent, engagement_id) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{validated.evId, record.confidence, record.authority,
                            record.operation, record.parameters, record.result, record.rawRef,
                            record.limitations.toString(), record.supportingEvIds.toString(),
                            record.recordedBy, now(), record.sourceAgent, engagementId});
            return EvidenceLedger.Outcome.ok(validated.evId, false);
        } catch (Exception e) {
            return EvidenceLedger.Outcome.fail(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    @Override
    public Map<String, Object> evidenceUpgrade(String engagementId, String claimedEvId,
            String verifiedBy, String verifiedResult) {
        String validationError = com.tom.rv2ide.ai.tool.redteam.EvidenceLedger.validateUpgrade(
                confidenceOf(engagementId, claimedEvId), verifiedResult);
        if (validationError != null) {
            return failMap(validationError);
        }
        try {
            String eid = boundOrDirect(engagementId);
            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT operation, parameters, confidence, authority FROM evidence "
                    + "WHERE ev_id = ?", new String[]{claimedEvId});
            if (!c.moveToFirst()) {
                c.close();
                return failMap("证据不存在：" + claimedEvId);
            }
            String operation = c.getString(0);
            String parameters = c.getString(1);
            String authority = c.getString(3);
            c.close();
            // 记一条 observed 的新证据 + 写验证关联
            EvidenceLedger.Record obs = new EvidenceLedger.Record();
            obs.operation = operation;
            obs.parameters = parameters;
            obs.result = verifiedResult;
            obs.confidence = "observed";
            // 升级后的记录必须使用「可采信」的权威来源：原 authority 常是
            // subagent-report，而 EvidenceLedger 明确拒绝 observed + subagent-report
            // （子代理回报只有核对后才能升级）。核实动作本身来自工具/库查询。
            obs.authority = "tool-output";
            obs.recordedBy = verifiedBy;
            obs.engagementId = engagementId;
            EvidenceLedger.Outcome recorded = evidenceRecord(engagementId, obs);
            if (!recorded.ok) {
                return failMap(recorded.error);
            }
            // delete+insert 代替 INSERT OR REPLACE（Android execSQL 对冲突子句
            // 语句的分类 bug，见 upsert KDoc）
            db.execSQL("DELETE FROM evidence_verification WHERE claim_id = ?",
                    new Object[]{claimedEvId});
            db.execSQL("INSERT INTO evidence_verification (claim_id, observation_id) "
                    + "VALUES (?,?)", new Object[]{claimedEvId, recorded.evId});
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("claim_id", claimedEvId);
            out.put("observation_id", recorded.evId);
            out.put("note", "claimed 已升级为 observed（关联 " + recorded.evId + "）");
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    private String confidenceOf(String engagementId, String evId) {
        try {
            String eid = boundOrDirect(engagementId);
            SQLiteDatabase db = engagementDb(eid);
            Cursor c = db.rawQuery("SELECT confidence FROM evidence WHERE ev_id = ?",
                    new String[]{evId});
            String conf = c.moveToFirst() ? c.getString(0) : null;
            c.close();
            return conf;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public Map<String, Object> unverifiedCount(String engagementId) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", true);
            out.put("claimed", queryLong(db, "SELECT COUNT(*) FROM evidence WHERE confidence = 'claimed'"));
            out.put("inferred", queryLong(db, "SELECT COUNT(*) FROM evidence WHERE confidence = 'inferred'"));
            out.put("verified_links", queryLong(db, "SELECT COUNT(*) FROM evidence_verification"));
            return out;
        } catch (Exception e) {
            return fail(e);
        }
    }

    @Override
    public Map<String, Object> unknownRecord(String engagementId, String question,
            String severity, String domain, String recordedBy) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            String unkId = "unk-" + EvidenceLedger.sha256Hex(question).substring(0, 12);
            // delete+insert 代替 INSERT OR REPLACE（同 upsert KDoc 的 framework bug）
            db.execSQL("DELETE FROM residual_unknown WHERE unk_id = ?",
                    new Object[]{unkId});
            db.execSQL("INSERT INTO residual_unknown (unk_id, question, status, severity, "
                    + "domain, recorded_by, recorded_at, engagement_id) VALUES (?,?,?,?,?,?,?,?)",
                    new Object[]{unkId, question, "open", severity, domain, recordedBy, now(),
                            engagementId});
            return withUnkId(unkId);
        } catch (Exception e) {
            return fail(e);
        }
    }

    private static Map<String, Object> withUnkId(String unkId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", true);
        m.put("unk_id", unkId);
        return m;
    }

    @Override
    public Map<String, Object> unknownResolve(String engagementId, String unkId, String resolution) {
        try {
            String eid = boundOrDirect(engagementId);
            if (eid == null) {
                return failMap("当前会话未绑定靶标：先调 redteam_engagement_open 开靶，"
                        + "或 redteam_session_bind 绑已有靶标。");
            }
            SQLiteDatabase db = engagementDb(eid);
            db.execSQL("UPDATE residual_unknown SET status = 'resolved', resolution = ?, resolved_at = ? "
                    + "WHERE unk_id = ?", new Object[]{resolution, now(), unkId});
            return okMap("unknownResolved");
        } catch (Exception e) {
            return fail(e);
        }
    }
}
