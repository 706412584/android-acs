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

import android.content.Context
import java.io.File

/** Ubuntu 工具链在应用私有目录下的文件位置。 */
object UbuntuPaths {
  private const val DIR = "ubuntu"
  private const val SNAPSHOTS = "apt-snapshots"
  private const val HISTORY = "apt-history.jsonl"
  private const val SERVICES = "services"
  private const val SERVICES_JSON = "services.json"

  @JvmStatic fun root(context: Context): File = File(context.applicationContext.filesDir, DIR)

  @JvmStatic fun aptSnapshotsDir(context: Context): File = File(root(context), SNAPSHOTS)

  @JvmStatic fun aptHistoryFile(context: Context): File = File(root(context), HISTORY)

  @JvmStatic fun servicesDir(context: Context): File = File(root(context), SERVICES)

  @JvmStatic
  fun serviceLogFile(context: Context, id: String): File =
      File(servicesDir(context), safeName(id) + ".log")

  @JvmStatic fun customServicesFile(context: Context): File = File(root(context), SERVICES_JSON)

  @JvmStatic
  fun safeName(id: String): String =
      id.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "service" }
}
