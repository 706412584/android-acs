/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool;

import com.tom.rv2ide.ai.tool.redteam.RedteamStore;

/**
 * 红队事实库端口：{@link RedteamStore} 的 app 层桥接。
 *
 * <p><b>为什么要再包一层而不是直接放 RedteamStore</b>：端口接口（XxxPort）是
 * {@code ToolContext} 的注入约定（u2Proxy/signing 同款）。RedteamStore 接口在
 * {@code com.tom.rv2ide.ai.tool.redteam} 包、方法词汇是业务 op；端口保持同名
 * 转发即可，但独立存在让「未注入时的报错文案」有统一去处（getRedteamStore()
 * 为 null → 工具报"红队库未接入"）。
 */
public interface RedteamStorePort extends RedteamStore {
}
