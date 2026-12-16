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

package com.tom.rv2ide.ai.tool.redteam;

import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.RedteamConfigPort;
import com.tom.rv2ide.ai.tool.RedteamStorePort;
import com.tom.rv2ide.ai.tool.RedteamSlotPort;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import org.json.JSONObject;

/**
 * 红队工具的共用骨架：<b>前置授权门</b> + 端口空判 + store 调用的统一包装。
 *
 * <p><b>授权门为什么在 execute 开头而不是注册层</b>：注册层只决定"工具在不在工具表里"，
 * 模型仍可能拿到声明；授权是运行时状态（用户在设置里随时可撤），必须在每次执行时判定。
 * 未授权的文案直接指向设置页，让模型能引导用户完成授权，而不是只说"被拒了"。
 */
public abstract class RedteamBaseTool extends BaseTool {

    /** 未接入端口时的统一文案。 */
    static final String NOT_CONNECTED = "红队库未接入（当前会话不是红队演练运行，或实现层未装配）。";

    /** 未授权时的统一文案（指向设置页，模型可据此引导用户）。 */
    static final String UNAUTHORIZED =
            "红队演练未授权：请先在 设置 → AI 助手 → 红队演练 中阅读合规声明并确认授权，"
                    + "且确认你的目标属于自建或已授权环境。授权完成后重试。";

    /** execute 的模板方法：授权门 → 端口检查 → 业务执行。 */
    @Override
    public final ToolResult execute(JSONObject input, ToolContext context) {
        RedteamConfigPort config = context.getRedteamConfig();
        if (config == null || !config.isAuthorized()) {
            return error(UNAUTHORIZED);
        }
        RedteamStorePort store = context.getRedteamStore();
        RedteamSlotPort slot = context.getRedteamSlot();
        if (requiresStore() && store == null) {
            return error(NOT_CONNECTED);
        }
        try {
            return doExecute(input == null ? new JSONObject() : input, context, store, slot, config);
        } catch (Exception e) {
            // 工具契约：不得抛异常表达失败
            return error("执行失败：" + e.getMessage());
        }
    }

    /** 是否需要事实库端口（slot/config-only 的工具覆写为 false）。 */
    protected boolean requiresStore() {
        return true;
    }

    /** 业务执行：端口已就绪、授权已通过。 */
    protected abstract ToolResult doExecute(
            JSONObject input,
            ToolContext context,
            RedteamStorePort store,
            RedteamSlotPort slot,
            RedteamConfigPort config);

    /** 把 store 返回的 Map 包装成 ToolResult（实例上下文——错误文案带工具名）。 */
    protected ToolResult mapResult(java.util.Map<String, Object> map) {
        if (map == null) {
            return error("存储层返回空结果");
        }
        Object ok = map.get("ok");
        if (ok != null && Boolean.FALSE.equals(ok)) {
            Object err = map.get("error");
            return error(err == null ? "执行失败" : String.valueOf(err));
        }
        return ok(new JSONObject(map).toString());
    }

    /** 把 store 返回的 List 包装成 ToolResult。 */
    protected ToolResult listResult(java.util.List<java.util.Map<String, Object>> list) {
        if (list == null) {
            return error("存储层返回空结果");
        }
        org.json.JSONArray arr = new org.json.JSONArray();
        for (java.util.Map<String, Object> item : list) {
            arr.put(new JSONObject(item));
        }
        return ok(arr.toString());
    }

    /**
     * 把输入参数转成 Map（store 接口形态）。
     *
     * <p><b>为什么不用 {@code JSONObject.toMap()}</b>：该方法只在 JVM 的 org.json 上存在，
     * Android 平台版没有——实机 NoSuchMethodError（JVM 测试全绿、设备首调即炸）。
     * 手写遍历是两端都安全的写法；值里的嵌套 JSONObject/JSONArray 原样传递
     * （store 实现按 Object 读，mapResult 回包走 {@code new JSONObject(map)} 的 wrap 路径）。
     */
    public static java.util.Map<String, Object> toArgMap(JSONObject input) {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        if (input == null) {
            return out;
        }
        for (String key : input.keySet()) {
            out.put(key, input.opt(key));
        }
        return out;
    }

    /** 取必填字符串参数；缺失返回 null（调用方报错）。 */
    protected static String requireString(JSONObject input, String key, StringBuilder err) {
        String value = input.optString(key, "").trim();
        if (value.isEmpty()) {
            err.append("缺少必填参数 ").append(key).append("。");
            return null;
        }
        return value;
    }
}
