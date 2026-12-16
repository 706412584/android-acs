/*
 * This file is part of AndroidCodeStudio.
 * Licensed under GPLv3 or later.
 */

package com.tom.rv2ide.ai.tool.redteam;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/**
 * 报告复放测试：IPv6 方括号解析、curl 解析、报文合成、模板填充（宁缺不编）。
 */
final class RedteamReportTest {

    /* ------------------------------------------------------------------ parseTarget */

    @Test
    void parseTargetIpv6BracketHost() {
        RedteamReport.Target t = RedteamReport.parseTarget("http://[2001:db8::1]:8080/x/y?z=1");
        assertNotNull(t);
        assertTrue(t.ipv6);
        assertEquals("http", t.scheme);
        assertEquals("2001:db8::1", t.host);
        assertEquals(8080, t.port);
        assertEquals("/x/y", t.path);
    }

    @Test
    void parseTargetIpv6DefaultsPort() {
        RedteamReport.Target t = RedteamReport.parseTarget("https://[::1]/");
        assertEquals(443, t.port);
        RedteamReport.Target t2 = RedteamReport.parseTarget("http://[2001:db8::2]");
        assertEquals(80, t2.port);
    }

    @Test
    void parseTargetBareHostPort() {
        RedteamReport.Target t = RedteamReport.parseTarget("10.0.0.5:6379");
        assertEquals("10.0.0.5", t.host);
        assertEquals(6379, t.port);
        assertFalse(t.ipv6);
        assertNull(t.scheme);
    }

    @Test
    void parseTargetNullOnGarbage() {
        assertNull(RedteamReport.parseTarget(null));
        assertNull(RedteamReport.parseTarget(""));
        assertNull(RedteamReport.parseTarget("   "));
    }

    /* ------------------------------------------------------------------ parseCurl */

    @Test
    void parseCurlExtractsAllParts() {
        RedteamReport.Curl c = RedteamReport.parseCurl(
                "curl -i -s -X POST -H 'Content-Type: application/json' "
                        + "-H \"X-Token: abc\" -d '{\"u\":\"a\"}' -b 'sid=1' -k "
                        + "'https://oa.target.com:8443/login'");
        assertNotNull(c);
        assertEquals("https://oa.target.com:8443/login", c.url);
        assertEquals("POST", c.method);
        assertEquals("{\"u\":\"a\"}", c.data);
        assertEquals(2, c.headers.size());
        assertEquals("sid=1", c.cookie);
        assertTrue(c.insecure);
    }

    @Test
    void parseCurlDefaultsMethodByBody() {
        assertEquals("GET", RedteamReport.parseCurl("curl http://h/").method);
        assertEquals("POST", RedteamReport.parseCurl("curl -d a=1 http://h/").method);
        assertNull(RedteamReport.parseCurl("nmap -sV h"));
        assertNull(RedteamReport.parseCurl(null));
    }

    /* ------------------------------------------------------------------ buildHttpRequest */

    @Test
    void httpRequestHasHostHeaderAndDefaults() {
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "http://10.0.0.5:8080/admin";
        spec.data = "a=1";
        String msg = RedteamReport.buildHttpRequest(spec);
        assertNotNull(msg);
        assertTrue(msg.startsWith("POST /admin HTTP/1.1\r\n"));
        assertTrue(msg.contains("Host: 10.0.0.5:8080\r\n"));
        assertTrue(msg.contains("Content-Type: application/x-www-form-urlencoded"));
        assertTrue(msg.contains("Content-Length: 3"));
        assertTrue(msg.contains("Connection: close"));
        assertTrue(msg.endsWith("\r\n\r\na=1"));
    }

    @Test
    void httpRequestIpv6HostHeaderBracketed() {
        // RFC 3986：IPv6 Host 头必须带方括号，否则是非法头
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "http://[2001:db8::1]:8080/";
        String msg = RedteamReport.buildHttpRequest(spec);
        assertTrue(msg.contains("Host: [2001:db8::1]:8080\r\n"));
    }

    @Test
    void httpRequestDefaultPortOmitted() {
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "http://h.example/";
        String msg = RedteamReport.buildHttpRequest(spec);
        assertTrue(msg.contains("Host: h.example\r\n"));
        assertFalse(msg.contains("Host: h.example:80"));
    }

    @Test
    void httpRequestJsonBodyGetsJsonContentType() {
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "http://h/api";
        spec.data = "{\"a\":1}";
        String msg = RedteamReport.buildHttpRequest(spec);
        assertTrue(msg.contains("Content-Type: application/json"));
    }

    @Test
    void httpRequestDoesNotDuplicateProvidedHeaders() {
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "http://h/";
        spec.headers = Arrays.asList("User-Agent: CustomAgent/1.0");
        String msg = RedteamReport.buildHttpRequest(spec);
        assertTrue(msg.contains("User-Agent: CustomAgent/1.0"));
        assertFalse(msg.contains("User-Agent: Mozilla"));
    }

    @Test
    void httpRequestTreatsUnparseableUrlAsBareHost() {
        // 原版行为：认不出的形态只取第一段当 host，其余留给调用方——
        // 合成仍会成功（host="不是"），保证信息不丢；完全空串才返回 null
        RedteamReport.HttpRequestSpec spec = new RedteamReport.HttpRequestSpec();
        spec.url = "不是 URL";
        String msg = RedteamReport.buildHttpRequest(spec);
        assertNotNull(msg);
        assertTrue(msg.contains("Host: 不是"));

        RedteamReport.HttpRequestSpec empty = new RedteamReport.HttpRequestSpec();
        empty.url = "  ";
        assertNull(RedteamReport.buildHttpRequest(empty));
    }

    /* ------------------------------------------------------------------ buildCurlCommand */

    @Test
    void curlCommandKeepsRealCurlVerbatim() {
        String real = "curl -i -s 'http://h:8080/' -d 'a=1'";
        assertEquals(real, RedteamReport.buildCurlCommand(specWithTool(real)));
    }

    @Test
    void curlCommandBuildsFromUrl() {
        RedteamReport.CurlCommandSpec spec = new RedteamReport.CurlCommandSpec();
        spec.url = "http://10.0.0.5:8080/admin";
        spec.method = "post";
        spec.data = "a=1";
        String cmd = RedteamReport.buildCurlCommand(spec);
        assertEquals("curl -i -s -X POST -d 'a=1' 'http://10.0.0.5:8080/admin'", cmd);
    }

    @Test
    void curlCommandNullWithoutInfo() {
        RedteamReport.CurlCommandSpec spec = new RedteamReport.CurlCommandSpec();
        assertNull(RedteamReport.buildCurlCommand(spec), "宁缺不编");
    }

    private static RedteamReport.CurlCommandSpec specWithTool(String tool) {
        RedteamReport.CurlCommandSpec s = new RedteamReport.CurlCommandSpec();
        s.tool = tool;
        return s;
    }

    /* ------------------------------------------------------------------ fillTemplate */

    @Test
    void fillTemplateFillsKnownAndReportsRemaining() {
        RedteamReport.TemplateValues v = new RedteamReport.TemplateValues();
        v.host = "10.0.0.5";
        v.user = "root";
        RedteamReport.Filled f = RedteamReport.fillTemplate(
                "mysql -h <host> -u <user> -p -e \"select user()\"", v);
        assertEquals("mysql -h 10.0.0.5 -u root -p -e \"select user()\"", f.cmd);
        assertEquals(2, f.filled.size());
        // 没给的值保持原样，如实报告
        assertTrue(f.remaining.isEmpty());
    }

    @Test
    void fillTemplateKeepsUnknownPlaceholders() {
        RedteamReport.TemplateValues v = new RedteamReport.TemplateValues();
        v.host = "10.0.0.5";
        RedteamReport.Filled f = RedteamReport.fillTemplate(
                "curl --socks5-hostname 127.0.0.1:<端口> http://<内网IP>/", v);
        assertEquals("curl --socks5-hostname 127.0.0.1:<端口> http://10.0.0.5/", f.cmd);
        assertEquals(1, f.remaining.size());
        assertEquals("<端口>", f.remaining.get(0));
    }

    /* ------------------------------------------------------------------ commandKind */

    @Test
    void commandKindClassification() {
        assertEquals("curl", RedteamReport.commandKind("curl -i http://h/"));
        assertEquals("scanner", RedteamReport.commandKind("nmap -sV 10.0.0.1"));
        assertEquals("scanner", RedteamReport.commandKind("fscan -h 10.0.0.0/24"));
        assertEquals("script", RedteamReport.commandKind("python3 exploit.py"));
        assertEquals("other", RedteamReport.commandKind("whoami"));
        assertNull(RedteamReport.commandKind(null));
    }
}
