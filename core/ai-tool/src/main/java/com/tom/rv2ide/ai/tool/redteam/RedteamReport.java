/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; report replay originally from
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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报告复现工具（纯函数，移植自 dsh-purge {@code lib/redteam/report-replay.js}）。
 *
 * <p>目标：让报告里<b>每一条得分</b>都有"可照做"的复现入口，而不是只有一句
 * "没有原始请求记录"。数据都在库里（攻击步骤的 tool、目标 URL、证据文本），
 * 这里把它整理成能重放的报文与终端能直接跑的命令。
 *
 * <p>两条底线：
 * <ul>
 *   <li><b>合成的东西必须标注来源</b>（synthesized 标记）——推断出来的请求与真实抓包
 *       在可信度上不是一回事，报告里要能一眼分辨，不能让验收人把推断当实证。</li>
 *   <li>合成只在"信息足够"时做：有 URL 或有明确的 curl 命令才合成，
 *       否则宁可留空并给补录指引，不编造。</li>
 * </ul>
 */
public final class RedteamReport {

    /* ------------------------------------------------------------------ target 解析 */

    /**
     * 从 target 里解析出 scheme/host/port/path，用于补全合成请求。
     *
     * <p>必须显式处理 IPv6 的方括号写法：{@code http://[2001:db8::1]:8080/x} 里
     * "IPv6 地址内部的冒号"与"端口分隔冒号"混在一起，用一条正则一起抓会错位
     * （原版实测把 host 解析成 {@code 2001:db8:}、path 变成 {@code :8080/x}，
     * 合成出来的报文首行成了 {@code GET :8080/x HTTP/1.1}）。
     * 所以分两步：先按方括号取 authority，再按"最后一个冒号"剥端口。
     */
    public static Target parseTarget(String target) {
        String t = trim(target);
        if (t.isEmpty()) {
            return null;
        }
        Matcher url = URL_FULL.matcher(t);
        if (url.find()) {
            String scheme = url.group(1).toLowerCase(Locale.ROOT);
            String authority = url.group(2);
            String path = url.group(3) != null && !url.group(3).isEmpty() ? url.group(3) : "/";
            Matcher bracket = BRACKET_AUTH.matcher(authority);
            if (bracket.matches()) {
                Integer port = bracket.group(2) == null
                        ? ("https".equals(scheme) ? 443 : 80) : Integer.valueOf(bracket.group(2));
                return new Target(scheme, bracket.group(1), port, path, authority, true);
            }
            Matcher pm = TAIL_PORT.matcher(authority);
            String host = pm.find()
                    ? authority.substring(0, authority.length() - pm.group().length()) : authority;
            Matcher pm2 = TAIL_PORT.matcher(authority);
            int port = pm2.find()
                    ? Integer.parseInt(pm2.group(1))
                    : ("https".equals(scheme) ? 443 : 80);
            return new Target(scheme, host, port, path, authority, false);
        }
        Matcher bracket = BRACKET_AUTH.matcher(t);
        if (bracket.matches()) {
            return new Target(null, bracket.group(1),
                    bracket.group(2) == null ? null : Integer.valueOf(bracket.group(2)),
                    null, t, true);
        }
        Matcher bare = BARE_HOST.matcher(t);
        if (bare.matches()) {
            return new Target(null, bare.group(1),
                    bare.group(2) == null ? null : Integer.valueOf(bare.group(2)),
                    null, t, false);
        }
        Matcher head = HEAD_TOKEN.matcher(t);
        if (!head.find()) {
            return null;
        }
        return new Target(null, head.group(1), null, null, t, false);
    }

    /** 解析结果。 */
    public static final class Target {
        public final String scheme;
        public final String host;
        public final Integer port;
        public final String path;
        public final String authority;
        public final boolean ipv6;

        Target(String scheme, String host, Integer port, String path, String authority, boolean ipv6) {
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.path = path;
            this.authority = authority;
            this.ipv6 = ipv6;
        }
    }

    private static final Pattern URL_FULL = Pattern.compile(
            "^([a-z][a-z0-9+.-]*)://([^/?#\\s]+)([^?#\\s]*)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRACKET_AUTH = Pattern.compile("^\\[([^\\]]+)\\](?::(\\d{1,5}))?$");
    private static final Pattern BARE_HOST = Pattern.compile("^([^\\s/?#:]+)(?::(\\d{1,5}))?$");
    private static final Pattern HEAD_TOKEN = Pattern.compile("^([^\\s/?#]+)");
    private static final Pattern TAIL_PORT = Pattern.compile(":(\\d{1,5})$");

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    /* ------------------------------------------------------------------ 命令识别 */

    /** 这条命令看起来是什么工具（决定能不能直接当复现命令用）。 */
    public static String commandKind(String tool) {
        String t = trim(tool);
        if (t.isEmpty()) {
            return null;
        }
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.startsWith("curl ") || lower.equals("curl")) {
            return "curl";
        }
        if (lower.matches("^http(ie| x)?\\b.*") || lower.startsWith("http ")) {
            return "httpie";
        }
        if (lower.matches("^(nuclei|ffuf|feroxbuster|gobuster|dirsearch|sqlmap|hydra|nmap|masscan|fscan|gogo)\\b.*")) {
            return "scanner";
        }
        if (lower.startsWith("msfconsole") || lower.startsWith("use ") || lower.startsWith("set ")) {
            return "msf";
        }
        if (lower.matches("^(python|python3|java|go run|node)\\b.*")) {
            return "script";
        }
        return "other";
    }

    /* ------------------------------------------------------------------ curl 解析 */

    private static final Pattern CURL_URL = Pattern.compile("(https?://[^\\s'\"]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CURL_METHOD = Pattern.compile("(?:-X|--request)\\s+([A-Z]+)");
    private static final Pattern CURL_DATA = Pattern.compile(
            "(?:-d|--data(?:-raw|-binary|-urlencode)?)\\s+(?:'([^']*)'|\"([^\"]*)\"|(\\S+))");
    private static final Pattern CURL_HEADER = Pattern.compile("(?:-H|--header)\\s+(?:'([^']*)'|\"([^\"]*)\")");
    private static final Pattern CURL_COOKIE = Pattern.compile(
            "(?:-b|--cookie)\\s+(?:'([^']*)'|\"([^\"]*)\"|(\\S+))");

    /**
     * 从一条 curl 命令里抽出 URL 与方法（用于补一份可重放的 HTTP 报文）。
     * 只做保守解析：抽不出就返回 null，不猜。
     */
    public static Curl parseCurl(String tool) {
        String t = trim(tool);
        if (t.isEmpty() || !t.toLowerCase(Locale.ROOT).startsWith("curl")) {
            return null;
        }
        Matcher urlM = CURL_URL.matcher(t);
        if (!urlM.find()) {
            return null;
        }
        Matcher methodM = CURL_METHOD.matcher(t);
        Matcher dataM = CURL_DATA.matcher(t);
        List<String> headers = new ArrayList<>();
        Matcher headerM = CURL_HEADER.matcher(t);
        while (headerM.find()) {
            String h = headerM.group(1) != null ? headerM.group(1) : headerM.group(2);
            if (h != null && h.contains(":")) {
                headers.add(h);
            }
        }
        Matcher cookieM = CURL_COOKIE.matcher(t);
        String cookie = null;
        if (cookieM.find()) {
            cookie = cookieM.group(1) != null ? cookieM.group(1)
                    : (cookieM.group(2) != null ? cookieM.group(2) : cookieM.group(3));
        }
        String data = dataM.find()
                ? (dataM.group(1) != null ? dataM.group(1)
                        : (dataM.group(2) != null ? dataM.group(2) : dataM.group(3)))
                : null;
        String method = methodM.find() ? methodM.group(1).toUpperCase(Locale.ROOT)
                : (data == null ? "GET" : "POST");
        boolean insecure = Pattern.compile("(^|\\s)-k(\\s|$)|--insecure").matcher(t).find();
        boolean follow = Pattern.compile("(^|\\s)-L(\\s|$)|--location").matcher(t).find();
        return new Curl(urlM.group(1), method, data, headers, cookie, insecure, follow);
    }

    /** curl 解析结果。 */
    public static final class Curl {
        public final String url;
        public final String method;
        public final String data;
        public final List<String> headers;
        public final String cookie;
        public final boolean insecure;
        public final boolean followRedirect;

        Curl(String url, String method, String data, List<String> headers, String cookie,
                boolean insecure, boolean followRedirect) {
            this.url = url;
            this.method = method;
            this.data = data;
            this.headers = headers;
            this.cookie = cookie;
            this.insecure = insecure;
            this.followRedirect = followRedirect;
        }
    }

    /* ------------------------------------------------------------------ 报文与命令合成 */

    /**
     * 合成一条可粘进 Burp Repeater / Yakit 的 HTTP 报文；信息不足时返回 null。
     */
    public static String buildHttpRequest(HttpRequestSpec options) {
        Target target = parseTarget(options.url);
        if (target == null) {
            return null;
        }
        String scheme = options.scheme != null && !options.scheme.isEmpty() ? options.scheme
                : (target.scheme != null ? target.scheme : "http");
        // IPv6 的 Host 头必须带方括号（RFC 3986），否则是非法头
        String hostText = target.ipv6 ? "[" + target.host + "]" : target.host;
        int defaultPort = "https".equals(scheme) ? 443 : 80;
        int port = target.port != null ? target.port : defaultPort;
        String hostHeader = port != defaultPort ? hostText + ":" + port : hostText;
        String path = options.path != null && !options.path.isEmpty()
                ? options.path : (target.path != null ? target.path : "/");
        String method = (options.method != null && !options.method.isEmpty()
                ? options.method
                : (options.data == null || options.data.isEmpty() ? "GET" : "POST"))
                .toUpperCase(Locale.ROOT);
        List<String> lines = new ArrayList<>();
        lines.add(method + " " + path + " HTTP/1.1");
        lines.add("Host: " + hostHeader);
        List<String> headers = new ArrayList<>(options.headers != null ? options.headers : new ArrayList<>());
        if (!hasHeader(headers, "User-Agent")) {
            headers.add("User-Agent: Mozilla/5.0");
        }
        if (!hasHeader(headers, "Accept")) {
            headers.add("Accept: */*");
        }
        if (options.cookie != null && !options.cookie.isEmpty() && !hasHeader(headers, "Cookie")) {
            headers.add("Cookie: " + options.cookie);
        }
        String body = options.data == null ? "" : options.data;
        if (!body.isEmpty() && !hasHeader(headers, "Content-Type")) {
            String ct = body.trim().matches("\\{.*\\}")
                    ? "application/json" : "application/x-www-form-urlencoded";
            headers.add("Content-Type: " + ct);
        }
        if (!body.isEmpty()) {
            headers.add("Content-Length: " + body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        }
        if (!hasHeader(headers, "Connection")) {
            headers.add("Connection: close");
        }
        lines.addAll(headers);
        lines.add("");
        lines.add(body);
        return String.join("\r\n", lines);
    }

    /** 报文合成的输入。 */
    public static final class HttpRequestSpec {
        public String url;
        public String scheme;
        public String method;
        public String path;
        public String data;
        public List<String> headers;
        public String cookie;
    }

    private static boolean hasHeader(List<String> headers, String name) {
        for (String h : headers) {
            if (h.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT) + ":")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 合成一条"可直接在终端跑"的复现命令。
     * 优先用真实的 curl 命令（原样保留，最可信）；否则按 URL/方法拼一条。
     */
    public static String buildCurlCommand(CurlCommandSpec options) {
        String raw = trim(options.tool);
        if ("curl".equals(commandKind(raw))) {
            return raw; // 真实命令原样给出，别改
        }
        Target target = parseTarget(options.url);
        if (target == null) {
            return null;
        }
        String scheme = target.scheme != null ? target.scheme : "http";
        String hostText = target.ipv6 ? "[" + target.host + "]" : target.host;
        int defaultPort = "https".equals(scheme) ? 443 : 80;
        String hostPart = target.port != null && target.port != defaultPort
                ? hostText + ":" + target.port : hostText;
        String path = options.path != null && !options.path.isEmpty()
                ? options.path : (target.path != null ? target.path : "/");
        String url = scheme + "://" + hostPart + path;
        StringBuilder sb = new StringBuilder("curl -i -s");
        if (options.insecure) {
            sb.append(" -k");
        }
        if (options.followRedirect) {
            sb.append(" -L");
        }
        if (options.method != null && !options.method.isEmpty()
                && !"GET".equals(options.method.toUpperCase(Locale.ROOT))) {
            sb.append(" -X ").append(options.method.toUpperCase(Locale.ROOT));
        }
        if (options.cookie != null && !options.cookie.isEmpty()) {
            sb.append(" -b '").append(options.cookie).append("'");
        }
        if (options.data != null && !options.data.isEmpty()) {
            sb.append(" -d '").append(options.data.replace("'", "'\\''")).append("'");
        }
        sb.append(" '").append(url).append("'");
        return sb.toString();
    }

    /** 命令合成的输入。 */
    public static final class CurlCommandSpec {
        public String tool;
        public String url;
        public String method;
        public String path;
        public String data;
        public String cookie;
        public boolean insecure;
        public boolean followRedirect;
    }

    /* ------------------------------------------------------------------ 模板填充 */

    private static final Pattern PLACEHOLDER = Pattern.compile("<[^>\\s]{1,24}>");

    /**
     * 用本条得分已经记录的信息填充动作模板里的占位符。
     *
     * <p>数据库/终端/隧道这类得分项的模板长这样 {@code mysql -h <host> -u <user> ...}，
     * 而这条得分自己就知道 host（target）与账号（挂载的凭据）。把已知部分填进去，
     * 一线拿到报告就能跑；剩下没填的占位符<b>保持原样并如实报告</b>，不猜。
     */
    public static Filled fillTemplate(String template, TemplateValues values) {
        String cmd = template == null ? "" : template;
        List<String> filled = new ArrayList<>();
        TemplateValues v = values == null ? new TemplateValues() : values;
        String[][] table = {
            {"<host>", v.host}, {"<ip>", v.host}, {"<域名>", v.host}, {"<目标IP>", v.host},
            {"<内网IP>", v.host},
            {"<port>", v.port}, {"<端口>", v.port}, {"<listen端口>", v.port},
            {"<user>", v.user}, {"<username>", v.user}, {"<账号>", v.user}, {"<用户名>", v.user},
            {"<u>", v.user},
            {"<pass>", v.pass}, {"<password>", v.pass}, {"<口令>", v.pass}, {"<密钥>", v.pass},
            {"<pwd>", v.pass}, {"<p>", v.pass},
            {"<url>", v.url},
        };
        for (String[] entry : table) {
            String placeholder = entry[0];
            String value = entry[1];
            if (value == null || value.isEmpty()) {
                continue;
            }
            if (cmd.contains(placeholder)) {
                cmd = cmd.replace(placeholder, value);
                filled.add(placeholder + " → " + value);
            }
        }
        List<String> remaining = new ArrayList<>();
        Matcher m = PLACEHOLDER.matcher(cmd);
        while (m.find()) {
            if (!remaining.contains(m.group())) {
                remaining.add(m.group());
            }
        }
        return new Filled(cmd, filled, remaining);
    }

    /** 模板填充结果。 */
    public static final class Filled {
        public final String cmd;
        public final List<String> filled;
        public final List<String> remaining;

        Filled(String cmd, List<String> filled, List<String> remaining) {
            this.cmd = cmd;
            this.filled = filled;
            this.remaining = remaining;
        }
    }

    /** 模板已知的值。 */
    public static final class TemplateValues {
        public String host;
        public String port;
        public String user;
        public String pass;
        public String url;
    }

    private RedteamReport() {}
}
