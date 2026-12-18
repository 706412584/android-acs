/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 *
 *  AndroidIDE is distributed in the hope that it will be useful,
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *  GNU General Public License for more details.
 *
 *  You should have received a copy of the GNU General Public License
 *   along with AndroidIDE.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.utils

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PathTraversalTest {
  private val baseDir = File("/project/root")
  private val nulCharacter = 0.toChar()

  @JvmField @Rule val tempFolder = TemporaryFolder()

  private fun createSymlinkOrSkip(link: Path, target: Path) {
    try {
      Files.createSymbolicLink(link, target)
    } catch (e: Exception) {
      Assume.assumeNoException("Cannot create symlink on this filesystem", e)
    }
  }

  @Test
  fun `plain relative path resolves inside base`() {
    val resolved = resolveWithinDirectory(baseDir, "src/Main.kt")
    assertEquals(File(baseDir, "src/Main.kt").absoluteFile, resolved)
  }

  @Test
  fun `literal dot-dot is rejected`() {
    assertNull(resolveWithinDirectory(baseDir, "../../etc/passwd"))
  }

  @Test
  fun `empty relative path is rejected instead of resolving to baseDir itself`() {
    assertNull(resolveWithinDirectory(baseDir, ""))
  }

  @Test
  fun `a path that normalizes to baseDir itself is rejected`() {
    assertNull(resolveWithinDirectory(baseDir, "."))
    assertNull(resolveWithinDirectory(baseDir, "./"))
  }

  @Test
  fun `dot-dot buried in the middle of a path is rejected`() {
    assertNull(resolveWithinDirectory(baseDir, "foo/../../etc/passwd"))
  }

  @Test
  fun `leading slash is rejected`() {
    assertNull(resolveWithinDirectory(baseDir, "/etc/passwd"))
  }

  @Test
  fun `leading backslash is rejected`() {
    assertNull(resolveWithinDirectory(baseDir, "\\Windows\\System32"))
  }

  @Test
  fun `embedded NUL character is rejected instead of throwing`() {
    assertNull(resolveWithinDirectory(baseDir, "foo" + nulCharacter + ".txt"))
  }

  @Test
  fun `a filename containing dot-dot is resolved, not rejected`() {
    assertEquals(
        File(baseDir, "notes..txt").absoluteFile, resolveWithinDirectory(baseDir, "notes..txt"))
    assertEquals(
        File(baseDir, "a..b/c.kt").absoluteFile, resolveWithinDirectory(baseDir, "a..b/c.kt"))
    assertEquals(
        File(baseDir, "....gitignore").absoluteFile,
        resolveWithinDirectory(baseDir, "....gitignore"))
  }

  @Test
  fun `a dot-dot segment is rejected wherever it appears`() {
    assertNull(resolveWithinDirectory(baseDir, ".."))
    assertNull(resolveWithinDirectory(baseDir, "../x"))
    assertNull(resolveWithinDirectory(baseDir, "a/../b"))
    assertNull(resolveWithinDirectory(baseDir, "a/.."))
    assertNull(resolveWithinDirectory(baseDir, "a\\..\\b"))
  }

  @Test
  fun `a double-encoded dot-dot is an ordinary filename`() {
    assertEquals(
        File(baseDir, "%2e%2e/x").absoluteFile, resolveWithinDirectory(baseDir, "%2e%2e/x"))
  }

  @Test
  fun `multi-segment path resolves and normalizes redundant separators`() {
    assertEquals(
        File(baseDir, "app/src/main/Main.kt").absoluteFile,
        resolveWithinDirectory(baseDir, "app//src/./main/Main.kt"))
    assertEquals(
        File(baseDir, "app/src/main/Main.kt").absoluteFile,
        resolveWithinDirectory(baseDir, "app/src/main/Main.kt"))
  }

  @Test
  fun `plain file inside a real base directory still resolves`() {
    val root = tempFolder.newFolder("real-project")
    File(root, "src").mkdirs()
    val target = File(root, "src/Main.kt").apply { writeText("fun main() {}") }

    val resolved = resolveWithinDirectory(root, "src/Main.kt")
    assertEquals(target.canonicalFile, resolved?.canonicalFile)
  }

  @Test
  fun `symlink inside base pointing outside it is rejected`() {
    val root = tempFolder.newFolder("real-project")
    val outside = tempFolder.newFolder("outside")
    File(outside, "secret.txt").writeText("secret")

    createSymlinkOrSkip(File(root, "evil").toPath(), outside.toPath())

    assertNull(resolveWithinDirectory(root, "evil/secret.txt"))
  }

  @Test
  fun `a base that cannot be resolved refuses everything as unverifiable`() {
    val root = tempFolder.newFolder("unresolvable-root")
    val base = File(root, "base").apply { mkdirs() }
    val resolver = ContainedPathResolver(base)
    assertTrue(resolver.resolve("child.txt") is ContainedPathResolver.Resolution.Contained)

    root.setExecutable(false, false)
    try {
      val reallyUnresolvable =
          try {
            base.toPath().toRealPath()
            false
          } catch (_: IOException) {
            true
          }
      Assume.assumeTrue(
          "This environment still resolves a base under a non-traversable parent",
          reallyUnresolvable)

      assertTrue(
          resolver.resolve("child.txt") is ContainedPathResolver.Resolution.Unverifiable)
      assertTrue(
          ContainedPathResolver(base).resolve("child.txt")
              is ContainedPathResolver.Resolution.Unverifiable)
    } finally {
      root.setExecutable(true, false)
    }
  }

  @Test
  fun `an intermediate entry that cannot be probed is unverifiable, not contained`() {
    val root = tempFolder.newFolder("opaque")
    val blocked = File(root, "blocked").apply { mkdirs() }
    Assume.assumeTrue(
        "This filesystem does not support POSIX permissions",
        Files.getFileAttributeView(blocked.toPath(), PosixFileAttributeView::class.java) != null)
    val originalPermissions = Files.getPosixFilePermissions(blocked.toPath())

    Files.setPosixFilePermissions(blocked.toPath(), emptySet())
    try {
      val probeDenied =
          try {
            Files.readAttributes(
                blocked.toPath().resolve("entry.txt"),
                BasicFileAttributes::class.java,
                LinkOption.NOFOLLOW_LINKS)
            false
          } catch (_: java.nio.file.NoSuchFileException) {
            false
          } catch (_: IOException) {
            true
          }
      Assume.assumeTrue(
          "This environment still probes entries under a mode-000 directory", probeDenied)

      assertTrue(
          ContainedPathResolver(root).resolve("blocked/entry.txt")
              is ContainedPathResolver.Resolution.Unverifiable)
    } finally {
      Files.setPosixFilePermissions(blocked.toPath(), originalPermissions)
    }
  }

  @Test
  fun `a symlink planted after the resolver was built is still caught`() {
    val root = tempFolder.newFolder("late-symlink")
    val base = File(root, "base")
    val resolver = ContainedPathResolver(base)

    val outside = File(root, "outside").apply { mkdirs() }
    File(outside, "secret.txt").writeText("secret")
    base.mkdirs()
    createSymlinkOrSkip(File(base, "link").toPath(), outside.toPath())

    assertTrue(
        resolver.resolve("link/secret.txt") is ContainedPathResolver.Resolution.Rejected)
  }

  @Test
  fun `an absent base beneath a symlinked ancestor resolves against its real location`() {
    val root = tempFolder.newFolder("absent-base")
    val outside = tempFolder.newFolder("absent-base-outside")
    createSymlinkOrSkip(File(root, "link").toPath(), outside.toPath())

    val resolution = ContainedPathResolver(File(root, "link/missing")).resolve("a.txt")

    assertTrue(resolution is ContainedPathResolver.Resolution.Contained)
    assertEquals(
        File(root, "link/missing/a.txt"),
        (resolution as ContainedPathResolver.Resolution.Contained).file)
  }

  @Test
  fun `an absent base and the same base created answer identically`() {
    val root = tempFolder.newFolder("symmetry")
    val outside = tempFolder.newFolder("symmetry-outside")
    createSymlinkOrSkip(File(root, "link").toPath(), outside.toPath())
    val base = File(root, "link/missing")
    val resolver = ContainedPathResolver(base)

    val whileAbsent = resolver.resolve("a.txt")
    Files.createDirectories(base.toPath())
    val onceCreated = resolver.resolve("a.txt")

    assertTrue(whileAbsent is ContainedPathResolver.Resolution.Contained)
    assertEquals(whileAbsent, onceCreated)
  }

  @Test
  fun `an absent base that is itself a dangling symlink is rejected`() {
    val root = tempFolder.newFolder("dangling-base")
    createSymlinkOrSkip(File(root, "base").toPath(), File(root, "not-yet").toPath())

    assertTrue(
        ContainedPathResolver(File(root, "base")).resolve("a.txt")
            is ContainedPathResolver.Resolution.Rejected)
  }

  @Test
  fun `an absent base beneath real ancestors still resolves`() {
    val root = tempFolder.newFolder("first-run")

    val resolution = ContainedPathResolver(File(root, "not/yet/created")).resolve("a.txt")

    assertTrue(resolution is ContainedPathResolver.Resolution.Contained)
    assertEquals(
        File(root, "not/yet/created/a.txt"),
        (resolution as ContainedPathResolver.Resolution.Contained).file)
  }

  @Test
  fun `a symlink loop above an absent base is unverifiable, not an escape`() {
    val root = tempFolder.newFolder("absent-loop")
    createSymlinkOrSkip(File(root, "loop-a").toPath(), File(root, "loop-b").toPath())
    createSymlinkOrSkip(File(root, "loop-b").toPath(), File(root, "loop-a").toPath())

    assertTrue(
        ContainedPathResolver(File(root, "loop-a/missing")).resolve("a.txt")
            is ContainedPathResolver.Resolution.Unverifiable)
  }

  @Test
  fun `a rejection at an existing symlink carries the lexical target`() {
    val root = tempFolder.newFolder("dangling-link")
    createSymlinkOrSkip(File(root, "link.txt").toPath(), File(root, "missing.txt").toPath())

    val resolution = ContainedPathResolver(root).resolve("link.txt")

    assertTrue(resolution is ContainedPathResolver.Resolution.Rejected)
    assertEquals(
        root.toPath().toAbsolutePath().normalize().resolve("link.txt"),
        (resolution as ContainedPathResolver.Resolution.Rejected).lexicalTarget)
  }

  @Test
  fun `a symlink loop is unverifiable, not an escape`() {
    val root = tempFolder.newFolder("loop")
    createSymlinkOrSkip(File(root, "loop-a").toPath(), File(root, "loop-b").toPath())
    createSymlinkOrSkip(File(root, "loop-b").toPath(), File(root, "loop-a").toPath())

    assertTrue(
        ContainedPathResolver(root).resolve("loop-a/file.txt")
            is ContainedPathResolver.Resolution.Unverifiable)
  }

  @Test
  fun `a lexical rejection carries no target`() {
    val resolution = ContainedPathResolver(baseDir).resolve("../x")

    assertTrue(resolution is ContainedPathResolver.Resolution.Rejected)
    assertNull((resolution as ContainedPathResolver.Resolution.Rejected).lexicalTarget)
  }

  @Test
  fun `a dot-dot segment is refused even when it normalizes back inside`() {
    assertNull(resolveWithinDirectory(baseDir, "a/../b.txt"))
  }

  @Test
  fun `namesBase accepts only relative spellings of the base itself`() {
    assertTrue(ContainedPathResolver.namesBase("."))
    assertTrue(ContainedPathResolver.namesBase("./"))
    assertTrue(ContainedPathResolver.namesBase(".\\"))
    assertFalse(ContainedPathResolver.namesBase("/"))
    assertFalse(ContainedPathResolver.namesBase("\\"))
    assertFalse(ContainedPathResolver.namesBase(""))
    assertFalse(ContainedPathResolver.namesBase("src"))
  }

  @Test
  fun `isLexicallyRejected flags empty absolute and traversal spellings`() {
    assertTrue(ContainedPathResolver.isLexicallyRejected(""))
    assertTrue(ContainedPathResolver.isLexicallyRejected("/x"))
    assertTrue(ContainedPathResolver.isLexicallyRejected("\\x"))
    assertTrue(ContainedPathResolver.isLexicallyRejected("a/../b"))
    assertFalse(ContainedPathResolver.isLexicallyRejected("a..b/c.kt"))
    assertFalse(ContainedPathResolver.isLexicallyRejected("src/Main.kt"))
  }
}
