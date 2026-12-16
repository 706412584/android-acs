/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool;

/**
 * 红队会话配置端口：授权状态与环境配置的读取面。
 *
 * <p>实现方（app 层）包装 SharedPreferences（{@code redteam_config}）：
 * <ul>
 *   <li>{@code isAuthorized()} —— <b>全部 redteam_* 工具的前置授权门</b>。
 *       用户在设置页完成合规声明并显式确认后为 true；false 时所有红队工具拒绝执行。
 *       这是对应 dsh-purge 演练授权门（drill-auth-legal）的 ACS 版。</li>
 *   <li>{@code envValue(key)} —— 环境配置（FOFA_KEY、REDTEAM_VPS_HOST 等），
 *       preflight 与技能用；不存在返回 null（不编造）。</li>
 *   <li>{@code maxAgents()} —— 每靶标并发上限（1..10）。</li>
 * </ul>
 */
public interface RedteamConfigPort {

    /** 用户是否完成演练授权（声明确认）。 */
    boolean isAuthorized();

    /** 当前会话绑定的授权说明（用户填的授权依据；未填返回 null）。 */
    String authorizationNote(String conversationId);

    /** 环境配置值；不存在返回 null。 */
    String envValue(String key);

    /** 每靶标并发上限（1..10；未配置返回默认 3）。 */
    int maxAgents();
}
