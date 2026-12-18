/*
 *  This file is part of AndroidIDE-ACS.
 *
 *  AndroidIDE-ACS is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE-ACS is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *  along with AndroidIDE-ACS.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.artificial.agent

import org.appdevforall.codeonthego.plugins.net.NetworkLocality
import org.appdevforall.codeonthego.plugins.net.ServerUrl
import org.appdevforall.codeonthego.plugins.net.ServerUrlParseResult

/**
 * 服务商 baseUrl 校验（09 阶段 3）：用插件契约 [ServerUrl] 统一判断 URL 合法性与明文风险，
 * 不触网、可在主线程随输入调用。
 *
 * <p>策略（设计 §4.3.4）：
 * - 空白 → [Outcome.BLANK]（由调用方决定是否允许「使用默认地址」）；
 * - 非法 URL / 非 http(s) → [Outcome.INVALID]；
 * - 明文 `http://` 且 [NetworkLocality.PUBLIC] → [Outcome.CLEARTEXT_PUBLIC]（默认拒绝，
 *   显式允许时通过）；
 * - loopback / 私网明文允许（本地 Ollama / LM Studio 场景）；https 一律通过。
 *
 * <p>UI 接线（设置页提示/阻止保存）属 UI 工作；本类只提供判定与提示文案。
 */
object ProviderUrlValidator {

  enum class Outcome {
    OK,
    BLANK,
    INVALID,
    CLEARTEXT_PUBLIC,
  }

  /**
   * @property ok 是否可用（[Outcome.OK] 或空白且调用方允许默认值）
   * @property outcome 判定结果
   * @property message 面向用户的简短中文提示（[Outcome.OK] 时为 null）
   * @property url 解析后的 [ServerUrl]（仅 [Outcome.OK] 时非 null）
   */
  data class Validation(
      val ok: Boolean,
      val outcome: Outcome,
      val message: String?,
      val url: ServerUrl?,
  )

  /**
   * 校验 [input]。
   *
   * @param allowCleartextPublic 是否显式允许公网明文（默认 false）
   */
  @JvmStatic
  @JvmOverloads
  fun validate(
      input: String?,
      allowCleartextPublic: Boolean = false,
  ): Validation {
    return when (val parsed = ServerUrl.parse(input)) {
      is ServerUrlParseResult.Invalid ->
          when (parsed.reason) {
            ServerUrlParseResult.Invalid.Reason.BLANK ->
                Validation(false, Outcome.BLANK, "地址为空", null)
            ServerUrlParseResult.Invalid.Reason.MALFORMED ->
                Validation(false, Outcome.INVALID, "地址格式无效", null)
            ServerUrlParseResult.Invalid.Reason.UNSUPPORTED_SCHEME ->
                Validation(false, Outcome.INVALID, "只支持 http:// 或 https:// 地址", null)
            ServerUrlParseResult.Invalid.Reason.NO_HOST ->
                Validation(false, Outcome.INVALID, "地址缺少主机名", null)
            else -> Validation(false, Outcome.INVALID, "地址无效", null)
          }
      is ServerUrlParseResult.Valid -> {
        val url = parsed.url
        if (url.isCleartext && url.locality == NetworkLocality.PUBLIC && !allowCleartextPublic) {
          Validation(
              false,
              Outcome.CLEARTEXT_PUBLIC,
              "公网地址使用明文 http 会暴露密钥，请改用 https 或显式允许明文",
              null,
          )
        } else {
          Validation(true, Outcome.OK, null, url)
        }
      }
      else -> Validation(false, Outcome.INVALID, "地址无效", null)
    }
  }
}
