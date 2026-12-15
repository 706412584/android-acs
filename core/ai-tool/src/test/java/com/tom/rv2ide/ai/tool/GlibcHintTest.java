/*
 * This file is part of AndroidCodeStudio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** glibc 失败识别的真值表：典型 bionic/Termux 报错命中，普通失败不命中。 */
final class GlibcHintTest {

  @Test
  void detectsLibcAndGlibcVersionErrors() {
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "php -v",
            "/usr/bin/php: error while loading shared libraries: libc.so.6:"
                + " cannot open shared object file: No such file or directory"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "node -v",
            "/data/data/com.termux/files/usr/bin/node: /lib/x86_64-linux-gnu/libc.so.6:"
                + " version `GLIBC_2.38' not found (required by node)"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "./tool --version",
            "/system/bin/sh: ./tool: cannot execute binary file: Exec format error"));
  }

  @Test
  void detectsMissingAptOrPhpCommands() {
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "apt-get update", "/system/bin/sh: apt-get: not found"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "sudo apt install -y jq", "/system/bin/sh: apt: not found"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "php -r 'echo 1;'", "sh: php: not found"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "/usr/bin/foo --version", "sh: /usr/bin/foo: No such file or directory"));
    assertTrue(
        GlibcHint.looksLikeGlibcFailure(
            "sh -c 'apt-get install -y curl'", "apt-get: not found"));
  }

  @Test
  void ignoresOrdinaryFailures() {
    assertFalse(GlibcHint.looksLikeGlibcFailure("git log", "fatal: not a git repository"));
    assertFalse(GlibcHint.looksLikeGlibcFailure("false", "boom"));
    assertFalse(
        GlibcHint.looksLikeGlibcFailure(
            "ls missing.txt", "ls: missing.txt: No such file or directory"));
    assertFalse(GlibcHint.looksLikeGlibcFailure("adapter --help", "adapter: not found"));
    assertFalse(GlibcHint.looksLikeGlibcFailure("git clone repo", "git: command not found"));
    assertFalse(GlibcHint.looksLikeGlibcFailure(null, null));
    assertFalse(GlibcHint.looksLikeGlibcFailure("", ""));
  }

  @Test
  void suggestionMentionsUbuntuBackendAndParameter() {
    String hint = GlibcHint.suggestion();
    assertTrue(hint.contains("glibc"), hint);
    assertTrue(hint.contains("Ubuntu"), hint);
    assertTrue(hint.contains("backend=ubuntu"), hint);
  }
}
