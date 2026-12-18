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

package com.tom.rv2ide.quickbuild

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.tom.rv2ide.quickbuild.service.provision.InstalledPackages
import java.io.File
import java.security.MessageDigest

/**
 * PackageManager-backed [InstalledPackages] for the quick-build proxy-app installer.
 *
 * <p>Ported from CodeOnTheGo `QuickBuildInstallAdapters.kt`.
 */
class AndroidInstalledPackages(
  private val context: Context,
) : InstalledPackages {
  override fun uid(packageName: String): Int? =
      try {
        context.packageManager.getPackageUid(packageName, 0)
      } catch (e: PackageManager.NameNotFoundException) {
        null
      }

  override fun lastUpdateTime(packageName: String): Long? =
      try {
        context.packageManager.getPackageInfo(packageName, 0).lastUpdateTime
      } catch (e: PackageManager.NameNotFoundException) {
        null
      }

  override fun apkFile(packageName: String): File? =
      try {
        context.packageManager.getApplicationInfo(packageName, 0).sourceDir?.let(::File)
      } catch (e: PackageManager.NameNotFoundException) {
        null
      }

  override fun signingCertSha256(packageName: String): String? =
      try {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
          null
        } else {
          context.packageManager
              .getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
              .let(::currentSigningCertSha256)
        }
      } catch (e: PackageManager.NameNotFoundException) {
        null
      }

  override fun appComponentFactory(packageName: String): String? =
      try {
        context.packageManager.getApplicationInfo(packageName, 0).appComponentFactory
      } catch (e: PackageManager.NameNotFoundException) {
        null
      }
}

/**
 * Signing-cert digests for the same-app-id signature comparison: the same SHA-256 computed from
 * an installed package and from a built APK file, so the two sides compare like for like. An
 * install over a package already holding the applicationId proceeds only when the digests match,
 * so a third-party app is never clobbered.
 */
object ApkSigningCert {
  /**
   * SHA-256 of [apk]'s signing cert, or null when unreadable.
   *
   * Parses the APK Signing Block in-process first ([ApkSigningBlock]): `getPackageArchiveInfo`
   * parses in system_server, which cannot read app-private build trees (returns null on
   * Android 10). Falls back to PackageManager for v1-only signed archives.
   */
  fun sha256(
      context: Context,
      apk: File,
  ): String? {
    ApkSigningBlock.signingCertSha256(apk)?.let { return it }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    return runCatching {
      context.packageManager
          .getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
          ?.let(::currentSigningCertSha256)
    }.getOrNull()
  }
}

/**
 * The CURRENT cert: the newest rotation-history entry (its last element). Debug apps built on
 * device are single-signed with no rotation, so this is simply their one cert.
 */
@RequiresApi(Build.VERSION_CODES.P)
private fun currentSigningCertSha256(info: PackageInfo): String? {
  val signingInfo = info.signingInfo ?: return null
  val signers =
      if (signingInfo.hasMultipleSigners()) {
        signingInfo.apkContentsSigners
      } else {
        signingInfo.signingCertificateHistory
      }
  val cert = signers?.lastOrNull()?.toByteArray() ?: return null
  return MessageDigest.getInstance("SHA-256")
      .digest(cert)
      .joinToString("") { "%02x".format(it) }
}
