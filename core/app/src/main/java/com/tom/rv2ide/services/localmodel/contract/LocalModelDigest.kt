package com.tom.rv2ide.services.localmodel.contract

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException

internal fun localModelSha256(file: File, cancelled: () -> Boolean = { false }): String {
  val digest = MessageDigest.getInstance("SHA-256")
  file.inputStream().use { input ->
    val buffer = ByteArray(128 * 1024)
    while (true) {
      if (cancelled()) throw CancellationException()
      val count = input.read(buffer)
      if (count < 0) break
      digest.update(buffer, 0, count)
    }
  }
  return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
