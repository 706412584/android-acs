/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.proot

/** 从 dpkg 的 status 分段读取已安装包。hold 也算已安装，但不能自动移除。 */
class DpkgStatus private constructor(val installed: Set<String>, val held: Set<String>) {
  companion object {
    fun parse(lines: Sequence<String>): DpkgStatus {
      val installed = linkedSetOf<String>()
      val held = mutableSetOf<String>()
      var pkg = ""
      var status = ""
      fun flush() {
        if (pkg.isNotEmpty() && status.endsWith(" ok installed")) {
          val base = pkg.substringBefore(':')
          installed.add(pkg)
          installed.add(base)
          if (status.startsWith("hold ")) held.add(base)
        }
        pkg = ""
        status = ""
      }
      for (line in lines) {
        when {
          line.isEmpty() -> flush()
          line.startsWith("Package:") -> pkg = line.substringAfter(':').trim()
          line.startsWith("Status:") -> status = line.substringAfter(':').trim()
        }
      }
      flush()
      return DpkgStatus(installed, held)
    }
  }
}
