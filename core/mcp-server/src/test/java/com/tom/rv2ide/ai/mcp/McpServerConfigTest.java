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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

/** 配置默认值与非法值校验。 */
final class McpServerConfigTest {

  @Test
  void defaultsAreLoopbackOnly() {
    McpServerConfig config = McpServerConfig.builder().bearerToken("token-123").build();
    assertEquals("127.0.0.1", config.getBindHost());
    assertEquals(8765, config.getPort());
    assertEquals(1024 * 1024, config.getMaxBodyBytes());
    assertEquals(4, config.getMaxConcurrentRequests());
    assertEquals(15_000, config.getReadTimeoutMs());
  }

  @Test
  void emptyTokenIsRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> McpServerConfig.builder().bearerToken("").build());
    assertThrows(
        IllegalArgumentException.class,
        () -> McpServerConfig.builder().bearerToken("   ").build());
    assertThrows(IllegalArgumentException.class, () -> McpServerConfig.builder().build());
  }

  @Test
  void invalidPortRejected() {
    assertThrows(
        IllegalArgumentException.class,
        () -> McpServerConfig.builder().bearerToken("t").port(-1).build());
    assertThrows(
        IllegalArgumentException.class,
        () -> McpServerConfig.builder().bearerToken("t").port(70000).build());
  }

  @Test
  void blankBindHostFallsBackToLoopback() {
    McpServerConfig config =
        McpServerConfig.builder().bearerToken("t").bindHost("  ").build();
    assertEquals("127.0.0.1", config.getBindHost());
  }

  @Test
  void explicitLanBindAllowed() {
    McpServerConfig config =
        McpServerConfig.builder().bearerToken("t").bindHost("0.0.0.0").port(9000).build();
    assertEquals("0.0.0.0", config.getBindHost());
    assertEquals(9000, config.getPort());
  }
}
