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

package com.tom.rv2ide.tooling.api;

/**
 * Configuration options for the Quick Build Gradle plugin (02 Quick Build, ported from
 * CodeOnTheGo ADFA-4128).
 */
public final class QuickBuildConfig {

  /**
   * Property used by the Gradle plugin to determine whether this build is a Quick Build proxy app
   * build. When {@code true}, the plugin generates the proxy app shell: proxy components from the
   * merged manifest, the quick-build runtime dependency, the seed payload dex and the class
   * openability transform.
   */
  public static final String PROPERTY_QUICK_BUILD_ENABLED = "acs.quickbuild.enabled";

  /** The path to the Quick Build runtime AAR file, injected into the proxy app. */
  public static final String PROPERTY_QUICK_BUILD_RUNTIME_AAR = "acs.quickbuild.runtimeAar";

  /**
   * The generation the host allocated for the proxy app baseline being built, from the same
   * persistent per-project counter that numbers hot deploys. The plugin stamps it into the APK as
   * an asset next to the baseline payload dex, so the runtime boots at this number instead of a
   * constant 0. Unset means an older host: the plugin then stamps 0, which the runtime treats
   * exactly like its pre-stamp baseline.
   */
  public static final String PROPERTY_QUICK_BUILD_BASELINE_GENERATION =
      "acs.quickbuild.baselineGeneration";

  /**
   * The path to the LogSender AAR file, when the host provides it explicitly. ACS injects
   * LogSender through its Maven coordinate instead; the property is kept for parity with the
   * upstream plugin so a host that stages the AAR directly still works.
   */
  public static final String PROPERTY_LOG_SENDER_AAR = "androidide.logsender.aar";

  private QuickBuildConfig() {
    throw new UnsupportedOperationException("This class cannot be instantiated.");
  }
}
