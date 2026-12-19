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

package com.tom.rv2ide.artificial.agent.manage

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import com.tom.rv2ide.artificial.agent.compose.compat.AppTextField
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroup
import com.tom.rv2ide.artificial.agent.compose.components.independent.SettingsGroupHeader
import com.tom.rv2ide.artificial.agent.compose.theme.Spacing
import com.tom.rv2ide.artificial.agent.mcp.McpServerPrefs
import com.tom.rv2ide.resources.R
import kotlinx.coroutines.launch

/** 对外 MCP 服务管理页的状态快照（由 Activity 分区读偏好 + 控制器得到）。 */
data class McpServerUiState(
    val enabled: Boolean,
    val port: Int,
    val lanEnabled: Boolean,
    val token: String,
    val running: Boolean,
    val boundHost: String,
    val boundPort: Int,
    val lastError: String,
    val activeRequests: Int,
    val totalRequests: Long,
    val toolNames: List<String>,
)

/**
 * 对外 MCP 服务（本应用作为 MCP server）管理页。
 *
 * <p>开关、端口、局域网、令牌在同一页；改完「保存并应用」后立即生效（重启监听）。
 * 页面同时展示运行状态、连接提示（adb forward）与已开放工具清单，方便用户确认
 * 开放了什么。
 */
@Composable
fun McpServerManageScreen(
    state: McpServerUiState,
    // 打开/关闭（同时把表单里的端口与局域网选择一并保存）。
    onSetEnabled: suspend (enabled: Boolean, port: Int, lan: Boolean) -> String?,
    // 已开启时修改端口/局域网后应用。
    onApplyConfig: suspend (port: Int, lan: Boolean) -> String?,
    onRegenerateToken: suspend () -> String?,
    onBack: () -> Unit,
) {
  val scope = rememberCoroutineScope()
  var enabled by remember(state.enabled) { mutableStateOf(state.enabled) }
  var portText by remember(state.port) { mutableStateOf(state.port.toString()) }
  var lan by remember(state.lanEnabled) { mutableStateOf(state.lanEnabled) }
  var busy by remember { mutableStateOf(false) }
  var formError by remember { mutableStateOf<String?>(null) }
  var token by remember(state.token) { mutableStateOf(state.token) }

  val context = LocalContext.current
  val portInvalidText = stringResource(R.string.ai_agent_mcp_server_port_invalid)
  val saveFailedText = stringResource(R.string.manage_save_failed)

  fun parsedPort(): Int? {
    val parsed = portText.trim().toIntOrNull()
    return if (parsed != null && parsed in McpServerPrefs.MIN_PORT..McpServerPrefs.MAX_PORT)
        parsed
    else null
  }

  fun runAction(action: suspend () -> String?) {
    if (busy) return
    busy = true
    formError = null
    scope.launch {
      try {
        val error = action()
        if (error != null) formError = error
      } finally {
        busy = false
      }
    }
  }

  ManagePage(title = stringResource(R.string.ai_agent_mcp_server_title), onBack = onBack) {
    Column(
        modifier =
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
      // ---- 运行状态 ----
      SettingsGroup(
          modifier = Modifier.fillMaxWidth(),
          color = ideThemeColor(com.tom.rv2ide.R.attr.colorSurfaceContainer),
      ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
          Text(
              text =
                  stringResource(
                      if (state.running) R.string.ai_agent_mcp_server_running
                      else R.string.ai_agent_mcp_server_stopped) +
                      if (state.running) " · ${state.boundHost}:${state.boundPort}" else "",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurface,
          )
          if (state.running) {
            Text(
                text =
                    stringResource(
                        R.string.ai_agent_mcp_server_active_requests,
                        state.activeRequests,
                        state.totalRequests),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.ai_agent_mcp_server_endpoint_hint, state.boundPort),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = Spacing.xs),
            )
          }
          if (state.lastError.isNotEmpty()) {
            Text(
                text = state.lastError,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = Spacing.xs),
            )
          }
        }
      }

      // ---- 启用开关 ----
      Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = enabled,
            enabled = !busy,
            onCheckedChange = { checked ->
              val port = parsedPort()
              if (port == null) {
                formError = portInvalidText
              } else {
                enabled = checked
                runAction { onSetEnabled(checked, port, lan) }
              }
            },
        )
        Text(
            text = stringResource(R.string.ai_agent_mcp_server_enable),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = Spacing.sm),
        )
      }
      Text(
          text = stringResource(R.string.ai_agent_mcp_server_enable_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      // ---- 端口 + 局域网 ----
      AppTextField(
          value = portText,
          onValueChange = { text -> portText = text.filter { it.isDigit() }.take(5) },
          label = stringResource(R.string.ai_agent_mcp_server_port),
          placeholder = McpServerPrefs.DEFAULT_PORT.toString(),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          isError = parsedPort() == null,
          supportingText = if (parsedPort() == null) {
            { Text(portInvalidText) }
          } else {
            null
          },
      )

      Row(verticalAlignment = Alignment.CenterVertically) {
        Switch(
            checked = lan,
            enabled = !busy,
            onCheckedChange = { checked -> lan = checked },
        )
        Text(
            text = stringResource(R.string.ai_agent_mcp_server_lan),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.padding(start = Spacing.sm),
        )
      }
      Text(
          text = stringResource(R.string.ai_agent_mcp_server_lan_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      Button(
          onClick = {
            val port = parsedPort()
            if (port == null) {
              formError = portInvalidText
            } else if (enabled) {
              runAction { onApplyConfig(port, lan) }
            } else {
              // 未启用时仅保存端口/局域网选择（onSetEnabled false 也会写偏好）。
              runAction { onSetEnabled(false, port, lan) }
            }
          },
          enabled = !busy,
          modifier = Modifier.fillMaxWidth(),
      ) {
        Text(stringResource(R.string.ai_agent_mcp_server_save_apply))
      }

      // ---- 访问令牌 ----
      SettingsGroupHeader(text = stringResource(R.string.ai_agent_mcp_server_token))
      SettingsGroup(
          modifier = Modifier.fillMaxWidth(),
          color = ideThemeColor(com.tom.rv2ide.R.attr.colorSurfaceContainer),
      ) {
        Column(modifier = Modifier.padding(Spacing.md)) {
          Text(
              text = token,
              style = MaterialTheme.typography.bodySmall,
              fontFamily = FontFamily.Monospace,
              color = MaterialTheme.colorScheme.onSurface,
          )
          Row(
              modifier = Modifier.fillMaxWidth().padding(top = Spacing.xs),
              horizontalArrangement = Arrangement.End,
          ) {
            TextButton(
                onClick = {
                  val clipboard =
                      context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                  clipboard.setPrimaryClip(ClipData.newPlainText("MCP token", token))
                  Toast.makeText(
                          context,
                          context.getString(R.string.ai_agent_mcp_server_token_copied),
                          Toast.LENGTH_SHORT)
                      .show()
                },
            ) {
              Text(stringResource(R.string.ai_agent_mcp_server_copy))
            }
            TextButton(
                onClick = {
                  runAction {
                    val error = onRegenerateToken()
                    if (error == null) {
                      token = McpServerPrefs(context).getOrCreateToken()
                    }
                    error
                  }
                },
                enabled = !busy,
            ) {
              Text(stringResource(R.string.ai_agent_mcp_server_token_regenerate))
            }
          }
        }
      }
      Text(
          text = stringResource(R.string.ai_agent_mcp_server_token_hint),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      // ---- 已开放工具 ----
      SettingsGroupHeader(
          text = stringResource(R.string.ai_agent_mcp_server_tools, state.toolNames.size)
      )
      Text(
          text = state.toolNames.joinToString(", "),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
      )

      val error = formError
      if (error != null) {
        Text(
            text = error.ifEmpty { saveFailedText },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
      }
    }
  }
}
