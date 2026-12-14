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
 * along with AndroidCodeStudio.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 未绑定会话的工具可见性边界（实测背景见 PJA110 2026-12-13：用户从主页问
 * 「查一下 SDK」，sdk_list 被一刀切拦在白名单外，模型只能说「没有这个工具」）。
 *
 * <p>三层机制的行为锁定：
 * <ol>
 *   <li>环境工具加入未绑定白名单（allowsTool）</li>
 *   <li>被拦工具的拒绝理由带可执行指引（toolBlockedReason）</li>
 * </ol>
 * 第三层（提示词）在 ai-agent 模块的 PromptTemplates/AgentPromptBuilder 测试里。
 */
class UnboundSessionToolVisibilityTest {

  /** 环境工具与工作区工具在未绑定/已绑定下的差异矩阵。 */
  @Test
  void environmentToolsAvailableWithoutBindingWorkspaceToolsNot() {
    ToolContext unbound = ToolContext.builder().homePath(" ").build();
    ToolContext bound = ToolContext.builder().homePath("/storage/emulated/0/AndroidIDEProjects/app").build();

    // 只读环境工具：未绑定可用（动作对象是全局环境且无副作用）
    for (String tool :
        new String[] {"sdk_list", "install_build_tool", "ide_log_read", "ssh_info"}) {
      assertTrue(unbound.allowsTool(tool), tool + " 未绑定应可用（只读环境工具）");
      assertTrue(bound.allowsTool(tool), tool + " 绑定后当然可用");
    }

    // 有副作用的环境工具：未绑定不可用（审查 R5），绑定后可用
    for (String tool : new String[] {"sdk_install", "sdk_uninstall"}) {
      assertFalse(unbound.allowsTool(tool), tool + " 未绑定应不可用（改设备状态）");
      assertTrue(bound.allowsTool(tool), tool + " 绑定后应可用");
    }

    // 工作区工具：未绑定不可用，绑定后可用
    for (String tool : new String[] {"file_read", "file_write", "shell_execute", "grep", "glob"}) {
      assertFalse(unbound.allowsTool(tool), tool + " 未绑定应不可用（工作区工具）");
      assertTrue(bound.allowsTool(tool), tool + " 绑定后应可用");
    }
  }

  /** 拒绝理由必须带可执行的出路，而不是一句干巴巴的「不允许」。 */
  @Test
  void blockedReasonGuidesModelToBindingOrEnvironmentTools() {
    ToolContext unbound = ToolContext.builder().homePath(" ").build();

    // 可用工具返回 null
    assertNull(unbound.toolBlockedReason("sdk_list"));
    assertNull(unbound.toolBlockedReason("request_project_binding"));
    // 被拦工具的理由包含两条出路
    String reason = unbound.toolBlockedReason("file_read");
    assertNotNull(reason);
    assertTrue(reason.contains("request_project_binding"), "必须指明绑定路径: " + reason);
    assertTrue(reason.contains("sdk_list"), "必须给出环境工具替代: " + reason);
  }

  /** toolBlockedReason 与 allowsTool 对同一名工具的判定必须一致。 */
  @Test
  void blockedReasonAgreesWithAllowsTool() {
    ToolContext unbound = ToolContext.builder().homePath(" ").build();
    for (String tool :
        new String[] {
          "sdk_list", "file_read", "shell_execute", "request_project_binding", "unknown_tool_xyz"
        }) {
      assertEquals(
          unbound.allowsTool(tool),
          unbound.toolBlockedReason(tool) == null,
          tool + " 的两套判定不一致");
    }
  }
}
