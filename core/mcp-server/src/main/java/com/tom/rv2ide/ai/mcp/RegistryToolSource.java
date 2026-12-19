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

import com.tom.rv2ide.ai.tool.BaseTool;
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.ToolExecutor;
import com.tom.rv2ide.ai.tool.ToolRegistry;
import com.tom.rv2ide.ai.tool.api.ToolCall;
import com.tom.rv2ide.ai.tool.api.ToolInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.json.JSONObject;

/**
 * 把 {@link ToolRegistry} 里的工具经 {@link ToolExecutor} 暴露给 MCP 协议层。
 *
 * <p><b>白名单边界</b>：本类不做过滤——注册表里有什么就暴露什么。调用方负责先用
 * {@code ToolRegistry.filtered(ToolNameFilter.of(WHITELIST))} 裁剪：不在白名单的工具
 * 根本不注册，结构上就不可达（与子 agent 的能力边界同一机制）。
 *
 * <p><b>上下文按调用解析</b>：可选构造参数接受一个 {@link Supplier}，每次调用时取最新的
 * {@link ToolContext}——项目切换后 {@code homePath} 跟着变，不必重启服务。固定上下文
 * 的构造重载保持给测试与简单场景用。
 *
 * <p><b>并发</b>：{@link ToolExecutor#execute} 自身支持并发调用（agent 循环的并行批
 * 走的就是它），这里每次调用生成独立的 callId，{@link ToolContext} 按调用复制。
 */
public final class RegistryToolSource implements McpToolSource {

  private final ToolRegistry registry;
  private final ToolExecutor executor;
  private final Supplier<ToolContext> contextSupplier;
  private final AtomicLong callIds = new AtomicLong();

  public RegistryToolSource(ToolRegistry registry, ToolExecutor executor, ToolContext context) {
    this(registry, executor, fixedSupplier(context));
  }

  public RegistryToolSource(
      ToolRegistry registry, ToolExecutor executor, Supplier<ToolContext> contextSupplier) {
    if (registry == null) {
      throw new IllegalArgumentException("registry 不能为空");
    }
    if (executor == null) {
      throw new IllegalArgumentException("executor 不能为空");
    }
    this.registry = registry;
    this.executor = executor;
    this.contextSupplier =
        contextSupplier == null ? fixedSupplier(ToolContext.builder().build()) : contextSupplier;
  }

  private static Supplier<ToolContext> fixedSupplier(final ToolContext context) {
    final ToolContext value = context == null ? ToolContext.builder().build() : context;
    return new Supplier<ToolContext>() {
      @Override
      public ToolContext get() {
        return value;
      }
    };
  }

  @Override
  public List<ToolInfo> listTools() {
    List<ToolInfo> out = new ArrayList<>();
    for (BaseTool tool : registry.getAll()) {
      out.add(tool);
    }
    return out;
  }

  @Override
  public boolean hasTool(String name) {
    return name != null && !name.trim().isEmpty() && registry.get(name) != null;
  }

  @Override
  public ToolResult callTool(String name, JSONObject arguments) {
    String canonical = ToolRegistry.canonicalName(name);
    String callId = "mcp_" + callIds.incrementAndGet();
    ToolCall call =
        new ToolCall(callId, canonical, arguments == null ? "{}" : arguments.toString());
    ToolContext context = contextSupplier.get();
    if (context == null) {
      context = ToolContext.builder().build();
    }
    return executor.execute(call, context);
  }
}
