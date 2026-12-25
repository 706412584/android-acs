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

import java.util.Collections
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchExtension
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchRequest
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchSection
import org.appdevforall.codeonthego.plugins.manager.core.PluginManager
import org.slf4j.LoggerFactory

/**
 * 01 P2：`ProjectSearchExtension` 宿主桥。
 *
 * <p>在 UI 线程启动各插件的 `searchProject(request)`（契约要求不得阻塞），在给定总超时内
 * 等待全部 future；超时仍未完成的 future 结果丢弃；单个插件抛错/异常完成只记录并回调
 * [onFailure]（调用方通常转给 `PluginManager.recordPluginCrash`），不贡献分区也不影响其它插件。
 *
 * <p>返回的 [ProjectSearchSection] 列表由调用方追加到内置搜索结果之后（ACS 当前搜索面板
 * 是扁平 `Map<File, List<SearchResult>>`，接入分区展示属 UI 会话工作；本类只做数据层聚合）。
 */
object PluginProjectSearchBridge {

  private val log = LoggerFactory.getLogger(PluginProjectSearchBridge::class.java)

  /** 等待插件搜索的总超时（CoGo 同一取值）。 */
  const val DEFAULT_TIMEOUT_MS = 5_000L

  /**
   * @property sections 按时限完成且非空的插件分区（保持插件顺序）
   * @property failedPluginIds 同步抛错或异常完成的插件 ID
   */
  data class Outcome(
      val sections: List<ProjectSearchSection>,
      val failedPluginIds: List<String>,
  )

  /**
   * 由 [start]/[startPlugins] 启动后的待聚合句柄。
   *
   * <p>把「在调用线程启动各插件的 searchProject」与「在后台线程等待 future」拆开：
   * 契约要求 `searchProject` 在 UI 线程调用，但等待最多 5 秒不能阻塞 UI。
   * [await] 可在任意线程调用一次并返回 [Outcome]。
   */
  class Pending internal constructor(
      private val started: List<Pair<String, CompletableFuture<List<ProjectSearchSection>>>>,
      private val failed: MutableList<String>,
      private val onFailure: (String) -> Unit,
  ) {
    /** 有已启动或同步失败的插件（调用方据此避免无意义的等待）。 */
    val hasWork: Boolean
      get() = started.isNotEmpty() || synchronized(failed) { failed.isNotEmpty() }

    fun await(timeoutMs: Long = DEFAULT_TIMEOUT_MS): Outcome {
      if (started.isEmpty()) {
        val failedIds = synchronized(failed) { failed.toList() }
        failedIds.forEach(onFailure)
        return Outcome(emptyList(), failedIds)
      }

      try {
        CompletableFuture.allOf(*started.map { it.second }.toTypedArray())
            .get(timeoutMs.coerceAtLeast(1), TimeUnit.MILLISECONDS)
      } catch (e: TimeoutException) {
        log.warn("Timed out after {}ms waiting for plugin project search", timeoutMs)
      } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
      } catch (e: ExecutionException) {
        log.warn("Failed to collect plugin project search results", e.cause ?: e)
      }

      val sections = mutableListOf<ProjectSearchSection>()
      for ((_, future) in started) {
        if (!future.isDone || future.isCompletedExceptionally || future.isCancelled) continue
        val value =
            try {
              future.getNow(emptyList())
            } catch (t: Throwable) {
              null
            }
        if (value.isNullOrEmpty()) continue
        // Java 插件可能返回 null 分区/元素，宿主侧过滤而不是抛 NPE。
        sections += value.filterNotNull()
      }

      val failedIds = synchronized(failed) { failed.toList() }
      failedIds.forEach(onFailure)
      return Outcome(sections, failedIds)
    }
  }

  /**
   * 在调用线程（UI 线程）启动已启用插件的 searchProject，立即返回待聚合句柄。
   *
   * @param onFailure 每个失败插件回调一次（可能在任意线程被调用——异常完成回调线程）
   */
  @JvmStatic
  @JvmOverloads
  fun start(
      manager: PluginManager?,
      request: ProjectSearchRequest,
      onFailure: (String) -> Unit = {},
  ): Pending {
    val mgr = manager
        ?: return Pending(emptyList(), Collections.synchronizedList(mutableListOf()), onFailure)
    val extensions = mgr.getEnabledProjectSearchExtensions()
    val labeled =
        extensions.map { extension ->
          val id =
              runCatching { mgr.getPluginIdForInstance(extension) }.getOrNull()
                  ?: extension.javaClass.name
          id to extension
        }
    return startPlugins(labeled, request, onFailure)
  }

  /** 对给定的 (pluginId, extension) 列表启动搜索（不等待）。 */
  @JvmStatic
  @JvmOverloads
  fun startPlugins(
      plugins: List<Pair<String, ProjectSearchExtension>>,
      request: ProjectSearchRequest,
      onFailure: (String) -> Unit = {},
  ): Pending {
    val failed = Collections.synchronizedList(mutableListOf<String>())
    val started = mutableListOf<Pair<String, CompletableFuture<List<ProjectSearchSection>>>>()
    for ((pluginId, extension) in plugins) {
      val future =
          try {
            extension.searchProject(request)
          } catch (t: Throwable) {
            log.warn("Project search plugin '{}' threw", pluginId, t)
            failed += pluginId
            continue
          }
      if (future == null) {
        // Java 插件可能返回 null；不要让它从 start() 抛到 UI 线程。
        log.warn("Project search plugin '{}' returned null future", pluginId)
        failed += pluginId
        continue
      }
      val guarded =
          future.exceptionally { error ->
            log.warn("Project search plugin '{}' failed", pluginId, error)
            failed += pluginId
            emptyList()
          }
      started += pluginId to guarded
    }
    return Pending(started, failed, onFailure)
  }

  /**
   * 查询当前已启用插件的搜索扩展（同步等待，调用方不在 UI 线程时使用）。
   *
   * @param onFailure 每个失败插件回调一次（可能在任意线程被调用——异常完成回调线程）
   */
  @JvmStatic
  @JvmOverloads
  fun query(
      manager: PluginManager?,
      request: ProjectSearchRequest,
      timeoutMs: Long = DEFAULT_TIMEOUT_MS,
      onFailure: (String) -> Unit = {},
  ): Outcome = start(manager, request, onFailure).await(timeoutMs)

  /**
   * 对给定的 (pluginId, extension) 列表执行搜索聚合；便于测试与不依赖单例的调用方。
   */
  @JvmStatic
  @JvmOverloads
  fun queryPlugins(
      plugins: List<Pair<String, ProjectSearchExtension>>,
      request: ProjectSearchRequest,
      timeoutMs: Long = DEFAULT_TIMEOUT_MS,
      onFailure: (String) -> Unit = {},
  ): Outcome = startPlugins(plugins, request, onFailure).await(timeoutMs)
}
