/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool;

import com.tom.rv2ide.ai.tool.redteam.RedteamSlotRegistry;

/**
 * 红队槽门端口：{@link RedteamSlotRegistry} 的 ToolContext 注入面。
 * 实现方（app 层）持有一个进程级单例，包装成端口注入。
 */
public interface RedteamSlotPort {

    /** 查询靶标槽位状态。 */
    RedteamSlotRegistry.Status status(String engagementId);

    /** 占槽（幂等 per holder）。 */
    RedteamSlotRegistry.AcquireResult acquire(
            String engagementId, String conversationId, String agentName);

    /** 释放槽（子 agent 结束时）。 */
    void release(String engagementId, String conversationId, String agentName);
}
