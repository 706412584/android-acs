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

import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.R
import com.tom.rv2ide.documentation.DocumentationDbInstaller.InstallStatus
import org.junit.Test

/** The Help center's documentation-update result must say exactly one of installed/up-to-date/failed. */
class DocumentationUpdatePresentationTest {

  @Test
  fun `installed and up-to-date messages include the version when known`() {
    assertThat(documentationUpdateMessageRes(InstallStatus.INSTALLED, "3.1.0"))
        .isEqualTo(R.string.docdb_update_installed)
    assertThat(documentationUpdateMessageRes(InstallStatus.INSTALLED, null))
        .isEqualTo(R.string.docdb_update_installed_generic)
    assertThat(documentationUpdateMessageRes(InstallStatus.UP_TO_DATE, "3.0.0"))
        .isEqualTo(R.string.docdb_update_uptodate)
    assertThat(documentationUpdateMessageRes(InstallStatus.UP_TO_DATE, ""))
        .isEqualTo(R.string.docdb_update_uptodate_generic)
  }

  @Test
  fun `each failure category has its own message`() {
    assertThat(documentationUpdateMessageRes(InstallStatus.DOWNLOAD_FAILED, null))
        .isEqualTo(R.string.docdb_update_failed_download)
    assertThat(documentationUpdateMessageRes(InstallStatus.VERIFY_FAILED, null))
        .isEqualTo(R.string.docdb_update_failed_verify)
    assertThat(documentationUpdateMessageRes(InstallStatus.INSTALL_FAILED, null))
        .isEqualTo(R.string.docdb_update_failed_install)
  }
}
