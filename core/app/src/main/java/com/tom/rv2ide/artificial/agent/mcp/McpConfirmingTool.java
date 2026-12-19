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

import com.tom.rv2ide.ai.tool.BaseTool;

/**
 * 在 MCP 注册表里覆盖单个工具的「是否需要手机确认」语义（不改原始工具）。
 *
 * <ul>
 *   <li>{@code confirmRequired = true}：给原本免确认的工具（{@code launch_app}）加确认门——
 *       外部令牌持有者不能静默启动应用。
 *   <li>{@code confirmRequired = false}：把与 file_write/file_edit 同写盘风险级的工具
 *       （{@code format_code} / {@code code_actions}）改为免确认——用户已选择「写/改不逐次确认」，
 *       否则外部 AI 的编辑循环每调用一次就卡 60 秒等通知。
 * </ul>
 */
final class McpConfirmingTool extends McpDelegatingTool {

  private final boolean confirmRequired;

  McpConfirmingTool(BaseTool delegate) {
    this(delegate, true);
  }

  McpConfirmingTool(BaseTool delegate, boolean confirmRequired) {
    super(delegate);
    this.confirmRequired = confirmRequired;
  }

  @Override
  public boolean needsConfirmation() {
    return confirmRequired;
  }
}
