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
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Deletes [dir] and everything in it without following symlinks, so a link inside never leads the
 * deletion out of [dir]. A file that cannot be deleted is skipped, not fatal.
 *
 * <p>Ported from CodeOnTheGo (appdevforall/CodeOnTheGo) `DeleteWithoutFollowingLinks.kt`.
 *
 * @return whether [dir] is gone.
 */
internal fun deleteWithoutFollowingLinks(dir: File): Boolean {
  val start = dir.toPath()
  if (Files.notExists(start, LinkOption.NOFOLLOW_LINKS)) return true
  try {
    Files.walkFileTree(
        start,
        object : SimpleFileVisitor<Path>() {
          override fun visitFile(
              file: Path,
              attrs: BasicFileAttributes,
          ): FileVisitResult {
            deleteQuietly(file)
            return FileVisitResult.CONTINUE
          }

          override fun visitFileFailed(
              file: Path,
              exc: IOException,
          ): FileVisitResult = FileVisitResult.CONTINUE

          override fun postVisitDirectory(
              dir: Path,
              exc: IOException?,
          ): FileVisitResult {
            deleteQuietly(dir)
            return FileVisitResult.CONTINUE
          }
        },
    )
  } catch (e: IOException) {
    return false
  }
  return Files.notExists(start, LinkOption.NOFOLLOW_LINKS)
}

private fun deleteQuietly(path: Path) {
  try {
    Files.deleteIfExists(path)
  } catch (e: IOException) {
    // Left in place; the folder holding it stays too.
  }
}
