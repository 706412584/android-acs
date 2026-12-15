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

package com.tom.rv2ide.ubuntu

import android.app.Activity
import android.content.Context
import android.content.Intent

/**
 * 本地服务预览入口。
 *
 * <p>proot 与宿主共享网络命名空间，服务监听 127.0.0.1:port 后 WebView 可直接访问，
 * 不需要端口转发；[LocalPortForwarder] 仅作为可选的中继工具保留。
 */
object LocalPreview {
  const val EXTRA_PORT = "port"
  const val EXTRA_URL = "url"

  @JvmStatic
  fun previewUrl(port: Int): String {
    require(port in 1..65535) { "端口必须在 1..65535：$port" }
    return "http://127.0.0.1:$port/"
  }

  @JvmStatic
  fun open(context: Context, port: Int) {
    val url = previewUrl(port)
    val intent =
        Intent(context, LocalWebPreviewActivity::class.java).apply {
          putExtra(EXTRA_PORT, port)
          putExtra(EXTRA_URL, url)
          if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
        }
    context.startActivity(intent)
  }
}
