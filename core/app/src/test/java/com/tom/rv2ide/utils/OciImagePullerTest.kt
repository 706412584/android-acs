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

package com.tom.rv2ide.utils

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** OCI 镜像引用解析、平台选择、路径安全与 whiteout。 */
class OciImagePullerTest {

  @get:Rule val temp = TemporaryFolder()

  private val sha = "a".repeat(64)

  @Test
  fun parseImageRefDefaultsToDockerHubLibrary() {
    val ref = OciImagePuller.parseImageRef("ubuntu:24.04")
    assertNotNull(ref)
    assertEquals("docker.io", ref!!.registry)
    assertEquals("library/ubuntu", ref.repository)
    assertEquals("24.04", ref.tag)
    assertEquals("24.04", ref.reference)
    assertEquals("registry-1.docker.io", ref.apiHost)
    assertNull(ref.digest)

    val latest = OciImagePuller.parseImageRef("ubuntu")!!
    assertEquals("docker.io", latest.registry)
    assertEquals("library/ubuntu", latest.repository)
    assertEquals("latest", latest.tag)

    val namespace = OciImagePuller.parseImageRef("library/alpine:3.19")!!
    assertEquals("docker.io", namespace.registry)
    assertEquals("library/alpine", namespace.repository)
    assertEquals("3.19", namespace.tag)

    val user = OciImagePuller.parseImageRef("someone/app:v1")!!
    assertEquals("docker.io", user.registry)
    assertEquals("someone/app", user.repository)
    assertEquals("v1", user.tag)
  }

  @Test
  fun parseImageRefHandlesRegistriesWithPortsAndDigests() {
    val ghcr = OciImagePuller.parseImageRef("ghcr.io/owner/repo:latest")!!
    assertEquals("ghcr.io", ghcr.registry)
    assertEquals("owner/repo", ghcr.repository)
    assertEquals("latest", ghcr.tag)

    val local = OciImagePuller.parseImageRef("localhost:5000/foo/bar")!!
    assertEquals("localhost:5000", local.registry)
    assertEquals("foo/bar", local.repository)
    assertEquals("latest", local.tag)

    val digest = "sha256:$sha"
    val pinned = OciImagePuller.parseImageRef("registry.example.com/repo@$digest")!!
    assertEquals("registry.example.com", pinned.registry)
    assertEquals("repo", pinned.repository)
    assertEquals(digest, pinned.digest)
    assertEquals(digest, pinned.reference)
  }

  @Test
  fun parseImageRefRejectsInvalidInputs() {
    assertNull(OciImagePuller.parseImageRef(""))
    assertNull(OciImagePuller.parseImageRef("   "))
    assertNull(OciImagePuller.parseImageRef("ubuntu:"))
    assertNull(OciImagePuller.parseImageRef("has space:tag"))
    assertNull(OciImagePuller.parseImageRef("../evil:tag"))
    assertNull(OciImagePuller.parseImageRef("/absolute:tag"))
    assertNull(OciImagePuller.parseImageRef("ubuntu@sha256:1234"))
    assertNull(OciImagePuller.parseImageRef("ubuntu@md5:abc"))
  }

  @Test
  fun parseBearerChallengeExtractsParameters() {
    val challenge =
        OciImagePuller.parseBearerChallenge(
            "Bearer realm=\"https://auth.docker.io/token\",service=\"registry.docker.io\"," +
                "scope=\"repository:library/alpine:pull\"")
    assertNotNull(challenge)
    assertEquals("https://auth.docker.io/token", challenge!!.realm)
    assertEquals("registry.docker.io", challenge.service)
    assertEquals("repository:library/alpine:pull", challenge.scope)
    assertNull(OciImagePuller.parseBearerChallenge("Basic realm=\"x\""))
    assertNull(OciImagePuller.parseBearerChallenge(null))
  }

  @Test
  fun selectManifestPlatformPicksMatchingArchitectureAndVariant() {
    val list =
        """
        {"manifests":[
          {"digest":"sha256:amd","mediaType":"m","platform":{"architecture":"amd64","os":"linux"}},
          {"digest":"sha256:arm64","mediaType":"m","platform":{"architecture":"arm64","os":"linux","variant":"v8"}},
          {"digest":"sha256:armv6","mediaType":"m","platform":{"architecture":"arm","os":"linux","variant":"v6"}},
          {"digest":"sha256:armv7","mediaType":"m","platform":{"architecture":"arm","os":"linux","variant":"v7"}}
        ]}
        """
            .trimIndent()
    assertEquals("sha256:arm64", OciImagePuller.selectManifestPlatform(list, "arm64")?.digest)
    assertEquals("sha256:armv7", OciImagePuller.selectManifestPlatform(list, "armhf")?.digest)
    assertNull(OciImagePuller.selectManifestPlatform(list, "mips64"))
    assertNull(OciImagePuller.selectManifestPlatform("not json", "arm64"))
    assertNull(OciImagePuller.selectManifestPlatform("{}", "arm64"))
  }

  @Test
  fun selectManifestPlatformFallsBackWhenPreferredVariantMissing() {
    val list =
        """
        {"manifests":[
          {"digest":"sha256:armv6","platform":{"architecture":"arm","os":"linux","variant":"v6"}}
        ]}
        """
            .trimIndent()
    assertEquals("sha256:armv6", OciImagePuller.selectManifestPlatform(list, "armhf")?.digest)
  }

  @Test
  fun normalizeEntryPathStripsLeadingSegmentsAndRejectsTraversal() {
    assertEquals("etc/passwd", OciImagePuller.normalizeEntryPath("./etc/passwd"))
    assertEquals("etc/passwd", OciImagePuller.normalizeEntryPath("/etc/passwd"))
    assertEquals("a/b", OciImagePuller.normalizeEntryPath("a//./b"))
    assertNull(OciImagePuller.normalizeEntryPath("../etc/passwd"))
    assertNull(OciImagePuller.normalizeEntryPath("a/../../b"))
    assertNull(OciImagePuller.normalizeEntryPath(""))
    assertNull(OciImagePuller.normalizeEntryPath("."))
    assertNull(OciImagePuller.normalizeEntryPath("a\u0000b"))
  }

  @Test
  fun applyWhiteoutDeletesFilesAndClearsOpaqueDirectories() {
    val staging = temp.newFolder("staging")
    File(staging, "etc").mkdirs()
    File(staging, "etc/config").writeText("old")
    File(staging, "etc/keep").writeText("keep")
    File(staging, "dir/opaque").mkdirs()
    File(staging, "dir/opaque/a.txt").writeText("a")
    File(staging, "dir/opaque/sub").mkdirs()
    File(staging, "dir/opaque/sub/b.txt").writeText("b")

    assertTrue(OciImagePuller.applyWhiteout(staging, "etc/.wh.config"))
    assertFalse(File(staging, "etc/config").exists())
    assertTrue(File(staging, "etc/keep").isFile)

    assertTrue(OciImagePuller.applyWhiteout(staging, "dir/opaque/.wh..wh..opq"))
    assertTrue(File(staging, "dir/opaque").isDirectory)
    assertEquals(0, File(staging, "dir/opaque").listFiles()?.size ?: 0)

    assertEquals(2, OciImagePuller.applyWhiteouts(staging, listOf("etc/.wh.keep", "etc/.wh.keep")))
    assertFalse(File(staging, "etc/keep").exists())
    assertFalse(OciImagePuller.applyWhiteout(staging, "../.wh.evil"))
    assertFalse(OciImagePuller.applyWhiteout(staging, "etc/not-a-whiteout"))
  }

  @Test
  fun digestHelpersMatchKnownSha256() {
    val abc = "abc".toByteArray(Charsets.UTF_8)
    assertEquals(
        "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
        OciImagePuller.sha256Hex(abc),
    )
    assertTrue(
        OciImagePuller.verifyDigest(
            abc, "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"))
    assertFalse(OciImagePuller.verifyDigest(abc, "sha256:$sha"))
    assertFalse(OciImagePuller.verifyDigest(abc, "md5:abc"))
  }
}
