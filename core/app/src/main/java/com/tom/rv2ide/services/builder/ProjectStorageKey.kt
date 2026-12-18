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

package com.tom.rv2ide.services.builder

import java.io.File
import java.security.MessageDigest

/**
 * The directory key for a project's per-project trees in app-private storage (relocated Gradle
 * build output, ADFA-4930).
 *
 * <p>Ported from CodeOnTheGo (appdevforall/CodeOnTheGo) `ProjectStorageKey`.
 * The init script (`acs-build-output.init.gradle`) keys per-project build directories with its own
 * copy of this derivation because Groovy cannot see this module; change the two together.
 */
object ProjectStorageKey {
  // Keep in sync with the constants in acs-build-output.init.gradle.
  private const val HASH_CHARS = 16
  private const val MAX_BASENAME_CHARS = 40

  /**
   * Derives a project's stable directory key: `<sanitized-basename>-<sha256-prefix>`.
   *
   * <p>The basename is only for human debuggability; uniqueness comes from the hash of the
   * normalized absolute path, so `a/MyApp` and `b/MyApp` cannot collide and a project maps to the
   * same tree across sessions.
   *
   * @param projectRoot the project's root directory; only its path is read, so a moved or renamed
   *   project keys to a different tree by design.
   * @return a filesystem-safe single path segment - every character outside `[A-Za-z0-9._-]` is
   *   replaced, and the basename is truncated before the hash is joined.
   */
  fun of(projectRoot: File): String {
    val normalized = projectRoot.absoluteFile.normalize().path
    val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
    val hash = digest.joinToString("") { "%02x".format(it) }.take(HASH_CHARS)
    val base =
        projectRoot.name
            .map { if (it.isLetterOrDigit() || it == '.' || it == '_' || it == '-') it else '_' }
            .joinToString("")
            .take(MAX_BASENAME_CHARS)
            .ifEmpty { "project" }
    return "$base-$hash"
  }
}
