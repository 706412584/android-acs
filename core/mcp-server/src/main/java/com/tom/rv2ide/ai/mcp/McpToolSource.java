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

import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.List;
import org.json.JSONObject;

/**
 * MCP server 暴露的工具来源。
 *
 * <p>把协议层（{@link McpProtocol}）与实际工具执行（{@code ToolRegistry}/{@code ToolExecutor}）
 * 解耦：协议层只读 {@link ToolInfo} 与调用 {@link #callTool}，单测可用假实现驱动，
 * 不必构造完整的工具上下文。
 *
 * <p>实现方**必须**自己保证 {@link #listTools()} 只包含白名单内的工具——MCP 的白名单
 * 边界由「注册表里有什么」决定，而不是靠提示词约束。
 */
public interface McpToolSource {

  /** 可暴露给外部客户端的工具元数据（顺序即 tools/list 的顺序）。 */
  List<ToolInfo> listTools();

  /** 工具是否可调用（未知名按 MCP 规范返回 JSON-RPC 错误而不是工具错误）。 */
  boolean hasTool(String name);

  /**
   * 执行一次工具调用。
   *
   * <p>工具执行失败应以 {@link ToolResult} 的 error 变体表达（MCP 的 {@code isError:true}），
   * 而不是抛异常——异常只用于「协议层不可预期的内部错误」。
   */
  ToolResult callTool(String name, JSONObject arguments);
}
