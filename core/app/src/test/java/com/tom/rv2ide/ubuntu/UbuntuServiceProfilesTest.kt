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

package com.tom.rv2ide.ubuntu

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 服务模板列表合并与 services.json 解析/保存的纯逻辑测试。 */
class UbuntuServiceProfilesTest {

  @Rule @JvmField val tmp = TemporaryFolder()

  @Test
  fun builtInsContainExpectedProfiles() {
    val specs = UbuntuServiceProfiles.builtIns()
    assertEquals(listOf("redis", "nginx", "python-http"), specs.map { it.id })
    val byId = specs.associateBy { it.id }
    assertEquals(6379, byId.getValue("redis").port ?: -1)
    assertTrue(byId.getValue("redis").command.contains("redis-server --daemonize no"))
    assertTrue(byId.getValue("nginx").command.contains("nginx -g 'daemon off;'"))
    assertEquals(8000, byId.getValue("python-http").port ?: -1)
    assertTrue(byId.getValue("python-http").command.contains("-m http.server 8000"))
    assertTrue(specs.none { it.autoRestart })
  }

  @Test
  fun mergeKeepsBuiltInsFirstAndAppendsCustom() {
    val custom =
        listOf(
            UbuntuServiceSpec("redis", "被覆盖的 Redis", "other", 6379, false),
            UbuntuServiceSpec("worker", "Worker", "sleep 10", 9000, true),
            UbuntuServiceSpec("worker", "重复 Worker", "sleep 20", null, false),
        )
    val merged = UbuntuServiceProfiles.merge(UbuntuServiceProfiles.builtIns(), custom)
    assertEquals(listOf("redis", "nginx", "python-http", "worker"), merged.map { it.id })
    // 内置项优先，不被同名自定义项覆盖。
    assertEquals("Redis (6379)", merged.first { it.id == "redis" }.title)
    val worker = merged.first { it.id == "worker" }
    assertEquals("sleep 10", worker.command)
    assertEquals(9000, worker.port ?: -1)
    assertTrue(worker.autoRestart)
  }

  @Test
  fun parseJsonSupportsServicesObjectArrayAndMapForms() {
    val objectForm =
        UbuntuServiceProfiles.parseJson(
            """
            {"services": [
              {"id": "worker", "title": "Worker", "command": "sleep 10", "port": 9000, "autoRestart": true},
              {"id": "no-port", "command": "echo hi"},
              {"id": "bad-port", "command": "echo hi", "port": 70000},
              {"id": "bad-command", "command": ""}
            ]}
            """
                .trimIndent())
    assertEquals(listOf("worker", "no-port"), objectForm.map { it.id })
    assertTrue(objectForm[0].autoRestart)
    assertEquals(9000, objectForm[0].port ?: -1)
    assertNull(objectForm[1].port)
    assertEquals("no-port", objectForm[1].title)

    val arrayForm =
        UbuntuServiceProfiles.parseJson(
            """[{"id": "job", "command": "run", "port": "8080", "auto_restart": true}]""")
    assertEquals(1, arrayForm.size)
    assertEquals(8080, arrayForm[0].port ?: -1)
    assertTrue(arrayForm[0].autoRestart)

    val mapForm =
        UbuntuServiceProfiles.parseJson(
            """{"api": {"title": "API", "command": "python3 app.py", "port": 5000}}""")
    assertEquals(1, mapForm.size)
    assertEquals("api", mapForm[0].id)
    assertEquals("API", mapForm[0].title)

    assertTrue(UbuntuServiceProfiles.parseJson("not json").isEmpty())
    assertTrue(UbuntuServiceProfiles.parseJson("").isEmpty())
  }

  @Test
  fun jsonRoundTripAndCustomFileCrud() {
    val file = File(tmp.root, "ubuntu/services.json")
    val spec = UbuntuServiceSpec("worker", "Worker", "sleep 10", 9000, true)
    assertTrue(UbuntuServiceProfiles.saveCustom(file, spec))

    val loaded = UbuntuServiceProfiles.loadCustom(file)
    assertEquals(listOf(spec), loaded)
    assertEquals(loaded, UbuntuServiceProfiles.parseJson(UbuntuServiceProfiles.toJson(loaded)))

    // 覆盖同一 id 不会产生重复项。
    val updated = spec.copy(command = "sleep 20")
    assertTrue(UbuntuServiceProfiles.saveCustom(file, updated))
    assertEquals(listOf(updated), UbuntuServiceProfiles.loadCustom(file))

    // 内置 id 不可被自定义文件覆盖/删除。
    assertFalse(
        UbuntuServiceProfiles.saveCustom(
            file, UbuntuServiceSpec("redis", "Redis", "redis-server", 6379, false)))
    assertFalse(UbuntuServiceProfiles.removeCustom(file, "redis"))

    assertTrue(UbuntuServiceProfiles.removeCustom(file, "worker"))
    assertTrue(UbuntuServiceProfiles.loadCustom(file).isEmpty())
    assertFalse(UbuntuServiceProfiles.removeCustom(file, "worker"))
  }
}
