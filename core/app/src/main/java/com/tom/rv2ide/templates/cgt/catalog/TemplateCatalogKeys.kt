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

package com.tom.rv2ide.templates.cgt.catalog

/**
 * 远程模板目录的内置签名公钥（06 阶段 3）。
 *
 * <p>ECDSA P-256 / `SHA256withECDSA`（minSdk 26 起由 Conscrypt 提供）。私钥不随仓库分发，
 * 保存在发布机的密钥目录（`D:/android/keys/template-catalog-signing-private.pem`）。
 *
 * <p>签名对象是 [TemplateCatalog.canonicalBytesForSignature]：
 * ```
 * openssl dgst -sha256 -sign template-catalog-signing-private.pem -out sig.bin canonical.json
 * base64 -w0 sig.bin   # 写入 catalog.json 的 "signature" 字段
 * ```
 */
object TemplateCatalogKeys {
  const val KEY_ID = "acs-templates-v1"

  /** Base64 编码的 X.509 SubjectPublicKeyInfo。 */
  const val PUBLIC_KEY_BASE64 =
      "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE+hL14qAc2EgEZqGitEsgomrZcdR8" +
          "qcxAPpNZAGZrmbIAmrE+1LSdYVPwOhDy1jA+YOoc+Kcd9Y8fnhfCyH1R3A=="

  val PUBLIC_KEYS: Map<String, String> = mapOf(KEY_ID to PUBLIC_KEY_BASE64)
}
