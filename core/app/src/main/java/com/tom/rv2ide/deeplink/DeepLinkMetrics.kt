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
package com.tom.rv2ide.deeplink

import org.slf4j.LoggerFactory

/** 深链携带的最深目标层级。 */
enum class DeepLinkDepth {
  UNKNOWN,
  PROJECT,
  FILE,
  LINE,
  COLUMN,
}

/** 深链如何命名项目：按名或通配符（当前项目）。 */
enum class DeepLinkSelector {
  NAME,
  CURRENT,
}

/** 深链处理结果（终态）。 */
enum class DeepLinkOutcome {
  RECEIVED,
  SETUP_INCOMPLETE,
  INVALID_LINK,
  PROJECT_NOT_FOUND,
  PROJECT_UNVERIFIABLE,
  NO_PROJECT_OPEN,
}

/**
 * 一条深链埋点。只包含枚举、项目名 hash 与时间戳，**不**包含原始项目名或文件路径。
 */
data class DeepLinkMetric(
    val depth: DeepLinkDepth,
    val outcome: DeepLinkOutcome,
    val selector: DeepLinkSelector,
    val projectNameHash: Long?,
    val timestamp: Long,
)

/** 埋点出口；默认写日志，测试可替换。 */
fun interface DeepLinkMetricsSink {
  fun record(metric: DeepLinkMetric)
}

/** 默认出口：SLF4J info 一行键值，不输出原始项目名或路径。 */
object LogDeepLinkMetricsSink : DeepLinkMetricsSink {
  private val log = LoggerFactory.getLogger("DeepLinkMetrics")

  override fun record(metric: DeepLinkMetric) {
    log.info(
        "deeplink outcome={} depth={} selector={} project_hash={} timestamp={}",
        metric.outcome,
        metric.depth,
        metric.selector,
        metric.projectNameHash,
        metric.timestamp,
    )
  }
}

/**
 * 深链埋点入口（移植自 CoGo 的 `DeepLinkMetrics`）。
 *
 * <p>写入线程安全：`sink` 用 `@Volatile` 切换，测试用 [resetForTest] 还原。
 */
object DeepLinkMetrics {

  @Volatile
  var sink: DeepLinkMetricsSink = LogDeepLinkMetricsSink

  /** 由请求推导深度；null 表示没有可解析的请求（例如非法链接）。 */
  fun depthOf(request: DeepLinkRequest?): DeepLinkDepth {
    val file = request?.fileRequest ?: return if (request == null) DeepLinkDepth.UNKNOWN else DeepLinkDepth.PROJECT
    return when {
      file.lineRaw == null && file.columnRaw == null -> DeepLinkDepth.FILE
      file.columnRaw == null -> DeepLinkDepth.LINE
      else -> DeepLinkDepth.COLUMN
    }
  }

  /** 由请求推导 selector；非法链接按 NAME 计。 */
  fun selectorOf(request: DeepLinkRequest?): DeepLinkSelector =
      if (request?.isCurrentProject == true) DeepLinkSelector.CURRENT else DeepLinkSelector.NAME

  /** 记录一条带请求上下文的埋点。 */
  fun record(
      request: DeepLinkRequest?,
      outcome: DeepLinkOutcome,
      now: Long = System.currentTimeMillis(),
  ) {
    val hash =
        if (request == null || request.isCurrentProject) null
        else request.projectName.hashCode().toLong()
    sink.record(
        DeepLinkMetric(
            depth = depthOf(request),
            outcome = outcome,
            selector = selectorOf(request),
            projectNameHash = hash,
            timestamp = now,
        ))
  }

  /** 记录没有可解析请求的终态（如非法链接 / 初始化未完成）。 */
  fun recordWithoutRequest(
      outcome: DeepLinkOutcome,
      now: Long = System.currentTimeMillis(),
  ) {
    sink.record(
        DeepLinkMetric(
            depth = DeepLinkDepth.UNKNOWN,
            outcome = outcome,
            selector = DeepLinkSelector.NAME,
            projectNameHash = null,
            timestamp = now,
        ))
  }

  /** 仅供测试：把出口还原为默认日志实现。 */
  fun resetForTest() {
    sink = LogDeepLinkMetricsSink
  }
}
