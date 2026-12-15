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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 组件目录解析/合并的纯逻辑测试。 */
class UbuntuComponentCatalogTest {

  @Test
  fun builtInsCoverRequestedStacks() {
    val components = UbuntuComponentCatalog.builtIns()
    val ids = components.map { it.id }
    assertEquals(
        listOf("python-data", "node", "web-lamp", "rust", "go", "devtools"),
        ids,
    )
    val byId = components.associateBy { it.id }
    assertTrue(byId.getValue("python-data").packages.containsAll(listOf("python3", "python3-pip", "python3-venv")))
    assertEquals(listOf("nodejs", "npm"), byId.getValue("node").packages)
    assertTrue(byId.getValue("web-lamp").packages.containsAll(listOf("nginx", "php-cli")))
    assertTrue(byId.getValue("rust").packages.containsAll(listOf("rustc", "cargo")))
    assertEquals(listOf("golang-go"), byId.getValue("go").packages)
    assertTrue(byId.getValue("devtools").packages.contains("ripgrep"))

    assertEquals(components, UbuntuComponentCatalog.list())
    assertNotNull(UbuntuComponentCatalog.get("node"))
    assertNull(UbuntuComponentCatalog.get("missing"))
  }

  @Test
  fun parseJsonSupportsComponentsObjectAndArrayWithPostCommands() {
    val objectForm =
        UbuntuComponentCatalog.parseJson(
            """
            {"components": [
              {
                "id": "python-data",
                "title": "Python",
                "description": "desc",
                "packages": ["python3", "python3-pip"],
                "postCommands": ["python3 -m pip --version"]
              },
              {"id": "node", "packages": "nodejs npm"},
              {"id": "bad-token", "packages": ["curl;rm"]},
              {"id": "no-packages", "packages": []},
              {"id": "empty-command", "packages": ["ok"], "postCommands": []}
            ]}
            """
                .trimIndent())
    assertEquals(listOf("python-data", "node", "empty-command"), objectForm.map { it.id })
    assertEquals(listOf("python3", "python3-pip"), objectForm[0].packages)
    assertEquals(listOf("python3 -m pip --version"), objectForm[0].postCommands)
    assertEquals(listOf("nodejs", "npm"), objectForm[1].packages)
    assertTrue(objectForm[1].postCommands.isEmpty())

    val arrayForm =
        UbuntuComponentCatalog.parseJson(
            """[{"id": "go", "description": "Go", "packages": ["golang-go"], "post_commands": ["go version"]}]""")
    assertEquals(1, arrayForm.size)
    assertEquals("go", arrayForm[0].title)
    assertEquals(listOf("go version"), arrayForm[0].postCommands)

    assertTrue(UbuntuComponentCatalog.parseJson("not json").isEmpty())
    assertTrue(UbuntuComponentCatalog.parseJson(null).isEmpty())
  }

  @Test
  fun mergeOverridesByIdInPlaceAndAppendsNewEntries() {
    val builtIns = UbuntuComponentCatalog.builtIns()
    val extra =
        listOf(
            UbuntuComponent("node", "Node 覆盖", "override", listOf("nodejs")),
            UbuntuComponent("custom", "Custom", "new", listOf("curl"), listOf("echo done")),
        )
    val merged = UbuntuComponentCatalog.merge(builtIns, extra)
    assertEquals(
        listOf("python-data", "node", "web-lamp", "rust", "go", "devtools", "custom"),
        merged.map { it.id },
    )
    assertEquals("Node 覆盖", merged.first { it.id == "node" }.title)
    assertEquals(listOf("nodejs"), merged.first { it.id == "node" }.packages)
    assertEquals(listOf("echo done"), merged.last().postCommands)
  }

  @Test
  fun installedComponentStateIsPurelyDerivedFromDpkg() {
    val python = UbuntuComponentCatalog.builtIns().first { it.id == "python-data" }
    val all = python.packages.toSet()
    assertTrue(python.isInstalled(all))
    assertFalse(python.isInstalled(all - "python3-venv"))
    assertFalse(python.isInstalled(emptySet()))
    assertFalse(UbuntuComponent("empty", "E", "E", emptyList()).isInstalled(all))
  }
}
