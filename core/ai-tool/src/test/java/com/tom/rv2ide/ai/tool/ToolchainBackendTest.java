/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidCodeStudio is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ToolchainBackendTest {

  /** 最小的假后端：只关心 id 与是否可用。 */
  private static final class FakeBackend implements ShellBackend {
    private final String backendId;

    FakeBackend(String backendId) {
      this.backendId = backendId;
    }

    @Override
    public String id() {
      return backendId;
    }

    @Override
    public String displayName() {
      return backendId;
    }

    @Override
    public Identity identity() {
      return new Identity(10_000, backendId);
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public String unavailableReason() {
      return "";
    }

    @Override
    public ShellRequest.ShellResult execute(ShellRequest request, ShellRequest.ShellOutputSink sink) {
      return ShellRequest.ShellResult.success(backendId);
    }
  }

  private static ShellBackendRegistry registry(String active, String... ids) {
    ShellBackendRegistry registry = new ShellBackendRegistry();
    for (String id : ids) {
      registry.register(new FakeBackend(id));
    }
    registry.setActiveId(active);
    return registry;
  }

  @Test
  void termuxDefaultIsUnchanged() {
    ShellBackendRegistry.Resolution r =
        ToolchainBackend.resolve(registry("termux", "termux", "ubuntu"), null);
    assertEquals("termux", r.getBackend().id());
    assertFalse(r.isFallback());
  }

  @Test
  void ubuntuDefaultSwitchesToTermuxWithReason() {
    ShellBackendRegistry.Resolution r =
        ToolchainBackend.resolve(registry("ubuntu", "termux", "ubuntu", "shizuku"), null);
    assertEquals("termux", r.getBackend().id());
    assertTrue(r.isFallback());
    assertTrue(r.getFallbackReason().contains("Ubuntu"));
  }

  @Test
  void privilegedDefaultIsUnchanged() {
    // 只处理 Ubuntu：其他默认后端的解析结果与 resolveActive 完全一致。
    ShellBackendRegistry.Resolution r =
        ToolchainBackend.resolve(registry("shizuku", "termux", "ubuntu", "shizuku"), null);
    assertEquals("shizuku", r.getBackend().id());
    assertFalse(r.isFallback());
  }

  @Test
  void ubuntuKeptWhenTermuxNotRegistered() {
    ShellBackendRegistry.Resolution r = ToolchainBackend.resolve(registry("ubuntu", "ubuntu"), null);
    assertEquals("ubuntu", r.getBackend().id());
  }

  @Test
  void controlledRegistrySwitchesThroughControlledTermux() {
    // 与 AgentOrchestrator.buildShellBackends 相同：forCall(null) 得到受控注册表。
    ShellBackendRegistry controlled = registry("ubuntu", "termux", "ubuntu").forCall(null);
    assertTrue(controlled.isControlled());
    ShellBackendRegistry.Resolution r = ToolchainBackend.resolve(controlled, null);
    assertTrue(r.isUsable());
    assertEquals("termux", r.getBackend().id());
    // 改用的仍是受控包装后的实例，审批与审计不会被绕过。
    assertTrue(r.getBackend() instanceof ControlledShellBackend);
  }
}
