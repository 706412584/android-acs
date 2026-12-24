/*
 *  This file is part of AndroidCodeStudio.
 *
 *  AndroidCodeStudio is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.activities

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom.rv2ide.R
import com.tom.rv2ide.databinding.FragmentToolsManagerBinding
import com.tom.rv2ide.databinding.LayoutBuildEnvironmentVersionBinding
import com.tom.rv2ide.github.GhCliInstaller
import com.tom.rv2ide.ubuntu.LocalPreview
import com.tom.rv2ide.ubuntu.UbuntuAptHistory
import com.tom.rv2ide.ubuntu.UbuntuComponentCatalog
import com.tom.rv2ide.ubuntu.UbuntuServiceManager
import com.tom.rv2ide.ubuntu.UbuntuServiceProfiles
import com.tom.rv2ide.utils.CheckResult
import com.tom.rv2ide.utils.FlutterMirror
import com.tom.rv2ide.utils.GhCliPaths
import com.tom.rv2ide.utils.PythonMirror
import com.tom.rv2ide.utils.RgMirror
import com.tom.rv2ide.utils.UbuntuAuditLog
import com.tom.rv2ide.utils.UbuntuEnvironment
import com.tom.rv2ide.utils.UbuntuIntegrityCheck
import com.tom.rv2ide.utils.UbuntuRootfsRegistry
import com.tom.rv2ide.utils.UbuntuSnapshotManager
import com.tom.rv2ide.utils.UbuntuStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 工具链标签：镜像直装的独立工具（Python 3.14 / ripgrep / Flutter SDK）。
 *
 * <p><b>与 SDK/JDK 标签的区别</b>：这几样不是「构建 Java/Kotlin 项目」的一环，
 * 而是 AI 助手与脚本生态的运行件——python 供 AI 写脚本跑分析、模板工具链；
 * rg 让 AI 的 grep 工具在大仓库上从秒级降到百毫秒级（装上即生效，无需重启）；
 * Flutter SDK（TermuxVoid 预编译，bionic 原生）让 Flutter 模板的 APK
 * 在手机上本地构建（release AOT 含三 ABI）——云编译不再是唯一出包路径。
 * 都走 Gitee 镜像（自举源没有这些包），不装不影响任何既有功能。
 */
class ToolsManagerFragment : Fragment() {
  private var bindingOrNull: FragmentToolsManagerBinding? = null
  private val binding get() = checkNotNull(bindingOrNull)
  private val host get() = requireActivity() as BuildEnvironmentActivity
  private var output: BuildEnvironmentLog? = null

  override fun onCreateView(
    inflater: LayoutInflater,
    container: ViewGroup?,
    state: Bundle?,
  ): View {
    bindingOrNull = FragmentToolsManagerBinding.inflate(inflater, container, false)
    return binding.root
  }

  override fun onViewCreated(
    view: View,
    savedInstanceState: Bundle?,
  ) {
    super.onViewCreated(view, savedInstanceState)
    output = BuildEnvironmentLog(binding.operationLog, viewLifecycleOwner)
    renderRows()
  }

  private fun renderRows() {
    val parent = binding.toolsContainer
    parent.removeAllViews()
    val style = host.environmentStyle
    val container = parent.addEnvironmentSection(style, R.string.ws_environment_optional)

    addToolRow(
      container,
      title = getString(R.string.tools_python_title),
      meta = getString(R.string.tools_python_meta),
      installed = PythonMirror.isInstalled(),
      unavailable = !PythonMirror.isAvailable(),
      icon = R.drawable.ic_file_python,
    ) {
      confirmInstall(
        R.string.tools_python_title,
        R.string.tools_install_confirm,
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        withContext(Dispatchers.IO) { PythonMirror.install(log::append) }
      }
    }

    container.addEnvironmentDivider(style)

    addToolRow(
      container,
      title = getString(R.string.tools_rg_title),
      meta = getString(R.string.tools_rg_meta),
      installed = RgMirror.isInstalled(),
      unavailable = !RgMirror.isAvailable(),
      icon = R.drawable.ic_search,
    ) {
      confirmInstall(
        R.string.tools_rg_title,
        R.string.tools_install_confirm,
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        withContext(Dispatchers.IO) { RgMirror.install(log::append) }
      }
    }

    container.addEnvironmentDivider(style)

    addToolRow(
      container,
      title = getString(R.string.tools_flutter_title),
      meta = getString(R.string.tools_flutter_meta),
      installed = FlutterMirror.isInstalled(),
      unavailable = !FlutterMirror.isAvailable(),
      icon = R.drawable.flutter,
      keepIconColors = true,
    ) {
      confirmInstall(
        R.string.tools_flutter_title,
        R.string.tools_flutter_confirm,
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        withContext(Dispatchers.IO) { FlutterMirror.install(log::append) }
      }
    }

    container.addEnvironmentDivider(style)

    // 检测当前打开工程（或缓存里最近工程）实际使用的 RN 版本，没有 RN 工程时
    // 展示受支持的默认版本。RN release 构建没有 arm64 hermesc 必挂，这里是
    // 「缺少环境 → 指引下载」闭环的入口之一。
    val rnVersion = currentReactNativeVersion()
    addToolRow(
      container,
      title = getString(R.string.tools_hermes_title),
      meta = getString(R.string.tools_hermes_meta),
      installed =
        com.tom.rv2ide.utils.HermesMirror
          .isInstalled(rnVersion),
      unavailable =
        !com.tom.rv2ide.utils.HermesMirror
          .isAvailable(),
      icon = R.drawable.react_native,
      keepIconColors = true,
    ) {
      confirmInstall(
        R.string.tools_hermes_title,
        R.string.tools_hermes_confirm,
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        withContext(Dispatchers.IO) {
          com.tom.rv2ide.utils.HermesMirror
            .install(rnVersion, log::append)
        }
      }
    }

    container.addEnvironmentDivider(style)

    // 重进页面时，后台 apt 可能仍持有 rootfs 锁。连查询激活目录也必须离开主线程。
    val appContext = requireContext().applicationContext
    val ubuntuRow = createToolRow(container, getString(R.string.tools_ubuntu_title), R.drawable.logo_ubuntu)
    ubuntuRow.versionMeta.setText(R.string.tools_ubuntu_checking)
    viewLifecycleOwner.lifecycleScope.launch {
      val (supported, installed) =
        withContext(Dispatchers.IO) {
          val ubuntu = UbuntuEnvironment.container(appContext)
          val supported = ubuntu.isProotAvailable
          supported to (supported && ubuntu.isRootfsInstalled)
        }
      if (container.parent !== parent) return@launch
      bindToolRow(
        ubuntuRow,
        meta = getString(R.string.tools_ubuntu_meta),
        installed = installed,
        unavailable = !supported,
        unavailableMeta = getString(R.string.tools_ubuntu_unavailable),
        onMore = ::showUbuntuMenu,
      ) {
        confirmInstall(
          R.string.tools_ubuntu_title,
          R.string.tools_ubuntu_confirm,
          R.string.tools_installing,
          R.string.tools_install_ok,
          R.string.tools_install_failed,
        ) { log ->
          withContext(Dispatchers.IO) { UbuntuEnvironment.install(appContext, log::append) }
        }
      }
      if (installed) {
        val bytes = withContext(Dispatchers.IO) { UbuntuEnvironment.diskUsageBytes(appContext) }
        if (container.parent === parent) {
          ubuntuRow.versionMeta.text =
            getString(
              R.string.tools_ubuntu_installed_size,
              com.tom.rv2ide.utils.MirrorSources
                .sizeText(bytes),
            )
          ubuntuRow.versionMeta.isVisible = true
        }
      }
    }

    parent.addEnvironmentHint(R.string.tools_install_hint)
  }

  /**
   * 当前工程使用的 RN 版本（读 node_modules/react-native/package.json）。
   *
   * 没有打开的 RN 工程时回落到 HermesMirror 分发表的默认版本（第一个 key），
   * 让用户在拿到 RN 工程前也能预装工具链。
   */
  private fun currentReactNativeVersion(): String =
    try {
      val projectDir =
        com.tom.rv2ide.projects.internal.ProjectManagerImpl
          .getInstance()
          .projectDirPath
      val manifest = projectDir?.let { java.io.File(it, "node_modules/react-native/package.json") }
      if (manifest != null && manifest.isFile) {
        com.google.gson.JsonParser
          .parseReader(manifest.reader())
          .asJsonObject
          .get("version")
          ?.takeIf { it.isJsonPrimitive }
          ?.asString
          ?.takeIf {
            com.tom.rv2ide.utils.HermesMirror
              .isSupported(it)
          }
          ?: fallbackReactNativeVersion()
      } else {
        fallbackReactNativeVersion()
      }
    } catch (_: Exception) {
      fallbackReactNativeVersion()
    }

  private fun fallbackReactNativeVersion(): String =
    com.tom.rv2ide.utils.HermesMirror
      .defaultReactNativeVersion()

  /**
   * 复用版本行布局：图标 + 标题 + 描述 + 右侧动作按钮。
   *
   * @param icon 行首图标。布局里的默认图标是 Java 的，每一行都必须显式指定
   * @param keepIconColors 位图品牌图标（Flutter、React Native）不着色，否则会被染成纯色剪影
   */
  private fun addToolRow(
    container: LinearLayout,
    title: String,
    meta: String,
    installed: Boolean,
    unavailable: Boolean,
    @DrawableRes icon: Int,
    keepIconColors: Boolean = false,
    onInstall: () -> Unit,
  ) {
    val row = createToolRow(container, title, icon, keepIconColors)
    bindToolRow(row, meta, installed, unavailable, onInstall = onInstall)
  }

  private fun createToolRow(
    container: LinearLayout,
    title: String,
    @DrawableRes icon: Int,
    keepIconColors: Boolean = false,
  ): LayoutBuildEnvironmentVersionBinding {
    val row = LayoutBuildEnvironmentVersionBinding.inflate(layoutInflater, container, false)
    row.versionIcon.isVisible = true
    row.versionIcon.setImageResource(icon)
    val style = host.environmentStyle
    row.styleVersion(style)
    when {
      keepIconColors -> row.versionIcon.environmentIcon(style, null, style.ice)
      icon == R.drawable.ic_file_python -> row.versionIcon.environmentIcon(style, style.blue, style.ice)
      icon == R.drawable.ic_search -> row.versionIcon.environmentIcon(style, style.violet, style.lilac)
      else -> row.versionIcon.environmentIcon(style, style.hot, style.tint)
    }
    row.versionTitle.text = title
    container.addView(row.root)
    return row
  }

  private fun bindToolRow(
    row: LayoutBuildEnvironmentVersionBinding,
    meta: String,
    installed: Boolean,
    unavailable: Boolean,
    unavailableMeta: String? = null,
    onMore: ((View) -> Unit)? = null,
    onInstall: () -> Unit,
  ) {
    val title = row.versionTitle.text
    row.versionMeta.text =
      if (unavailable && !installed) {
        unavailableMeta ?: getString(R.string.tools_unavailable_arch)
      } else {
        meta
      }
    row.versionMeta.isVisible = !installed
    if (installed) {
      row.environmentBadge(host.environmentStyle, getString(R.string.tools_installed), current = true)
      row.versionAction.isVisible = false
      if (onMore != null) {
        row.versionMore.isVisible = true
        row.versionMore.contentDescription = getString(R.string.build_env_more_actions, title)
        row.versionMore.setOnClickListener { anchor -> onMore(anchor) }
      }
    } else {
      row.versionAction.isVisible = true
      row.versionAction.setText(R.string.jdk_install_action)
      row.versionAction.contentDescription =
        getString(R.string.build_env_install_item, title)
      row.versionAction.setOnClickListener { onInstall() }
    }
  }

  /** 已安装 Ubuntu 时「更多」按钮的菜单：基础工具、服务、组件、存储、快照、镜像与审计。 */
  private fun showUbuntuMenu(anchor: View) {
    if (!host.canStartOperation()) return
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      anchor.isEnabled = false
      val state =
        try {
          withContext(Dispatchers.IO) { UbuntuEnvironment.baseToolsState(appContext) }
        } finally {
          anchor.isEnabled = true
        }
      if (!isResumed || !anchor.isShown || !host.canStartOperation()) return@launch
      openUbuntuMenu(anchor, state)
    }
  }

  private fun openUbuntuMenu(
    anchor: View,
    state: UbuntuEnvironment.BaseToolsState?,
  ) {
    val appContext = requireContext().applicationContext
    PopupMenu(requireContext(), anchor)
      .apply {
        when {
          state == null -> {
            menu.add(R.string.tools_ubuntu_base_unknown).isEnabled = false
          }

          state.installed -> {
            menu.add(R.string.tools_ubuntu_base_remove).apply {
              isEnabled = state.removable.isNotEmpty()
              setOnMenuItemClickListener {
                confirmUninstallBaseTools(state)
                true
              }
            }
          }

          else -> {
            menu.add(R.string.tools_ubuntu_base_tools).setOnMenuItemClickListener {
              confirmInstall(
                R.string.tools_ubuntu_base_title,
                R.string.tools_ubuntu_base_confirm,
                R.string.tools_installing,
                R.string.tools_install_ok,
                R.string.tools_install_failed,
              ) { log ->
                withContext(Dispatchers.IO) { UbuntuEnvironment.installBaseTools(appContext, log::append) }
              }
              true
            }
          }
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_services_title).setOnMenuItemClickListener {
          showUbuntuServicesDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_components_title).setOnMenuItemClickListener {
          showUbuntuComponentsDialog()
          true
        }
        // 按需下载的 GitHub CLI（不随 APK 打包；仅 Ubuntu 内可运行，AI 的 github_cli 工具共用这份安装）。
        menu.add("GitHub CLI（gh）…").setOnMenuItemClickListener {
          showGithubCliDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_storage_title).setOnMenuItemClickListener {
          showUbuntuStorageDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_integrity_title).setOnMenuItemClickListener {
          showUbuntuIntegrityDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_snapshot_title).setOnMenuItemClickListener {
          showUbuntuSnapshotDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_oct_import_title).setOnMenuItemClickListener {
          showUbuntuOciImportDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_offline_install_title).setOnMenuItemClickListener {
          showUbuntuOfflineInstallDialog()
          true
        }
        menu.add(com.tom.rv2ide.resources.R.string.ubuntu_audit_title).setOnMenuItemClickListener {
          showUbuntuAuditDialog()
          true
        }
        menu.add(R.string.tools_ubuntu_remove_environment).setOnMenuItemClickListener {
          confirmUninstallUbuntu(appContext)
          true
        }
      }.show()
  }

  private fun showUbuntuServicesDialog() {
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val specs = withContext(Dispatchers.IO) { UbuntuServiceProfiles.listSpecs(appContext) }
      if (!isAdded) return@launch
      if (specs.isEmpty()) {
        MaterialAlertDialogBuilder(requireContext())
          .setMessage("没有可用的服务配置")
          .setPositiveButton(android.R.string.ok, null)
          .show()
        return@launch
      }
      val statuses =
        withContext(Dispatchers.IO) {
          UbuntuServiceManager.list(appContext).associateBy { it.id }
        }
      if (!isAdded) return@launch
      val labels =
        specs
          .map { spec ->
            val state = statuses[spec.id]?.state?.name ?: "STOPPED"
            val port = spec.port?.let { " :$it" } ?: ""
            "${spec.title}$port [$state]"
          }.toTypedArray()
      MaterialAlertDialogBuilder(requireContext())
        .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_services_title)
        .setItems(labels) { _, which -> showUbuntuServiceActions(specs[which]) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
    }
  }

  private fun showUbuntuServiceActions(spec: com.tom.rv2ide.ubuntu.UbuntuServiceSpec) {
    val actions = arrayOf("启动", "停止", "查看日志", "预览")
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(spec.title)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> {
            val appContext = requireContext().applicationContext
            performOperation(
              spec.title,
              R.string.tools_installing,
              R.string.tools_install_ok,
              R.string.tools_install_failed,
            ) { log ->
              val status =
                withContext(Dispatchers.IO) {
                  UbuntuServiceManager.start(appContext, spec) { line -> log.append(line) }
                }
              status.lastError?.let(log::append)
              status.state == UbuntuServiceManager.State.RUNNING
            }
          }

          1 -> {
            val appContext = requireContext().applicationContext
            performOperation(
              spec.title,
              R.string.tools_uninstalling,
              R.string.tools_uninstall_ok,
              R.string.tools_uninstall_failed,
            ) { log ->
              val status =
                withContext(Dispatchers.IO) { UbuntuServiceManager.stop(appContext, spec.id) }
              status.lastError?.let(log::append)
              status.state == UbuntuServiceManager.State.STOPPED
            }
          }

          2 -> {
            val appContext = requireContext().applicationContext
            val text = UbuntuServiceManager.logs(appContext, spec.id, 200).ifBlank { "（无日志）" }
            MaterialAlertDialogBuilder(requireContext())
              .setTitle(spec.title)
              .setMessage(text)
              .setPositiveButton(android.R.string.ok, null)
              .show()
          }

          3 -> {
            val port = spec.port
            if (port == null) {
              android.widget.Toast
                .makeText(requireContext(), "该服务未配置端口", android.widget.Toast.LENGTH_SHORT)
                .show()
            } else {
              LocalPreview.open(requireContext(), port)
            }
          }
        }
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showUbuntuComponentsDialog() {
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val comps =
        withContext(Dispatchers.IO) {
          val installed = UbuntuEnvironment.baseToolsState(appContext)?.packages
          if (installed == null) {
            null
          } else {
            UbuntuComponentCatalog.list(appContext).map { comp ->
              comp to comp.isInstalled(installed)
            }
          }
        }
      if (!isAdded) return@launch
      if (comps == null) {
        android.widget.Toast
          .makeText(requireContext(), R.string.tools_ubuntu_base_unknown, android.widget.Toast.LENGTH_SHORT)
          .show()
        return@launch
      }
      val pending = comps.filterNot { it.second }.map { it.first }
      if (pending.isEmpty()) {
        MaterialAlertDialogBuilder(requireContext())
          .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_components_title)
          .setMessage(com.tom.rv2ide.resources.R.string.ubuntu_components_none)
          .setPositiveButton(android.R.string.ok, null)
          .show()
        return@launch
      }
      val checked = BooleanArray(pending.size) { true }
      val labels =
        pending
          .map { comp ->
            getString(
              com.tom.rv2ide.resources.R.string.ubuntu_components_list_item,
              comp.title,
              comp.description,
            )
          }.toTypedArray()
      var dialog: androidx.appcompat.app.AlertDialog? = null
      dialog =
        MaterialAlertDialogBuilder(requireContext())
          .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_components_title)
          .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
            checked[which] = isChecked
            updateComponentsInstallButton(dialog, checked)
          }.setPositiveButton(com.tom.rv2ide.resources.R.string.ubuntu_components_install_selected, null)
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
        val selected = pending.filterIndexed { index, _ -> checked[index] }
        if (selected.isEmpty()) {
          android.widget.Toast
            .makeText(requireContext(), R.string.tools_ubuntu_base_unknown, android.widget.Toast.LENGTH_SHORT)
            .show()
        } else {
          installUbuntuComponents(appContext, selected)
          dialog.dismiss()
        }
      }
      updateComponentsInstallButton(dialog, checked)
    }
  }

  private fun updateComponentsInstallButton(
    dialog: androidx.appcompat.app.AlertDialog?,
    checked: BooleanArray,
  ) {
    val button = dialog?.getButton(android.app.AlertDialog.BUTTON_POSITIVE) ?: return
    button.text =
      getString(com.tom.rv2ide.resources.R.string.ubuntu_components_install_selected, checked.count { it })
    button.isEnabled = checked.any { it }
  }

  private fun installUbuntuComponents(
    appContext: android.content.Context,
    selected: List<com.tom.rv2ide.ubuntu.UbuntuComponent>,
  ) {
    val title = selected.joinToString("、") { it.title }
    performOperation(
      title,
      R.string.tools_installing,
      R.string.tools_install_ok,
      R.string.tools_install_failed,
    ) { log ->
      withContext(Dispatchers.IO) { UbuntuComponentCatalog.install(appContext, selected, log::append) }
    }
  }

  /**
   * GitHub CLI（gh）按需下载入口（仅 Ubuntu 菜单可见）：
   * 与 AI 的 github_cli / github_cli_write 工具共用同一份安装（`filesDir/gh/<version>/gh`）。
   */
  private fun showGithubCliDialog() {
    val appContext = requireContext().applicationContext
    val installed = GhCliInstaller.isInstalled(appContext)
    val message =
      if (installed) {
        "已安装 GitHub CLI（gh ${GhCliPaths.VERSION}）。\n" +
          "可在 Ubuntu 终端中使用（容器内 /usr/local/bin/gh）；AI 的 github_cli 工具会以统一 GitHub 登录注入 GH_TOKEN。"
      } else {
        "按需下载 GitHub CLI（gh ${GhCliPaths.VERSION}），约 13 MB，不随 APK 打包。\n" +
          "仅在 Ubuntu（proot）环境中可运行（Android/Termux 的 bionic 环境缺 DNS/CA）。\n" +
          "安装后可在 Ubuntu 终端使用，并供 AI 的 github_cli 工具调用。"
      }
    val builder =
      MaterialAlertDialogBuilder(requireContext())
        .setTitle("GitHub CLI（gh）")
        .setMessage(message)
        .setNegativeButton(android.R.string.cancel, null)
    if (installed) {
      builder.setPositiveButton(R.string.jdk_uninstall_action) { _, _ ->
        performOperation(
          "GitHub CLI",
          R.string.tools_uninstalling,
          R.string.tools_uninstall_ok,
          R.string.tools_uninstall_failed,
        ) { log ->
          withContext(Dispatchers.IO) { GhCliInstaller.uninstall(appContext) }
          log.append("已卸载 GitHub CLI")
          true
        }
      }
    } else {
      builder.setPositiveButton("下载安装") { _, _ ->
        performOperation(
          "GitHub CLI",
          R.string.tools_installing,
          R.string.tools_install_ok,
          R.string.tools_install_failed,
        ) { log ->
          withContext(Dispatchers.IO) {
            GhCliInstaller.ensure(appContext, onOutput = { line -> log.append(line) })
          }
          true
        }
      }
    }
    builder.show()
  }

  private fun showUbuntuStorageDialog() {
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val report =
        withContext(Dispatchers.IO) {
          runCatching { UbuntuStorageManager.report(appContext) }.getOrNull()
        }
      if (!isAdded) return@launch
      if (report == null) {
        android.widget.Toast
          .makeText(requireContext(), "无法统计存储占用", android.widget.Toast.LENGTH_SHORT)
          .show()
        return@launch
      }
      val text =
        buildString {
          append("rootfs: ").append(UbuntuStorageManager.formatBytes(report.rootfsBytes)).append('\n')
          append("snapshots: ").append(UbuntuStorageManager.formatBytes(report.snapshotsBytes)).append('\n')
          append("cache: ").append(UbuntuStorageManager.formatBytes(report.cacheBytes)).append('\n')
          append("logs: ").append(UbuntuStorageManager.formatBytes(report.logsBytes)).append('\n')
          append("total: ")
            .append(UbuntuStorageManager.formatBytes(report.totalBytes))
            .append(" / quota ")
            .append(UbuntuStorageManager.formatBytes(report.quotaBytes))
          if (report.overQuota) append("（已超出配额）")
          append('\n')
          for ((name, bytes) in report.rootfsBreakdown) {
            append("  ")
              .append(name)
              .append(": ")
              .append(UbuntuStorageManager.formatBytes(bytes))
              .append('\n')
          }
        }
      MaterialAlertDialogBuilder(requireContext())
        .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_storage_title)
        .setMessage(text)
        .setPositiveButton("清理缓存/日志") { _, _ ->
          performOperation(
            "清理 Ubuntu 缓存",
            R.string.tools_uninstalling,
            R.string.tools_uninstall_ok,
            R.string.tools_uninstall_failed,
          ) { log ->
            val freed =
              withContext(Dispatchers.IO) { UbuntuStorageManager.cleanup(appContext) }
            log.append("释放 ${UbuntuStorageManager.formatBytes(freed)}")
            true
          }
        }.setNeutralButton("清理缓存+快照") { _, _ ->
          performOperation(
            "清理 Ubuntu 缓存与快照",
            R.string.tools_uninstalling,
            R.string.tools_uninstall_ok,
            R.string.tools_uninstall_failed,
          ) { log ->
            val freed =
              withContext(Dispatchers.IO) {
                UbuntuStorageManager.cleanup(appContext, clearSnapshots = true)
              }
            log.append("释放 ${UbuntuStorageManager.formatBytes(freed)}")
            true
          }
        }.setNegativeButton(android.R.string.cancel, null)
        .show()
    }
  }

  private fun showUbuntuIntegrityDialog() {
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val results =
        withContext(Dispatchers.IO) {
          runCatching { UbuntuIntegrityCheck.verify(appContext) }
            .getOrElse {
              listOf(CheckResult("verify", false, it.message ?: it.javaClass.simpleName))
            }
        }
      if (!isAdded) return@launch
      val text =
        results.joinToString("\n") { r ->
          (if (r.ok) "✓ " else "✗ ") + r.item + ": " + r.detail
        }
      MaterialAlertDialogBuilder(requireContext())
        .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_integrity_title)
        .setMessage(text)
        .setPositiveButton(android.R.string.ok, null)
        .show()
    }
  }

  private fun showUbuntuSnapshotDialog() {
    val appContext = requireContext().applicationContext
    val actions = arrayOf("创建快照", "恢复最新快照", "克隆当前 rootfs", "切换/管理 rootfs", "重置当前 rootfs", "导出到应用外部目录", "从压缩包导入")
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_snapshot_title)
      .setItems(actions) { _, which ->
        when (which) {
          0 -> {
            performOperation(
              "创建 Ubuntu 快照",
              R.string.tools_installing,
              R.string.tools_install_ok,
              R.string.tools_install_failed,
            ) { log ->
              val file = withContext(Dispatchers.IO) { UbuntuSnapshotManager.createSnapshot(appContext) }
              log.append("快照：${file.absolutePath}")
              true
            }
          }

          1 -> {
            val latest =
              runCatching { UbuntuSnapshotManager.listSnapshots(appContext).firstOrNull() }
                .getOrNull()
            if (latest == null) {
              android.widget.Toast
                .makeText(requireContext(), "没有可恢复的快照", android.widget.Toast.LENGTH_SHORT)
                .show()
            } else {
              performOperation(
                "恢复 Ubuntu 快照",
                R.string.tools_installing,
                R.string.tools_install_ok,
                R.string.tools_install_failed,
              ) { log ->
                val err =
                  withContext(Dispatchers.IO) {
                    UbuntuSnapshotManager.restoreSnapshot(appContext, latest)
                  }
                err?.let(log::append)
                err == null
              }
            }
          }

          2 -> {
            showUbuntuInputDialog("克隆当前 rootfs", "新 rootfs 目录名（字母数字._-）", "") { name ->
              val activeId = UbuntuRootfsRegistry.activeId(appContext)
              performOperation(
                "克隆 Ubuntu rootfs",
                R.string.tools_installing,
                R.string.tools_install_ok,
                R.string.tools_install_failed,
              ) { log ->
                val err =
                  withContext(Dispatchers.IO) {
                    UbuntuSnapshotManager.cloneRootfs(appContext, activeId, name.trim())
                  }
                err?.let(log::append)
                err == null
              }
            }
          }

          3 -> {
            showUbuntuRootfsSwitcher()
          }

          4 -> {
            MaterialAlertDialogBuilder(requireContext())
              .setTitle("重置当前 rootfs")
              .setMessage("会删除当前激活的 rootfs 目录及注册信息，确定继续？")
              .setPositiveButton(android.R.string.ok) { _, _ ->
                performOperation(
                  "重置 Ubuntu rootfs",
                  R.string.tools_uninstalling,
                  R.string.tools_uninstall_ok,
                  R.string.tools_uninstall_failed,
                ) { log ->
                  val err =
                    withContext(Dispatchers.IO) {
                      UbuntuSnapshotManager.resetRootfs(appContext)
                    }
                  err?.let(log::append)
                  err == null
                }
              }.setNegativeButton(android.R.string.cancel, null)
              .show()
          }

          5 -> {
            showUbuntuInputDialog(
              "导出当前 rootfs",
              "目标 tar.gz 路径",
              (requireContext().getExternalFilesDir(null)?.absolutePath ?: appContext.filesDir.absolutePath) +
                "/ubuntu-rootfs-export.tar.gz",
            ) { path ->
              val name = UbuntuRootfsRegistry.activeRootfsName(appContext)
              performOperation(
                "导出 Ubuntu rootfs",
                R.string.tools_installing,
                R.string.tools_install_ok,
                R.string.tools_install_failed,
              ) { log ->
                val err =
                  withContext(Dispatchers.IO) {
                    UbuntuSnapshotManager.exportArchive(appContext, name, java.io.File(path.trim()))
                  }
                err?.let(log::append)
                err == null
              }
            }
          }

          6 -> {
            showUbuntuTwoInputDialog(
              "从压缩包导入 rootfs",
              "压缩包路径（设备上可读的 .tar.gz）",
              "",
              "新 rootfs 目录名（字母数字._-）",
              "imported-${System.currentTimeMillis() / 1000}",
            ) { path, name ->
              performOperation(
                "导入 Ubuntu rootfs",
                R.string.tools_installing,
                R.string.tools_install_ok,
                R.string.tools_install_failed,
              ) { log ->
                val err =
                  withContext(Dispatchers.IO) {
                    UbuntuSnapshotManager.importArchive(appContext, java.io.File(path.trim()), name.trim())
                  }
                err?.let(log::append)
                err == null
              }
            }
          }
        }
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showUbuntuRootfsSwitcher() {
    val appContext = requireContext().applicationContext
    val entries = UbuntuRootfsRegistry.list(appContext)
    if (entries.isEmpty()) {
      android.widget.Toast
        .makeText(requireContext(), "没有已注册的 rootfs", android.widget.Toast.LENGTH_SHORT)
        .show()
      return
    }
    val active = UbuntuRootfsRegistry.activeId(appContext)
    val labels =
      entries
        .map { e ->
          (if (e.id == active) "● " else "○ ") +
            "${e.id} (${e.distro} ${e.version})"
        }.toTypedArray()
    MaterialAlertDialogBuilder(requireContext())
      .setTitle("选择激活的 rootfs")
      .setItems(labels) { _, which ->
        val entry = entries[which]
        if (invokeUbuntuRootfsSwitch(entry.id)) {
          renderRows()
        }
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun invokeUbuntuRootfsSwitch(id: String): Boolean {
    val appContext = requireContext().applicationContext
    val ok = UbuntuRootfsRegistry.setActive(appContext, id)
    if (!ok) {
      android.widget.Toast
        .makeText(requireContext(), "无法切换 rootfs：$id", android.widget.Toast.LENGTH_SHORT)
        .show()
    } else {
      android.widget.Toast
        .makeText(requireContext(), "已切换 rootfs：$id", android.widget.Toast.LENGTH_SHORT)
        .show()
    }
    return ok
  }

  private fun showUbuntuOciImportDialog() {
    showUbuntuTwoInputDialog(
      "导入 Docker/OCI 镜像",
      "镜像引用（如 ubuntu:24.04 / ghcr.io/org/app:tag）",
      "ubuntu:24.04",
      "新 rootfs 目录名（字母数字._-）",
      "oci-${System.currentTimeMillis() / 1000}",
    ) { image, name ->
      val appContext = requireContext().applicationContext
      performOperation(
        "导入 OCI 镜像",
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        val ok =
          withContext(Dispatchers.IO) {
            UbuntuEnvironment.importOciImage(appContext, image.trim(), name.trim()) { line ->
              log.append(line)
            }
          }
        if (!ok) log.append("OCI 镜像导入失败")
        ok
      }
    }
  }

  private fun showUbuntuOfflineInstallDialog() {
    showUbuntuInputDialog(
      "从本地压缩包安装 Ubuntu",
      "压缩包路径（.tar.gz）",
      UbuntuEnvironment.offlineCachePath(requireContext()),
    ) { path ->
      val appContext = requireContext().applicationContext
      performOperation(
        "离线安装 Ubuntu",
        R.string.tools_installing,
        R.string.tools_install_ok,
        R.string.tools_install_failed,
      ) { log ->
        withContext(Dispatchers.IO) {
          UbuntuEnvironment.installFromLocalArchive(appContext, java.io.File(path.trim()), log::append)
        }
      }
    }
  }

  private fun showUbuntuAuditDialog() {
    val appContext = requireContext().applicationContext
    viewLifecycleOwner.lifecycleScope.launch {
      val lines =
        withContext(Dispatchers.IO) {
          runCatching { UbuntuAuditLog.tail(appContext, 100) }.getOrDefault(emptyList())
        }
      if (!isAdded) return@launch
      val text = if (lines.isEmpty()) "（暂无审计记录）" else lines.joinToString("\n")
      MaterialAlertDialogBuilder(requireContext())
        .setTitle(com.tom.rv2ide.resources.R.string.ubuntu_audit_title)
        .setMessage(text)
        .setPositiveButton(android.R.string.ok, null)
        .show()
    }
  }

  private fun showUbuntuInputDialog(
    title: String,
    hint: String,
    defaultValue: String,
    onOk: (String) -> Unit,
  ) {
    val edit =
      android.widget.EditText(requireContext()).apply {
        this.hint = hint
        setText(defaultValue)
        setSelection(length())
      }
    val wrapper =
      android.widget.FrameLayout(requireContext()).apply {
        addView(
          edit,
          android.widget.FrameLayout
            .LayoutParams(
              android.view.ViewGroup.LayoutParams.MATCH_PARENT,
              android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { setMargins(48, 16, 48, 0) },
        )
      }
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(title)
      .setView(wrapper)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val value = edit.text.toString().trim()
        if (value.isNotEmpty()) onOk(value)
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun showUbuntuTwoInputDialog(
    title: String,
    hint1: String,
    default1: String,
    hint2: String,
    default2: String,
    onOk: (String, String) -> Unit,
  ) {
    val edit1 =
      android.widget.EditText(requireContext()).apply {
        hint = hint1
        setText(default1)
        setSelection(length())
      }
    val edit2 =
      android.widget.EditText(requireContext()).apply {
        hint = hint2
        setText(default2)
        setSelection(length())
      }
    val wrapper =
      android.widget.LinearLayout(requireContext()).apply {
        orientation = android.widget.LinearLayout.VERTICAL
        setPadding(48, 16, 48, 0)
        addView(edit1)
        addView(edit2)
      }
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(title)
      .setView(wrapper)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        val v1 = edit1.text.toString().trim()
        val v2 = edit2.text.toString().trim()
        if (v1.isNotEmpty() && v2.isNotEmpty()) onOk(v1, v2)
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmUninstallBaseTools(state: UbuntuEnvironment.BaseToolsState) {
    val appContext = requireContext().applicationContext
    confirmUbuntuRemoval(
      R.string.tools_ubuntu_base_title,
      getString(R.string.tools_ubuntu_base_remove_confirm, state.removable.joinToString(", ")),
    ) { log ->
      withContext(Dispatchers.IO) { UbuntuEnvironment.uninstallBaseTools(appContext, state, log::append) }
    }
  }

  private fun confirmUninstallUbuntu(appContext: android.content.Context) {
    confirmUbuntuRemoval(R.string.tools_ubuntu_title, getString(R.string.tools_ubuntu_uninstall_confirm)) { log ->
      val error = withContext(Dispatchers.IO) { UbuntuEnvironment.uninstall(appContext) }
      error?.let(log::append)
      error == null
    }
  }

  private fun confirmUbuntuRemoval(
    @StringRes titleRes: Int,
    message: String,
    action: suspend (BuildEnvironmentLog) -> Boolean,
  ) {
    val title = getString(titleRes)
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(title)
      .setMessage(message)
      .setPositiveButton(R.string.jdk_uninstall_action) { _, _ ->
        performOperation(
          title,
          R.string.tools_uninstalling,
          R.string.tools_uninstall_ok,
          R.string.tools_uninstall_failed,
          action,
        )
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun confirmInstall(
    @StringRes titleRes: Int,
    @StringRes confirmMessage: Int,
    @StringRes running: Int,
    @StringRes success: Int,
    @StringRes failure: Int,
    action: suspend (BuildEnvironmentLog) -> Boolean,
  ) {
    if (!host.canStartOperation()) return
    val title = getString(titleRes)
    MaterialAlertDialogBuilder(requireContext())
      .setTitle(title)
      .setMessage(confirmMessage)
      .setPositiveButton(android.R.string.ok) { _, _ ->
        performOperation(title, running, success, failure, action)
      }.setNegativeButton(android.R.string.cancel, null)
      .show()
  }

  private fun performOperation(
    title: String,
    @StringRes running: Int,
    @StringRes success: Int,
    @StringRes failure: Int,
    action: suspend (BuildEnvironmentLog) -> Boolean,
  ) {
    val log = checkNotNull(output)
    viewLifecycleOwner.lifecycleScope.launch {
      host.runOperation {
        log.begin(getString(running, title))
        val ok =
          try {
            action(log)
          } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
          } catch (e: Exception) {
            log.append(e.message ?: e.javaClass.simpleName)
            false
          }
        log.end(getString(if (ok) success else failure, title), ok)
        renderRows()
      }
    }
  }

  override fun onDestroyView() {
    super.onDestroyView()
    output = null
    bindingOrNull = null
  }
}
