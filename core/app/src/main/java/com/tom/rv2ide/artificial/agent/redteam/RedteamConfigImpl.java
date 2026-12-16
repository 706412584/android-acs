/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.artificial.agent.redteam;

import android.content.Context;
import android.content.SharedPreferences;
import com.tom.rv2ide.ai.tool.RedteamConfigPort;
import com.tom.rv2ide.ai.tool.redteam.RedteamSlotRegistry;

/**
 * 红队会话配置（SharedPreferences {@code redteam_config}）。
 *
 * <p><b>授权门</b>：{@code authorized} 只能由设置页（T4.1）显式写入——
 * 工具层与提示词都无法置位它。授权记录写审核痕迹（时间戳 + 授权说明），
 * 与「高权限隔离与过程可追溯」的产品决定一致。
 */
public final class RedteamConfigImpl implements RedteamConfigPort {

    public static final String PREFS_NAME = "redteam_config";
    private static final String KEY_AUTHORIZED = "authorized";
    private static final String KEY_AUTHORIZED_AT = "authorized_at";
    private static final String KEY_MAX_AGENTS = "max_agents";

    private final SharedPreferences prefs;

    public RedteamConfigImpl(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** 授权状态；true 只能由 {@link #grantAuthorization(String)} 写入。 */
    @Override
    public boolean isAuthorized() {
        return prefs.getBoolean(KEY_AUTHORIZED, false);
    }

    /** 授权时间戳（审核痕迹）。 */
    public String authorizedAt() {
        return prefs.getString(KEY_AUTHORIZED_AT, null);
    }

    /**
     * 授予授权（仅设置页调用）：记录时间戳。
     *
     * @param confirmationText 用户在授权门确认时看到的声明文本摘要（入审核痕迹）
     */
    public void grantAuthorization(String confirmationText) {
        prefs.edit()
                .putBoolean(KEY_AUTHORIZED, true)
                .putString(KEY_AUTHORIZED_AT, java.time.LocalDateTime.now().toString())
                .putString("authorized_confirmation",
                        confirmationText == null ? "" : confirmationText)
                .apply();
    }

    /** 撤销授权（设置页可随时撤——授权是运行时状态）。 */
    public void revokeAuthorization() {
        prefs.edit().putBoolean(KEY_AUTHORIZED, false).apply();
    }

    @Override
    public String authorizationNote(String conversationId) {
        // 授权依据按靶标存（openEngagement 的 authorization 字段），这里返回全局说明
        return prefs.getString("authorized_confirmation", null);
    }

    @Override
    public String envValue(String key) {
        if (key == null || key.isEmpty()) {
            return null;
        }
        return prefs.getString("env_" + key, null);
    }

    /** 写环境配置（设置页环境适配调用）。 */
    public void setEnvValue(String key, String value) {
        prefs.edit().putString("env_" + key, value).apply();
    }

    @Override
    public int maxAgents() {
        int v = prefs.getInt(KEY_MAX_AGENTS, RedteamSlotRegistry.DEFAULT_MAX_AGENTS);
        return Math.max(1, Math.min(v, RedteamSlotRegistry.MAX_AGENTS_LIMIT));
    }

    public void setMaxAgents(int maxAgents) {
        prefs.edit().putInt(KEY_MAX_AGENTS,
                Math.max(1, Math.min(maxAgents, RedteamSlotRegistry.MAX_AGENTS_LIMIT))).apply();
    }
}
