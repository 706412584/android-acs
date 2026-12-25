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
package com.tom.rv2ide.plugins.host

import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import org.appdevforall.codeonthego.plugins.PluginContext
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchExtension
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchRequest
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchResult
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginProjectSearchBridgeTest {

  private open class FakeSearchPlugin(
      private val impl: (ProjectSearchRequest) -> CompletableFuture<List<ProjectSearchSection>>,
  ) : ProjectSearchExtension {
    override fun initialize(context: PluginContext): Boolean = true

    override fun activate(): Boolean = true

    override fun deactivate(): Boolean = true

    override fun dispose() {}

    override fun searchProject(request: ProjectSearchRequest): CompletableFuture<List<ProjectSearchSection>> =
        impl(request)
  }

  private fun section(title: String) =
      ProjectSearchSection(
          title,
          listOf(
              ProjectSearchResult(
                  file = File("/tmp/a.txt"),
                  linePreview = "line",
                  matchText = "match",
                  startLine = 0,
                  startColumn = 0,
                  endLine = 0,
                  endColumn = 5,
              ),
          ),
      )

  private val request = ProjectSearchRequest("needle", listOf(File("/tmp")))

  @Test
  fun collectsCompletedSectionsAndIgnoresEmptyOnes() {
    val plugins =
        listOf(
            "p1" to FakeSearchPlugin { CompletableFuture.completedFuture(listOf(section("One"))) },
            "p2" to FakeSearchPlugin { CompletableFuture.completedFuture(emptyList()) },
        )

    val outcome = PluginProjectSearchBridge.queryPlugins(plugins, request, 2_000)

    assertEquals(listOf("One"), outcome.sections.map { it.title })
    assertTrue(outcome.failedPluginIds.isEmpty())
  }

  @Test
  fun syncThrowAndExceptionalFutureAreIsolated() {
    val failed = mutableListOf<String>()
    val plugins =
        listOf(
            "throws" to FakeSearchPlugin { throw IllegalStateException("sync") },
            "fails" to
                FakeSearchPlugin {
                  CompletableFuture<List<ProjectSearchSection>>().apply {
                    completeExceptionally(IllegalStateException("async"))
                  }
                },
            "ok" to FakeSearchPlugin { CompletableFuture.completedFuture(listOf(section("Ok"))) },
        )

    val outcome =
        PluginProjectSearchBridge.queryPlugins(plugins, request, 2_000) { failed += it }

    assertEquals(listOf("Ok"), outcome.sections.map { it.title })
    assertEquals(setOf("throws", "fails"), outcome.failedPluginIds.toSet())
    assertEquals(setOf("throws", "fails"), failed.toSet())
  }

  @Test
  fun lateFutureAfterTimeoutIsDropped() {
    val plugins =
        listOf(
            "slow" to
                FakeSearchPlugin {
                  CompletableFuture.supplyAsync {
                    Thread.sleep(500)
                    listOf(section("Late"))
                  }
                },
        )

    val outcome = PluginProjectSearchBridge.queryPlugins(plugins, request, 50)

    assertTrue(outcome.sections.isEmpty())
  }

  @Test
  fun nullSectionAndNullElementsAreFiltered() {
    val nullSection = null as ProjectSearchSection?
    val plugins =
        listOf(
            "nulls" to
                FakeSearchPlugin {
                  @Suppress("UNCHECKED_CAST")
                  CompletableFuture.completedFuture(
                      listOfNotNull(nullSection, section("Kept"))
                  )
                },
        )

    val outcome = PluginProjectSearchBridge.queryPlugins(plugins, request, 2_000)
    assertEquals(listOf("Kept"), outcome.sections.map { it.title })
  }

  @Test
  fun startCallsSearchProjectOnCallingThreadAndAwaitCollectsResults() {
    var searchThread: Thread? = null
    val caller = Thread.currentThread()
    val plugins =
        listOf(
            "p" to
                FakeSearchPlugin {
                  searchThread = Thread.currentThread()
                  CompletableFuture.completedFuture(listOf(section("Async")))
                },
        )

    val pending = PluginProjectSearchBridge.startPlugins(plugins, request)

    assertTrue(pending.hasWork)
    assertEquals(caller, searchThread)
    assertEquals(listOf("Async"), pending.await(2_000).sections.map { it.title })
  }

  @Test
  fun startWithoutPluginsHasNoWork() {
    val pending = PluginProjectSearchBridge.startPlugins(emptyList(), request)
    assertTrue(!pending.hasWork)
    assertTrue(pending.await(1_000).sections.isEmpty())
  }

  @Test
  fun nullFutureIsIsolatedAndReported() {
    val failed = mutableListOf<String>()
    val plugins =
        listOf(
            "null" to
                FakeSearchPlugin {
                  @Suppress("UNCHECKED_CAST")
                  null as CompletableFuture<List<ProjectSearchSection>>
                },
        )
    val pending = PluginProjectSearchBridge.startPlugins(plugins, request) { failed += it }

    val outcome = pending.await(1_000)

    assertTrue(outcome.sections.isEmpty())
    assertEquals(listOf("null"), outcome.failedPluginIds)
    assertEquals(listOf("null"), failed)
  }
}
