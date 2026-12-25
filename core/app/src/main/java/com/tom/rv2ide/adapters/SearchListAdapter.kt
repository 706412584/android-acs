/**
 * This file is part of AndroidIDE.
 *
 * AndroidIDE is free software: you can redistribute it and/or modify it under the terms of the GNU
 * General Public License as published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * AndroidIDE is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
 * even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with AndroidIDE. If not,
 * see <https:></https:>//www.gnu.org/licenses/>.
 */
package com.tom.rv2ide.adapters

import android.graphics.PorterDuff.Mode.SRC_ATOP
import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.Adapter
import androidx.recyclerview.widget.RecyclerView.ViewHolder
import com.blankj.utilcode.util.ThreadUtils
import com.tom.rv2ide.R
import com.tom.rv2ide.adapters.SearchListAdapter.VH
import com.tom.rv2ide.databinding.LayoutSearchResultGroupBinding
import com.tom.rv2ide.databinding.LayoutSearchResultItemBinding
import com.tom.rv2ide.models.FileExtension
import com.tom.rv2ide.models.Position
import com.tom.rv2ide.models.Range
import com.tom.rv2ide.models.SearchResult
import com.tom.rv2ide.syntax.colorschemes.SchemeAndroidIDE
import com.tom.rv2ide.syntax.highlighters.JavaHighlighter
import com.tom.rv2ide.utils.resolveAttr
import java.io.File
import java.util.concurrent.CompletableFuture
import org.appdevforall.codeonthego.plugins.extensions.ProjectSearchSection

/**
 * 查找项目结果适配器：内置文件分组在前，插件 `ProjectSearchExtension` 贡献的分区
 * （标题 + 按文件分组的结果）追加在后（01 P2）。
 */
class SearchListAdapter(
    private val results: Map<File, List<SearchResult>?>,
    private val onFileClick: (File) -> Unit,
    private val onMatchClick: (SearchResult) -> Unit,
    private val keys: List<File>,
    pluginSections: List<ProjectSearchSection> = emptyList(),
) : Adapter<ViewHolder>() {

  internal sealed class Row {
    data class FileGroup(val file: File, val matches: List<SearchResult>) : Row()
    data class SectionHeader(val title: String) : Row()
  }

  private val rows: List<Row> = buildRows(results, keys, pluginSections)

  constructor(
      results: Map<File, List<SearchResult>?>,
      onFileClick: (File) -> Unit,
      onMatchClick: (SearchResult) -> Unit,
  ) : this(results, onFileClick, onMatchClick, results.keys.toList(), emptyList())

  constructor(
      results: Map<File, List<SearchResult>?>,
      onFileClick: (File) -> Unit,
      onMatchClick: (SearchResult) -> Unit,
      pluginSections: List<ProjectSearchSection>,
  ) : this(results, onFileClick, onMatchClick, results.keys.toList(), pluginSections)

  override fun getItemViewType(position: Int): Int =
      when (rows[position]) {
        is Row.SectionHeader -> TYPE_SECTION
        is Row.FileGroup -> TYPE_GROUP
      }

  override fun onCreateViewHolder(p1: ViewGroup, p2: Int): ViewHolder {
    if (p2 == TYPE_SECTION) {
      val ctx = p1.context
      val density = ctx.resources.displayMetrics.density
      val header =
          TextView(ctx).apply {
            setPadding((16 * density).toInt(), (12 * density).toInt(), (16 * density).toInt(), (4 * density).toInt())
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ctx.resolveAttr(R.attr.colorPrimary))
          }
      return SectionVH(header)
    }
    return VH(LayoutSearchResultGroupBinding.inflate(LayoutInflater.from(p1.context)))
  }

  override fun onBindViewHolder(p1: ViewHolder, p2: Int) {
    when (val row = rows[p2]) {
      is Row.SectionHeader -> (p1 as SectionVH).title.text = row.title
      is Row.FileGroup -> bindGroup(p1 as VH, row)
    }
  }

  private fun bindGroup(p1: VH, row: Row.FileGroup) {
    val binding = p1.binding
    val file = row.file
    val matches = row.matches
    val color = binding.icon.context.resolveAttr(R.attr.colorPrimary)
    binding.title.text = file.name
    binding.icon.setImageResource(FileExtension.Factory.forFile(file).icon)
    binding.icon.setColorFilter(color, SRC_ATOP)
    binding.items.layoutManager = LinearLayoutManager(binding.items.context)
    binding.items.adapter = ChildAdapter(matches)
    binding.root.setOnClickListener { onFileClick(file) }
  }

  override fun getItemCount(): Int {
    return rows.size
  }

  inner class ChildAdapter(val matches: List<SearchResult>) : Adapter<ChildVH>() {

    override fun onCreateViewHolder(p1: ViewGroup, p2: Int): ChildVH {
      return ChildVH(LayoutSearchResultItemBinding.inflate(LayoutInflater.from(p1.context)))
    }

    override fun onBindViewHolder(p1: ChildVH, p2: Int) {
      val match = matches[p2]
      val binding = p1.binding
      CompletableFuture.runAsync {
        try {
          val scheme = SchemeAndroidIDE.newInstance(binding.text.context)
          val sb = JavaHighlighter().highlight(scheme, match.line, match.match)
          ThreadUtils.runOnUiThread { binding.text.text = sb }
        } catch (e: Exception) {
          ThreadUtils.runOnUiThread { binding.text.text = match.match }
        }
      }
      binding.root.setOnClickListener { onMatchClick(match) }
    }

    override fun getItemCount(): Int {
      return matches.size
    }
  }

  class VH(val binding: LayoutSearchResultGroupBinding) : ViewHolder(binding.root)

  class ChildVH(val binding: LayoutSearchResultItemBinding) : ViewHolder(binding.root)

  class SectionVH(val title: TextView) : ViewHolder(title)

  companion object {
    private const val TYPE_GROUP = 0
    private const val TYPE_SECTION = 1

    internal fun buildRows(
        results: Map<File, List<SearchResult>?>,
        keys: List<File>,
        pluginSections: List<ProjectSearchSection>,
    ): List<Row> {
      val rows = mutableListOf<Row>()
      keys.forEach { rows += Row.FileGroup(it, results[it].orEmpty()) }
      for (section in pluginSections) {
        val grouped = LinkedHashMap<File, MutableList<SearchResult>>()
        for (result in runCatching { section.results }.getOrNull().orEmpty()) {
          val converted =
              runCatching {
                    val file = result.file
                    val startLine = result.startLine.coerceAtLeast(0)
                    val startColumn = result.startColumn.coerceAtLeast(0)
                    val endLine = result.endLine.coerceAtLeast(startLine)
                    val endColumn =
                        if (endLine == startLine) {
                          result.endColumn.coerceAtLeast(startColumn)
                        } else {
                          result.endColumn.coerceAtLeast(0)
                        }
                    file to
                        SearchResult(
                            Range(Position(startLine, startColumn), Position(endLine, endColumn)),
                            file,
                            result.linePreview,
                            result.matchText,
                        )
                  }
                  .getOrNull() ?: continue
          grouped.getOrPut(converted.first) { mutableListOf() }.add(converted.second)
        }
        if (grouped.isEmpty()) continue
        rows += Row.SectionHeader(section.title)
        grouped.forEach { (file, matches) -> rows += Row.FileGroup(file, matches) }
      }
      return rows
    }
  }
}
