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

package com.tom.rv2ide.ai.mcp;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * {@code Authorization: Bearer <token>} 校验。
 *
 * <p>比较用 {@link MessageDigest#isEqual}（恒定时间），避免逐字节比较把令牌长度与前缀
 * 泄漏给时序攻击。令牌为空一律拒绝——不存在「无鉴权模式」。
 */
public final class BearerAuth {

  private BearerAuth() {}

  /**
   * 校验 Authorization 请求头是否携带正确的 Bearer 令牌。
   *
   * @param authorizationHeader 请求头原文（可空）
   * @param expectedToken 配置的令牌；空值一律不通过
   */
  public static boolean isAuthorized(String authorizationHeader, String expectedToken) {
    if (expectedToken == null || expectedToken.isEmpty()) {
      return false;
    }
    String presented = extractToken(authorizationHeader);
    if (presented == null || presented.isEmpty()) {
      return false;
    }
    return MessageDigest.isEqual(
        presented.getBytes(StandardCharsets.UTF_8),
        expectedToken.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * 从 Authorization 头里取出 Bearer 令牌；格式不对返回 null。
   *
   * <p>scheme 按 RFC 7235 大小写不敏感。
   */
  static String extractToken(String authorizationHeader) {
    if (authorizationHeader == null) {
      return null;
    }
    String value = authorizationHeader.trim();
    if (value.length() <= 7 || !value.regionMatches(true, 0, "Bearer ", 0, 7)) {
      return null;
    }
    String token = value.substring(7).trim();
    return token.isEmpty() ? null : token;
  }
}
