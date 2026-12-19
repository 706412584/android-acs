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
import com.tom.rv2ide.ai.tool.ToolContext;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * MCP 专用工具包装基类：把全部能力委托给原始 {@link BaseTool}。
 *
 * <p>只在 {@code McpServerController} 裁剪后的注册表里按名覆盖（{@code ToolRegistry.register}），
 * 原始工具实例与内置对话路径不受影响。
 */
abstract class McpDelegatingTool extends BaseTool {

  protected final BaseTool delegate;

  McpDelegatingTool(BaseTool delegate) {
    if (delegate == null) {
      throw new IllegalArgumentException("delegate 不能为空");
    }
    this.delegate = delegate;
  }

  @Override
  public String getName() {
    return delegate.getName();
  }

  @Override
  public String getDescription() {
    return delegate.getDescription();
  }

  @Override
  public ToolCategory getCategory() {
    return delegate.getCategory();
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return delegate.getDisplayCategory();
  }

  @Override
  public boolean needsConfirmation() {
    return delegate.needsConfirmation();
  }

  @Override
  public boolean isSensitiveCall(JSONObject args) {
    return delegate.isSensitiveCall(args);
  }

  @Override
  public boolean isAllowedInReadonlyMode() {
    return delegate.isAllowedInReadonlyMode();
  }

  @Override
  public String promptSupplement(String executionMode) {
    return delegate.promptSupplement(executionMode);
  }

  @Override
  public JSONObject getParameters() throws JSONException {
    return delegate.getParameters();
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    return delegate.execute(input, context);
  }

  @Override
  public boolean isConcurrencySafe() {
    return delegate.isConcurrencySafe();
  }

  @Override
  public boolean shouldRecordDiff() {
    return delegate.shouldRecordDiff();
  }

  @Override
  public boolean isDeferredLoading() {
    return delegate.isDeferredLoading();
  }

  @Override
  public boolean shouldHideOnSuccess() {
    return delegate.shouldHideOnSuccess();
  }
}
