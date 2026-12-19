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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Bearer 令牌校验。 */
final class BearerAuthTest {

  private static final String TOKEN = "0123456789abcdef0123456789abcdef";

  @Test
  void correctTokenAccepted() {
    assertTrue(BearerAuth.isAuthorized("Bearer " + TOKEN, TOKEN));
  }

  @Test
  void schemeIsCaseInsensitive() {
    assertTrue(BearerAuth.isAuthorized("bearer " + TOKEN, TOKEN));
    assertTrue(BearerAuth.isAuthorized("BEARER " + TOKEN, TOKEN));
  }

  @Test
  void surroundingWhitespaceTolerated() {
    assertTrue(BearerAuth.isAuthorized("  Bearer   " + TOKEN + "  ", TOKEN));
  }

  @Test
  void missingOrMalformedHeaderRejected() {
    assertFalse(BearerAuth.isAuthorized(null, TOKEN));
    assertFalse(BearerAuth.isAuthorized("", TOKEN));
    assertFalse(BearerAuth.isAuthorized(TOKEN, TOKEN));
    assertFalse(BearerAuth.isAuthorized("Basic " + TOKEN, TOKEN));
    assertFalse(BearerAuth.isAuthorized("Bearer ", TOKEN));
  }

  @Test
  void wrongTokenRejected() {
    assertFalse(BearerAuth.isAuthorized("Bearer wrong", TOKEN));
    assertFalse(BearerAuth.isAuthorized("Bearer " + TOKEN + "x", TOKEN));
    assertFalse(BearerAuth.isAuthorized("Bearer " + TOKEN.substring(0, TOKEN.length() - 1), TOKEN));
  }

  @Test
  void emptyExpectedTokenAlwaysRejects() {
    // 不存在「无鉴权模式」：配置里令牌为空时任何请求都不通过。
    assertFalse(BearerAuth.isAuthorized("Bearer anything", ""));
    assertFalse(BearerAuth.isAuthorized("Bearer anything", null));
  }
}
