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

package com.tom.rv2ide.ubuntuservice

import java.io.StringReader
import java.util.Properties

/**
 * 生成的 Ubuntu 服务工程的服务配置（`assets/service.properties`）。
 *
 * 纯 Kotlin，不依赖 Android，可以在 JVM 上直接单测。
 */
data class ServiceSpec(
    val id: String,
    val port: Int,
    val command: String,
    val siteAssetDir: String = "site",
    val workDir: String = "/var/www/html",
) {

  companion object {
    const val ASSET_PATH = "service.properties"

    private const val DEFAULT_ID = "ubuntu-service"
    private const val DEFAULT_SITE_ASSET_DIR = "site"
    private const val DEFAULT_WORK_DIR = "/var/www/html"
    private const val MIN_PORT = 1024
    private const val MAX_PORT = 65535

    fun parse(text: String): ServiceSpec {
      val props = Properties()
      try {
        props.load(StringReader(text))
      } catch (e: Exception) {
        throw IllegalArgumentException(
            "解析服务配置失败：${e.message ?: e.javaClass.simpleName}", e)
      }

      val id = props.getProperty("id")?.trim().orEmpty().ifEmpty { DEFAULT_ID }

      val portText = props.getProperty("port")?.trim().orEmpty()
      if (portText.isEmpty()) {
        throw IllegalArgumentException("服务配置缺少 port")
      }
      val port =
          portText.toIntOrNull()
              ?: throw IllegalArgumentException("服务配置的 port 不是有效整数：$portText")
      if (port !in MIN_PORT..MAX_PORT) {
        throw IllegalArgumentException("服务配置的 port 必须在 $MIN_PORT..$MAX_PORT 之间：$port")
      }

      val command = props.getProperty("command")?.trim().orEmpty()
      if (command.isEmpty()) {
        throw IllegalArgumentException("服务配置缺少 command")
      }

      val siteAssetDir =
          props.getProperty("siteAssetDir")?.trim().orEmpty().ifEmpty { DEFAULT_SITE_ASSET_DIR }
      val workDir =
          props.getProperty("workDir")?.trim().orEmpty().ifEmpty { DEFAULT_WORK_DIR }

      return ServiceSpec(
          id = id,
          port = port,
          command = command,
          siteAssetDir = siteAssetDir,
          workDir = workDir,
      )
    }
  }
}
