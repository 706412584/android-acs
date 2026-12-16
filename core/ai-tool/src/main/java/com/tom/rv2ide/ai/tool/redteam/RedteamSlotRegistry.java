/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; slot gate originally from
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 红队并发槽门：同一靶标最多 N 个执行智能体（默认 3，可配上限 10）。
 * 移植自 dsh-purge {@code redteam_agent_slot} 的 status/acquire/release 语义。
 *
 * <p><b>为什么是 synchronized + 分桶而不是信号量</b>：与 {@code RunApprovedRuleStore}
 * 同一风格——状态要按（靶标 × 会话）分桶、要能查询（status 给模型看名额）、
 * 要在子 agent 结束时按名字自动释放，Semaphore 表达不了这些。
 *
 * <p><b>会话隔离</b>：acquire 以（engagementId, conversationId, agentName）为键——
 * 同一个子 agent 重复 acquire 幂等（返回已占的槽），不会自己把自己顶掉；
 * 跨会话不互斥计数（槽是"每靶标最多 N 个执行者"，不是"每会话最多 N 个"）。
 */
public final class RedteamSlotRegistry {

    /** 默认每靶标并发上限。 */
    public static final int DEFAULT_MAX_AGENTS = 3;
    /** 可配置的最大上限。 */
    public static final int MAX_AGENTS_LIMIT = 10;

    private final Map<String, Map<String, Long>> slotsByEngagement = new HashMap<>();
    private int maxAgents = DEFAULT_MAX_AGENTS;

    /** 槽位状态（给 status 查询用）。 */
    public static final class Status {
        public final String engagementId;
        public final int maxAgents;
        public final int used;
        public final List<String> holders;

        Status(String engagementId, int maxAgents, int used, List<String> holders) {
            this.engagementId = engagementId;
            this.maxAgents = maxAgents;
            this.used = used;
            this.holders = Collections.unmodifiableList(holders);
        }

        public boolean full() {
            return used >= maxAgents;
        }
    }

    /** acquire 的结果。 */
    public static final class AcquireResult {
        public final boolean acquired;
        public final boolean alreadyHeld;
        public final String message;

        AcquireResult(boolean acquired, boolean alreadyHeld, String message) {
            this.acquired = acquired;
            this.alreadyHeld = alreadyHeld;
            this.message = message;
        }
    }

    /**
     * 设置每靶标并发上限（钳制到 1..{@link #MAX_AGENTS_LIMIT}，与原版 settings.js 一致）。
     * 收紧不影响已占用的槽——超出的槽在 release 之前保持占用（不强制踢人）。
     */
    public synchronized void setMaxAgents(int maxAgents) {
        this.maxAgents = Math.max(1, Math.min(maxAgents, MAX_AGENTS_LIMIT));
    }

    public synchronized int getMaxAgents() {
        return maxAgents;
    }

    /**
     * 查询槽位状态。调用方（模型）派活前先看名额，满了就等现有智能体回报，不硬塞。
     */
    public synchronized Status status(String engagementId) {
        Map<String, Long> holders = slotsByEngagement.get(nullSafe(engagementId));
        List<String> names = holders == null
                ? new ArrayList<>() : new ArrayList<>(holders.keySet());
        return new Status(engagementId, maxAgents, names.size(), names);
    }

    /**
     * 占一个槽。同一（engagement, conversation, agent）重复调用幂等。
     * 被拒就是满了——<b>调用方不要重试硬塞</b>，等现有智能体回报（原版 persona 硬约束）。
     */
    public synchronized AcquireResult acquire(String engagementId, String conversationId, String agentName) {
        String eid = nullSafe(engagementId);
        String holderKey = holderKey(conversationId, agentName);
        Map<String, Long> holders = slotsByEngagement.computeIfAbsent(eid, k -> new HashMap<>());
        if (holders.containsKey(holderKey)) {
            // 幂等：刷新租约时间即可
            holders.put(holderKey, System.currentTimeMillis());
            return new AcquireResult(true, true, "该智能体已持有槽位，无需重复占位。");
        }
        if (holders.size() >= maxAgents) {
            return new AcquireResult(false, false,
                    "靶标 " + engagementId + " 的执行智能体已满（" + holders.size() + "/" + maxAgents
                            + "）。不要重试硬塞，等现有智能体回报后再派。");
        }
        holders.put(holderKey, System.currentTimeMillis());
        return new AcquireResult(true, false, null);
    }

    /**
     * 释放槽（子 agent 结束时调用）。不存在时静默成功——释放幂等，
     * 让调用方不必区分"正常结束"与"已被清理"。
     */
    public synchronized void release(String engagementId, String conversationId, String agentName) {
        Map<String, Long> holders = slotsByEngagement.get(nullSafe(engagementId));
        if (holders != null) {
            holders.remove(holderKey(conversationId, agentName));
            if (holders.isEmpty()) {
                slotsByEngagement.remove(nullSafe(engagementId));
            }
        }
    }

    /** 子 agent 结束时按会话清槽（不知道名字时的兜底：清掉该会话占用的所有槽）。 */
    public synchronized int releaseConversation(String conversationId) {
        int removed = 0;
        List<String> emptyEngagements = new ArrayList<>();
        for (Map.Entry<String, Map<String, Long>> e : slotsByEngagement.entrySet()) {
            List<String> drop = new ArrayList<>();
            for (String holderKey : e.getValue().keySet()) {
                if (holderKey.startsWith(conversationId + "\u0000")) {
                    drop.add(holderKey);
                }
            }
            for (String key : drop) {
                e.getValue().remove(key);
                removed++;
            }
            if (e.getValue().isEmpty()) {
                emptyEngagements.add(e.getKey());
            }
        }
        for (String eid : emptyEngagements) {
            slotsByEngagement.remove(eid);
        }
        return removed;
    }

    /** 清空整个注册表（靶标关闭时）。 */
    public synchronized void clear() {
        slotsByEngagement.clear();
    }

    private static String holderKey(String conversationId, String agentName) {
        return nullSafe(conversationId) + "\u0000" + nullSafe(agentName);
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
