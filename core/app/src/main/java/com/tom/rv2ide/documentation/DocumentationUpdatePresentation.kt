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

package com.tom.rv2ide.documentation

import androidx.annotation.StringRes
import com.tom.rv2ide.R
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus

/**
 * Chooses the user-facing message resource for a finished documentation update check. Kept free
 * of Context so the status → message mapping can be unit-tested.
 */
@StringRes
fun documentationUpdateMessageRes(
    status: InstallStatus,
    version: String?,
): Int =
    when (status) {
      InstallStatus.INSTALLED ->
          if (version.isNullOrBlank()) R.string.docdb_update_installed_generic
          else R.string.docdb_update_installed
      InstallStatus.UP_TO_DATE ->
          if (version.isNullOrBlank()) R.string.docdb_update_uptodate_generic
          else R.string.docdb_update_uptodate
      InstallStatus.DOWNLOAD_FAILED -> R.string.docdb_update_failed_download
      InstallStatus.VERIFY_FAILED -> R.string.docdb_update_failed_verify
      InstallStatus.INSTALL_FAILED -> R.string.docdb_update_failed_install
    }
