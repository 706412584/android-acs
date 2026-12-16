/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; skill-availability analysis originally from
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * preflight 的纯 Java 判定核心：从技能正文提取必需 env、引用的命令、未填占位符。
 * 移植自 dsh-purge {@code skill-availability.js} 的思路，判定与执行解耦：
 * 本类只读文本、产出"缺什么"，工具层（app 层）负责用 shell 后端实测 which。
 *
 * <p><b>提取规则（对齐原版启发式）</b>：
 * <ul>
 *   <li>必需 env：{@code $FOFA_KEY} / {@code os.environ['X']} / {@code ${X:?}} /
 *       {@code process.env.X}（无默认值的才算"必需"——正文的启发式不追踪默认值，
 *       由调用方按 env 名问 config）；</li>
 *   <li>本机命令：行首或管道后的可执行名，对照内置工具目录归类可用性；</li>
 *   <li>未填占位符：{@code <你的VPS_IP>} 这类中文提示形态。</li>
 * </ul>
 */
public final class RedteamPreflightAnalyzer {

    /** 本机工具目录：15 项（对齐原版 platform-config.js 的内置清单）。 */
    public static final Map<String, String> TOOL_CATALOG;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("nmap", "pkg install nmap（Termux 可装）");
        m.put("masscan", "Android 不可用（需 raw socket）——用 nmap -T4 降级");
        m.put("nuclei", "GitHub releases 下载 linux_arm64 版放 PATH");
        m.put("fscan", "无官方 aarch64 包——python3 socket 扫描降级");
        m.put("gogo", "无官方 aarch64 包——降级同 fscan");
        m.put("suo5", "无 aarch64 包——Neo-ReGeorg 类 python 隧道降级");
        m.put("frpc", "GitHub releases 下载 linux_arm64 frp 包");
        m.put("frps", "VPS 侧运行（本机只需 frpc）");
        m.put("chisel", "GitHub releases 下载 linux_arm64 版");
        m.put("ffuf", "无官方 aarch64——python3 目录枚举降级");
        m.put("httpx", "python3 -m pip install httpx（注意不是 Go 版）");
        m.put("dnsx", "无官方 aarch64——python3 dnspython 降级");
        m.put("subfinder", "无官方 aarch64——crt.sh/被动 DNS 降级");
        m.put("ksubdomain", "无 aarch64——降级同 dnsx");
        m.put("impacket", "pip install impacket（纯 python，可装）");
        TOOL_CATALOG = Collections.unmodifiableMap(m);
    }

    /** preflight 判定结果。 */
    public static final class Result {
        /** 必需的环境变量名（来自正文提取）。 */
        public final List<String> requiredEnv;
        /** 正文引用的本机命令（去重，按出现顺序）。 */
        public final List<String> referencedTools;
        /** 未填的占位符（如 {@code <你的VPS_IP>}）。 */
        public final List<String> unfilledPlaceholders;
        /** 内置目录里"已知不可用"的工具（key=工具名，value=降级说明）。 */
        public final Map<String, String> knownUnavailable;
        /** 已填的环境 key。 */
        public final List<String> providedEnv;

        Result(List<String> requiredEnv, List<String> referencedTools,
                List<String> unfilledPlaceholders, Map<String, String> knownUnavailable,
                List<String> providedEnv) {
            this.requiredEnv = requiredEnv;
            this.referencedTools = referencedTools;
            this.unfilledPlaceholders = unfilledPlaceholders;
            this.knownUnavailable = knownUnavailable;
            this.providedEnv = providedEnv;
        }

        /** 可用性一句话：是否有阻塞项。 */
        public boolean ready() {
            return unfilledPlaceholders.isEmpty() && missingEnv().isEmpty();
        }

        /** 缺的 env = 必需 − 已填。 */
        public List<String> missingEnv() {
            List<String> missing = new ArrayList<>();
            for (String env : requiredEnv) {
                if (!providedEnv.contains(env)) {
                    missing.add(env);
                }
            }
            return missing;
        }
    }

    private static final Pattern ENV_SHELL = Pattern.compile("\\$\\{?([A-Z][A-Z0-9_]{2,})\\}?");
    private static final Pattern ENV_PY_BRACKET =
            Pattern.compile("os\\.environ\\[[\"']([A-Z][A-Z0-9_]{2,})[\"']\\]");
    private static final Pattern ENV_PY_GET =
            Pattern.compile("os\\.environ\\.get\\([\"']([A-Z][A-Z0-9_]{2,})[\"']");
    private static final Pattern ENV_JS =
            Pattern.compile("process\\.env\\.([A-Z][A-Z0-9_]{2,})");
    private static final Pattern ENV_TEMPLATE_DEFAULT =
            Pattern.compile("\\$\\{([A-Z][A-Z0-9_]{2,}):-[^}]*\\}"); // 带默认值的不算必需
    private static final Pattern PLACEHOLDER_CN =
            Pattern.compile("<(你的[^>\\s]{1,20}|请[^>\\s]{1,18}|[^>\\s]*(?:IP|KEY|密钥|口令|密码|地址|域名)[^>\\s]{0,14})>");
    private static final Pattern COMMAND_TOKEN = Pattern.compile(
            "(?:^|\\||&&|;|\\$\\(|`)\\s*(nmap|masscan|nuclei|fscan|gogo|suo5|frpc|frps|chisel|ffuf|httpx|dnsx|subfinder|ksubdomain|impacket|redis-cli|mysql|psql|curl|nc|ncat|socat|ssh|python3?|pip3?)\\b");

    /** 逐份技能正文做提取；envProvisioned 是用户已填的 env 名集合。 */
    public static Result analyze(List<String> skillBodies, Set<String> envProvisioned) {
        Set<String> envs = new LinkedHashSet<>();
        Set<String> tools = new LinkedHashSet<>();
        Set<String> placeholders = new LinkedHashSet<>();
        List<String> provided = envProvisioned == null
                ? Collections.<String>emptyList() : new ArrayList<>(envProvisioned);

        for (String body : skillBodies) {
            if (body == null || body.isEmpty()) {
                continue;
            }
            extractEnv(body, envs);
            extractTools(body, tools);
            extractPlaceholders(body, placeholders);
        }

        Map<String, String> unavailable = new LinkedHashMap<>();
        for (String tool : tools) {
            String fix = TOOL_CATALOG.get(tool.toLowerCase(Locale.ROOT));
            if (fix != null && (fix.startsWith("无") || fix.startsWith("Android 不可用"))) {
                unavailable.put(tool, fix);
            }
        }
        return new Result(new ArrayList<>(envs), new ArrayList<>(tools),
                new ArrayList<>(placeholders), unavailable, provided);
    }

    /** shell 后端 which 实测后的可用命令列表合并进结果（工具层调用）。 */
    public static List<String> toolsVerifiedAvailable(Result result, Set<String> whichFound) {
        List<String> out = new ArrayList<>();
        for (String tool : result.referencedTools) {
            if (whichFound.contains(tool.toLowerCase(Locale.ROOT))) {
                out.add(tool);
            }
        }
        return out;
    }

    /** 生成中文修复清单（对齐原版 skill-fixes：每条缺口配修复步骤）。 */
    public static List<String> fixSuggestions(Result result) {
        List<String> out = new ArrayList<>();
        for (String env : result.missingEnv()) {
            out.add("缺环境配置 " + env + "：到 设置 → AI 助手 → 红队演练 → 环境适配 填写"
                    + "（FOFA_KEY 对应 FOFA 会员 key；REDTEAM_VPS_HOST/KEY 对应自建 VPS 的 SSH 地址与私钥）。");
        }
        for (Map.Entry<String, String> e : result.knownUnavailable.entrySet()) {
            out.add("工具 " + e.getKey() + " 本机不可用：" + e.getValue());
        }
        for (String p : result.unfilledPlaceholders) {
            out.add("技能里有未填占位符 " + p + "：开工前把实际值准备好（写进任务书，不要改技能正文）。");
        }
        if (out.isEmpty()) {
            out.add("预检通过：必需配置齐全、引用工具本机可用。");
        }
        return out;
    }

    /* ------------------------------------------------------------------ 提取 */

    static void extractEnv(String body, Set<String> out) {
        Set<String> withDefaults = new LinkedHashSet<>();
        Matcher def = ENV_TEMPLATE_DEFAULT.matcher(body);
        while (def.find()) {
            withDefaults.add(def.group(1));
        }
        for (Pattern p : Arrays.asList(ENV_SHELL, ENV_PY_BRACKET, ENV_PY_GET, ENV_JS)) {
            Matcher m = p.matcher(body);
            while (m.find()) {
                String name = m.group(1);
                // 带默认值（${X:-fallback}）的不算必需——降级路径已内置
                if (!withDefaults.contains(name)) {
                    out.add(name);
                }
            }
        }
    }

    static void extractTools(String body, Set<String> out) {
        Matcher m = COMMAND_TOKEN.matcher(body);
        while (m.find()) {
            out.add(m.group(1).toLowerCase(Locale.ROOT));
        }
    }

    static void extractPlaceholders(String body, Set<String> out) {
        Matcher m = PLACEHOLDER_CN.matcher(body);
        while (m.find()) {
            out.add(m.group());
        }
    }

    private RedteamPreflightAnalyzer() {}
}
