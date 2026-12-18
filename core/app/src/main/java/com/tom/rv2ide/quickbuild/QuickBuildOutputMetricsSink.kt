package com.tom.rv2ide.quickbuild

import com.tom.rv2ide.quickbuild.domain.ChangedFiles
import com.tom.rv2ide.quickbuild.domain.classify.BuildRoute
import com.tom.rv2ide.quickbuild.domain.classify.InvalidationReason
import com.tom.rv2ide.quickbuild.domain.reload.BuildOutcome
import com.tom.rv2ide.quickbuild.domain.telemetry.E2eTimeline
import com.tom.rv2ide.quickbuild.domain.telemetry.QuickBuildMetricsSink

/**
 * Puts each landed build's stage timings in the Build Output pane (ADFA-4128).
 *
 * The timings ride the metrics port rather than the session status: [E2eTimeline] is the only
 * type that carries the per-stage split, and it reaches the app layer here. Everything else on
 * this port is a statistic with no place in a log the user reads, so it is dropped.
 *
 * @property narrator where the rendered line goes.
 */
class QuickBuildOutputMetricsSink(
	private val narrator: QuickBuildOutputNarrator,
) : QuickBuildMetricsSink {
	override fun onReloadTimeline(timeline: E2eTimeline) = narrator.narrate(timeline)

	override fun onSessionStarted() = Unit

	override fun onBuildStarted(
		buildId: Long,
		route: BuildRoute,
		changes: ChangedFiles,
	) = Unit

	override fun onBuildFinished(
		buildId: Long,
		outcome: BuildOutcome,
	) = Unit

	override fun onInvalidation(reason: InvalidationReason) = Unit

	override fun onProxyAppRebuild(
		isSuccess: Boolean,
		durationMillis: Long,
		relaunchOk: Boolean?,
		toRunningMillis: Long?,
	) = Unit
}
