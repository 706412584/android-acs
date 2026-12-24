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
package com.tom.rv2ide.activities

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.tom.rv2ide.R
import com.tom.rv2ide.app.EdgeToEdgeIDEActivity
import com.tom.rv2ide.documentation.OffDeviceRequests
import com.tom.rv2ide.plugins.publish.PluginReview
import com.tom.rv2ide.ui.WorkspacePage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 插件审核页（维护者）：上游仓库的开放投稿 PR 队列、通过/拒绝/标记已验证，以及历史。
 * 资格由 [PluginReview.canReview]（仓库 push 权限）判定，入口在 [PluginSubmissionActivity]。
 */
class PluginReviewActivity : EdgeToEdgeIDEActivity() {
  private lateinit var page: WorkspacePage
  private lateinit var tabs: TabLayout
  private var queue: List<PluginReview.Submission> = emptyList()
  private var history: List<PluginReview.HistoryItem> = emptyList()
  private var loading = false
  private var failure: String? = null
  private var loadJob: Job? = null
  private var actionJob: Job? = null

  override fun bindLayout(): View {
    page =
      WorkspacePage(
        this,
        R.string.plugin_review_title,
        R.string.plugin_market_search,
        ::render,
      )
    with(page.ui) {
      page.header.addView(icon(R.drawable.ic_refresh, R.string.plugin_reload) { refresh() })
      tabs =
        TabLayout(this@PluginReviewActivity).apply {
          setBackgroundColor(style.page)
          setTabTextColors(style.muted, style.hot)
          setSelectedTabIndicatorColor(style.fill)
          setTabIndicatorFullWidth(false)
          listOf(R.string.plugin_review_tab_open, R.string.plugin_review_tab_history).forEach {
            addTab(newTab().setText(it))
          }
          addOnTabSelectedListener(
            object : TabLayout.OnTabSelectedListener {
              override fun onTabSelected(tab: TabLayout.Tab) = refresh()

              override fun onTabUnselected(tab: TabLayout.Tab) = Unit

              override fun onTabReselected(tab: TabLayout.Tab) = Unit
            },
          )
        }
      page.panel.addView(tabs, 1)
    }
    return page.root
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    refresh()
  }

  private fun refresh() {
    loadJob?.cancel()
    val tab = tabs.selectedTabPosition
    loading = true
    failure = null
    render()
    loadJob =
      lifecycleScope.launch {
        try {
          if (tab == 0) {
            val result = withContext(Dispatchers.IO) { PluginReview.queue(this@PluginReviewActivity) }
            result
              .onSuccess { queue = it }
              .onFailure { failure = it.message }
          } else {
            val result = withContext(Dispatchers.IO) { PluginReview.history(this@PluginReviewActivity) }
            result
              .onSuccess { history = it }
              .onFailure { failure = it.message }
          }
        } catch (e: CancellationException) {
          throw e
        }
        loading = false
        render()
      }
  }

  private fun render() =
    with(page.ui) {
      page.list.removeAllViews()
      val tab = tabs.selectedTabPosition
      val query = page.query
      if (loading) {
        page.count.text = ""
        page.message(getString(R.string.plugin_review_loading))
        return
      }
      val error = failure
      if (error != null) {
        page.count.text = ""
        page.message(error)
        return
      }
      if (tab == 0) {
        val shown =
          queue.filter { sub ->
            val m = sub.manifest
            query.isEmpty() ||
              sub.pull.title.contains(query, true) ||
              sub.pull.author.contains(query, true) ||
              m?.name.orEmpty().contains(query, true) ||
              m?.id.orEmpty().contains(query, true)
          }
        page.count.text = getString(R.string.plugin_review_count, shown.size)
        if (shown.isEmpty()) {
          page.message(getString(R.string.plugin_review_empty))
          return
        }
        shown.forEach { sub ->
          val m = sub.manifest
          val title = if (m != null) "${m.name} ${m.version}" else sub.pull.title
          val subtitle =
            buildString {
              append("#${sub.pull.number} · ${sub.pull.author}")
              if (sub.manifestError != null) append("\n${sub.manifestError}")
            }
          page.item(
            row(title, subtitle, R.drawable.ic_comment, style.ok, style.mint) { showSubmission(sub) },
          )
        }
      } else {
        val shown =
          history.filter { item ->
            query.isEmpty() ||
              item.pull.title.contains(query, true) ||
              item.pull.author.contains(query, true) ||
              item.pluginId.orEmpty().contains(query, true)
          }
        page.count.text = getString(R.string.plugin_review_count, shown.size)
        if (shown.isEmpty()) {
          page.message(getString(R.string.plugin_review_history_empty))
          return
        }
        shown.forEach { item ->
          val state =
            getString(
              if (item.approved) {
                R.string.plugin_review_approved
              } else {
                R.string.plugin_review_rejected
              },
            )
          val subtitle = "#${item.pull.number} · ${item.pull.author} · $state · ${item.pull.updatedAt.take(10)}"
          page.item(
            row(
              item.pluginId ?: item.pull.title,
              subtitle,
              R.drawable.ic_history,
              style.violet,
              style.lilac,
            ) {
              showHistory(item)
            },
          )
        }
      }
    }

  private fun showSubmission(sub: PluginReview.Submission) {
    with(page.ui) {
      val m = sub.manifest
      val title = if (m != null) "${m.name} ${m.version}" else sub.pull.title
      sheet(title, "#${sub.pull.number} · ${sub.pull.author}", R.drawable.ic_comment) { dialog ->
        if (m != null) {
          addView(
            detail(
              getString(
                R.string.plugin_review_detail,
                m.id,
                m.version,
                m.author.ifBlank { "—" },
                m.description.ifBlank { "—" },
              ),
            ),
          )
          addView(detail(getString(R.string.plugin_review_publish_ref, sub.pull.htmlUrl)))
        } else if (sub.manifestError != null) {
          addView(detail(sub.manifestError, true))
        }
        addView(
          action(R.string.plugin_review_approve) {
            dialog.dismiss()
            runAction { PluginReview.approve(this@PluginReviewActivity, sub, verify = false) }
          },
        )
        addView(
          action(R.string.plugin_review_approve_verify) {
            dialog.dismiss()
            runAction { PluginReview.approve(this@PluginReviewActivity, sub, verify = true) }
          },
        )
        addView(
          action(R.string.plugin_review_reject) {
            dialog.dismiss()
            askRejectReason(sub)
          },
        )
        addView(
          action(R.string.plugin_review_open_github) {
            OffDeviceRequests.openWithConsent(this@PluginReviewActivity, sub.pull.htmlUrl)
          },
        )
      }
    }
  }

  private fun askRejectReason(sub: PluginReview.Submission) {
    with(page.ui) {
      val box =
        TextInputLayout(
          this@PluginReviewActivity,
          null,
          com.google.android.material.R.attr.textInputOutlinedStyle,
        )
      val input =
        TextInputEditText(box.context).apply {
          isSingleLine = false
          minLines = 2
          hint = getString(R.string.plugin_review_reject_reason)
        }
      box.addView(input, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
      style.field(box)
      val title = sub.manifest?.let { "${it.name} ${it.version}" } ?: sub.pull.title
      sheet(
        getString(R.string.plugin_review_reject_title),
        "#${sub.pull.number} · ${sub.pull.author}",
        R.drawable.ic_comment,
        R.string.plugin_review_reject,
        {
          val reason = input.text?.toString().orEmpty()
          runAction { PluginReview.reject(this@PluginReviewActivity, sub, reason) }
        },
      ) {
        addView(detail(title))
        addView(detail(getString(R.string.plugin_review_reject_note)))
        addView(
          box,
          android.widget.LinearLayout
            .LayoutParams(
              android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
              android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = style.dp(8) },
        )
      }
    }
  }

  private fun showHistory(item: PluginReview.HistoryItem) {
    with(page.ui) {
      val state =
        getString(
          if (item.approved) {
            R.string.plugin_review_approved
          } else {
            R.string.plugin_review_rejected
          },
        )
      sheet(item.pluginId ?: item.pull.title, "#${item.pull.number} · ${item.pull.author}", R.drawable.ic_history) { dialog ->
        addView(detail("PR #${item.pull.number}\n${item.pluginId ?: "—"}\n$state\n${item.pull.updatedAt.take(10)}"))
        if (item.pluginId != null) {
          addView(
            action(R.string.plugin_review_restore) {
              dialog.dismiss()
              runAction { PluginReview.restore(this@PluginReviewActivity, item) }
            },
          )
        }
        addView(
          action(R.string.plugin_review_open_github) {
            OffDeviceRequests.openWithConsent(this@PluginReviewActivity, item.pull.htmlUrl)
          },
        )
      }
    }
  }

  private fun runAction(action: suspend () -> Result<PluginReview.ReviewOutcome>) {
    if (actionJob?.isActive == true) return
    actionJob =
      lifecycleScope.launch {
        try {
          val outcome = withContext(Dispatchers.IO) { action().getOrThrow() }
          toast(outcome.message)
          refresh()
        } catch (e: CancellationException) {
          throw e
        } catch (e: Exception) {
          toast(getString(R.string.plugin_review_failed, e.message.orEmpty()))
        }
      }
  }

  private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
