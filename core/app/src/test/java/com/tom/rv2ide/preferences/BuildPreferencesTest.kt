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

package com.tom.rv2ide.preferences

import com.google.common.truth.Truth.assertThat
import com.tom.rv2ide.app.BaseApplication
import com.tom.rv2ide.preferences.internal.BuildPreferences
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 构建产物位置偏好：默认私有目录（兼容已安装用户），工程目录可选，未知值回退默认。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = BaseApplication::class)
class BuildPreferencesTest {
  @After
  fun tearDown() {
    BuildPreferences.buildOutputLocation = BuildPreferences.BUILD_OUTPUT_LOCATION_PRIVATE
  }

  @Test
  fun `build output location defaults to private for existing installs`() {
    assertThat(BuildPreferences.buildOutputLocation)
      .isEqualTo(BuildPreferences.BUILD_OUTPUT_LOCATION_PRIVATE)
    assertThat(BuildPreferences.isPrivateBuildOutput).isTrue()
  }

  @Test
  fun `build output location accepts project and normalizes unknown values`() {
    BuildPreferences.buildOutputLocation = BuildPreferences.BUILD_OUTPUT_LOCATION_PROJECT
    assertThat(BuildPreferences.buildOutputLocation)
      .isEqualTo(BuildPreferences.BUILD_OUTPUT_LOCATION_PROJECT)
    assertThat(BuildPreferences.isPrivateBuildOutput).isFalse()

    BuildPreferences.buildOutputLocation = "bogus"
    assertThat(BuildPreferences.buildOutputLocation)
      .isEqualTo(BuildPreferences.BUILD_OUTPUT_LOCATION_PRIVATE)
    assertThat(BuildPreferences.isPrivateBuildOutput).isTrue()
  }
}
