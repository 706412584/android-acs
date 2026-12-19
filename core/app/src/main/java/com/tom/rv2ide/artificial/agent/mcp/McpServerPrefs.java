/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent.mcp;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.SecureRandom;
import java.util.Locale;

/**
 * 对外 MCP server 的本地偏好。
 *
 * <p>独立于 AI 工具偏好的 {@code ai_agent_tools}：这里描述的是「入站」服务
 * （端口 / 令牌 / 是否开局域网），与模型工具开关无关。
 *
 * <p><b>默认值</b>：关闭、仅 {@code 127.0.0.1}、端口 8765。令牌首次需要时自动生成并落盘，
 * 避免用户看到空令牌以为不需要鉴权。
 */
public final class McpServerPrefs {

  private static final String PREFS_NAME = "mcp_server";
  private static final String KEY_ENABLED = "enabled";
  private static final String KEY_PORT = "port";
  private static final String KEY_BIND_LAN = "bind_lan";
  private static final String KEY_TOKEN = "token";

  public static final int DEFAULT_PORT = 8765;
  public static final int MIN_PORT = 1024;
  public static final int MAX_PORT = 65535;

  /** 令牌随机字节数（24 字节 → 48 位十六进制）。 */
  private static final int TOKEN_BYTES = 24;

  private final SharedPreferences prefs;

  public McpServerPrefs(Context context) {
    this.prefs =
        context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }

  public boolean isEnabled() {
    return prefs.getBoolean(KEY_ENABLED, false);
  }

  public void setEnabled(boolean enabled) {
    prefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
  }

  /** 有效端口：偏好里的值不在合法区间时回落到默认端口。 */
  public int getPort() {
    int port = prefs.getInt(KEY_PORT, DEFAULT_PORT);
    return port >= MIN_PORT && port <= MAX_PORT ? port : DEFAULT_PORT;
  }

  public void setPort(int port) {
    if (port < MIN_PORT || port > MAX_PORT) {
      throw new IllegalArgumentException("端口必须在 " + MIN_PORT + "-" + MAX_PORT + " 之间");
    }
    prefs.edit().putInt(KEY_PORT, port).apply();
  }

  public boolean isLanEnabled() {
    return prefs.getBoolean(KEY_BIND_LAN, false);
  }

  public void setLanEnabled(boolean enabled) {
    prefs.edit().putBoolean(KEY_BIND_LAN, enabled).apply();
  }

  /** 读取令牌；尚未生成过（或旧值过短）时自动生成并落盘。 */
  public String getOrCreateToken() {
    String token = prefs.getString(KEY_TOKEN, null);
    if (token != null && token.length() >= 16) {
      return token;
    }
    return regenerateToken();
  }

  /** 生成新的随机令牌并落盘。旧令牌立即失效。 */
  public String regenerateToken() {
    byte[] bytes = new byte[TOKEN_BYTES];
    new SecureRandom().nextBytes(bytes);
    StringBuilder sb = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
    }
    String token = sb.toString();
    // commit() 同步落盘：轮换令牌后若进程立刻被杀，旧令牌不能还留在磁盘上继续有效。
    prefs.edit().putString(KEY_TOKEN, token).commit();
    return token;
  }
}
