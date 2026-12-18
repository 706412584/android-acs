/*
 *  This file is part of AndroidIDE.
 *
 *  AndroidIDE is free software: you can redistribute it and/or modify
 *  it under the terms of the GNU General Public License as published by
 *  the Free Software Foundation, either version 3 of the License, or
 *  (at your option) any later version.
 */

package com.tom.rv2ide.activities

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.IdeConfigurations.AcsProvider
import com.tom.rv2ide.activities.IdeConfigurations.getCpuArchitecture
import com.tom.rv2ide.databinding.FragmentSdkManagerBinding
import com.tom.rv2ide.databinding.LayoutBuildEnvironmentVersionBinding
import com.tom.rv2ide.databinding.LayoutSdkComponentRowBinding
import com.tom.rv2ide.handlers.system.AcsSdkPackageInstaller
import com.tom.rv2ide.handlers.system.installer.CMakeOptionalInstaller
import com.tom.rv2ide.handlers.system.installer.SdkManagerInstaller
import com.tom.rv2ide.preferences.internal.BuildPreferences
import com.tom.rv2ide.templates.android.etc.NativeCpp.Check
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android SDK 标签；安装策略仍由原安装器决定，展开行只负责展示。 */
class SdkManagerFragment : Fragment() {

  private var _binding: FragmentSdkManagerBinding? = null
  private val binding get() = checkNotNull(_binding)
  private val host get() = requireActivity() as BuildEnvironmentActivity
  private var output: BuildEnvironmentLog? = null
  private val installer = SdkManagerInstaller()
  private val rows = LinkedHashMap<String, LayoutSdkComponentRowBinding>()
  private var available: SdkManagerInstaller.AvailableSdk? = null
  /** 镜像清单（本机架构）可装的 ndk/cmake 版本；null=还没拉到，空集=本机架构无镜像包。 */
  private var mirrorNative: Set<String>? = null
  private var listLoaded = false
  private val expandedComponents = linkedSetOf("cmake")
  private val expandedVersions = mutableSetOf<String>()

  private val components = listOf(
      Component("platforms", R.string.build_env_sdk_platforms, R.drawable.ic_module,
          { SdkManagerInstaller.installedPlatforms().map { it.removePrefix("android-") } }, { it.platforms }),
      Component("build-tools", R.string.build_env_sdk_build_tools, R.drawable.ic_settings,
          { SdkManagerInstaller.installedBuildTools() }, { it.buildTools }),
      Component("platform-tools", R.string.build_env_sdk_platform_tools, R.drawable.ic_terminal,
          { if (SdkManagerInstaller.isPlatformToolsInstalled()) listOf("latest") else emptyList() },
          { it.platformTools }),
      Component("ndk", R.string.sdk_component_ndk_title, R.drawable.ic_extensions,
          { SdkManagerInstaller.installedNdk() }, { it.ndk }),
      Component("cmake", R.string.sdk_component_cmake_title, R.drawable.ic_code,
          { SdkManagerInstaller.installedCmake() }, { it.cmake }),
  )

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState != null) {
      expandedComponents.clear()
      expandedComponents.addAll(savedInstanceState.getStringArrayList(STATE_COMPONENTS).orEmpty())
      expandedVersions.addAll(savedInstanceState.getStringArrayList(STATE_VERSIONS).orEmpty())
    }
  }

  override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View {
    _binding = FragmentSdkManagerBinding.inflate(inflater, container, false)
    return binding.root
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    output = BuildEnvironmentLog(binding.operationLog, viewLifecycleOwner)
    binding.fixPermsButton.setOnClickListener { fixPermissions() }
    buildRows()
    refreshStatusAndRows()
    maybeUpgradeCmdlineToolsInBackground()
    if (SdkManagerInstaller.unavailableReason() == null) {
      loadAvailable()
    } else {
      listLoaded = true
      refreshRows()
    }
  }

  /**
   * 存量设备的 cmdline-tools 2.0 后台升级到 19.0（见
   * [SdkManagerInstaller.upgradeCmdlineToolsIfNeeded]）。
   *
   * <p><b>为什么是 fire-and-forget 而不是嵌在 runSdkManager 里</b>：升级要下载
   * 60MB，嵌进每次 sdkmanager 调用会把 `--list`（秒级）拖成分部级等待，且挂到
   * viewLifecycleScope 的协程在页面重建时被取消、runCatching 把取消异常吞掉——
   * 升级就静默中断（黑鲨实测）。挂在 activity 生命周期上让它跑完；完成后刷新行
   * 数据；进度进操作日志。
   */
  private fun maybeUpgradeCmdlineToolsInBackground() {
    host.lifecycleScope.launch(Dispatchers.IO) {
      // 手写 try/catch 而不是 runCatching：协程取消（Activity 销毁）必须继续传播，
      // 吞掉它会把升级线程留在池里半死不活（runCatching 捕 CancellationException 的坑）。
      // 升级在 IO 线程跑（60MB 下载 + 解包）；进度回 UI 用 Handler 切主线程——
      // 升级函数的回调是普通 (String)->Unit，不能用 withContext。
      val main = android.os.Handler(android.os.Looper.getMainLooper())
      val upgraded = try {
        SdkManagerInstaller.upgradeCmdlineToolsIfNeeded { line ->
          main.post { output?.append(line) }
        }
      } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
      } catch (e: Exception) {
        android.util.Log.w("SdkManagerInstaller", "cmdline-tools upgrade failed", e)
        main.post { output?.append("[cmdline-tools] 升级异常：${e.message}") }
        null
      }
      if (upgraded != null) {
        // 19.0 就位后刷新状态行与已装列表。
        withContext(Dispatchers.Main) { refreshStatusAndRows() }
      }
    }
  }

  private fun buildRows() {
    val container = binding.componentContainer
    container.removeAllViews()
    rows.clear()
    val style = host.environmentStyle
    val platforms = container.addEnvironmentSection(style, R.string.build_env_platform_tools_group)
    val native = container.addEnvironmentSection(style, R.string.build_env_native_tools_group)
    for (component in components) {
      val group = if (component.id in NATIVE_RUNNABLE_COMPONENTS) native else platforms
      if (group.childCount > 0) group.addEnvironmentDivider(style)
      val row = LayoutSdkComponentRowBinding.inflate(layoutInflater, group, false)
      row.componentTitle.setText(component.titleRes)
      row.componentTitle.setTextColor(style.ink)
      row.componentSummary.setTextColor(style.muted)
      row.componentIcon.setImageResource(component.iconRes)
      when (component.id) {
        "platforms" -> row.componentIcon.environmentIcon(style, style.ok, style.mint)
        "build-tools" -> row.componentIcon.environmentIcon(style, style.blue, style.ice)
        "ndk" -> row.componentIcon.environmentIcon(style, style.violet, style.lilac)
        else -> row.componentIcon.environmentIcon(style, style.hot, style.tint)
      }
      row.componentDetails.background = style.shape(style.page, 12)
      row.componentInstalled.setTextColor(style.ok)
      row.componentInstalled.background = style.shape(style.mint, 12)
      row.componentHeader.setOnClickListener {
        if (!expandedComponents.remove(component.id)) expandedComponents.add(component.id)
        bindRow(row, component)
      }
      group.addView(row.root)
      rows[component.id] = row
    }
  }

  private fun refreshRows() {
    for (component in components) rows[component.id]?.let { bindRow(it, component) }
  }

  private fun bindRow(row: LayoutSdkComponentRowBinding, component: Component) {
    val installed = component.installed()
    row.componentSummary.text = when {
      installed.isEmpty() -> getString(R.string.idepref_sdk_not_installed)
      component.id == "platform-tools" -> "adb"
      else -> installed.asReversed().joinToString(getString(R.string.build_env_version_separator)) {
        displayVersion(component, it)
      }
    }
    row.componentInstalled.isVisible = installed.isNotEmpty()
    row.componentInstalled.text = getString(R.string.acs_ui_sdk_installed, installed.size)
    val expanded = component.id in expandedComponents
    val style = host.environmentStyle
    row.componentChevron.imageTintList = android.content.res.ColorStateList.valueOf(
        if (expanded) style.hot else style.muted)
    row.componentDetails.isVisible = expanded
    row.componentChevron.setImageResource(
        if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right)
    ViewCompat.setStateDescription(row.componentHeader, getString(
        if (expanded) R.string.build_env_expanded else R.string.build_env_collapsed))
    if (!expanded) return

    val container = row.versionContainer
    container.removeAllViews()
    for (version in installed.asReversed()) addVersion(container, component, version, true)
    if (component.id == "build-tools" && installed.isNotEmpty()) {
      val selected = BuildPreferences.defaultBuildToolsVersion
      addAction(container, getString(
          if (selected.isBlank()) R.string.sdk_default_version_auto else R.string.sdk_default_version,
          selected)) { chooseDefaultVersion(installed) }
    }

    val optional = CMakeOptionalInstaller.VERSION
    val showOptional = isOptionalCMake(component, optional) && optional !in installed
    if (showOptional) addVersion(container, component, optional, false)
    val availableNow = available
    if (availableNow == null) {
      container.addEnvironmentHint(if (listLoaded) R.string.sdk_list_failed else R.string.sdk_loading_available)
      return
    }

    val all = component.availableOf(availableNow).filterNot {
      it in installed || isOptionalCMake(component, it)
    }
    val latestInstalled = installed.lastOrNull { component.id != "cmake" || it != optional }
    // 平台是不同项目的并列编译目标；其他组件保留原来的「高于已装版本」筛选。
    // 预发布后缀（36-ext18 / 38.0-beta1）要先剥掉再取主版本，否则 substringBefore('.')
    // 对无小数点的后缀版本返回原串，toIntOrNull()=null → 0，会被 API 下限误杀。
    //
    // ndk/cmake（arm 设备）：官方仓库全是 x86-64 宿主包，装了跑不了——可装
    // 列表只留镜像 arm64 版本；同时取消「高于已装」筛选（二者是并列编译目标，
    // 不同工程钉不同版本，装了 31 也要能装 29/28.2/27.3——PJA110 实测反馈）。
    // mirrorNative 为 null（清单还没拉到）时不过滤，避免短暂窗口显示不全；
    // x86 设备（官方包能跑）保持原逻辑。
    val toInstall = when {
      component.id == "platforms" -> all.filter {
        (it.substringBefore('.').substringBefore('-').toIntOrNull() ?: 0) >= MIN_USEFUL_PLATFORM_API
      }
      component.id in NATIVE_RUNNABLE_COMPONENTS && isArmDevice() -> {
        val mirror = mirrorNative
        if (mirror == null) all else all.filter { it in mirror }
      }
      latestInstalled == null -> all
      else -> all.filter { sdkVersionGreaterThan(it, latestInstalled) }
    }.asReversed()
    if (toInstall.isEmpty()) {
      if (!showOptional && installed.isEmpty()) container.addEnvironmentHint(R.string.sdk_all_installed)
      return
    }
    val showAll = component.id in expandedVersions
    val visibleCount = VISIBLE_VERSIONS - if (showOptional) 1 else 0
    for (version in if (showAll) toInstall else toInstall.take(visibleCount)) {
      addVersion(container, component, version, false)
    }
    if (toInstall.size > visibleCount) {
      addAction(container, if (showAll) getString(R.string.sdk_show_less)
          else getString(R.string.sdk_show_more, toInstall.size - visibleCount)) {
        if (!expandedVersions.remove(component.id)) expandedVersions.add(component.id)
        bindRow(row, component)
      }
    }
  }

  private fun addVersion(
      container: android.widget.LinearLayout,
      component: Component,
      version: String,
      installed: Boolean,
  ) {
    val style = host.environmentStyle
    if (container.childCount > 0) container.addEnvironmentDivider(style)
    val row = LayoutBuildEnvironmentVersionBinding.inflate(layoutInflater, container, false)
    row.styleVersion(style)
    row.versionTitle.text = displayVersion(component, version)
    val optional = isOptionalCMake(component, version)
    row.versionMeta.setText(when {
      optional && installed -> R.string.build_env_optional_installed
      optional -> R.string.build_env_optional_hint
      installed -> R.string.jdk_installed_label
      else -> R.string.jdk_not_installed
    })
    if (installed && component.id in NATIVE_RUNNABLE_COMPONENTS) {
      annotateNativeRunnable(row, component, version)
    } else if (!installed && !optional && component.id in NATIVE_RUNNABLE_COMPONENTS
        && isArmDevice()) {
      // 未安装行无法试跑，按「镜像清单有没有该版本的 arm64 包」标注来源——
      // 官方包在 arm 设备上是已知的 x86-64（不可运行），不提前说清楚就是让用户
      // 装完才发现踩坑（PJA110 2026-12-11 实测：4.1.0/4.1.2/30.x 装完全 ✗）。
      // optional cmake 行（4.5.1）有自己的「可选」标注，不在此覆盖。
      val mirror = mirrorNative
      if (mirror != null && version !in mirror) {
        row.versionMeta.text = getString(R.string.sdk_available_official_x86)
        row.versionMeta.setTextColor(MaterialColors.getColor(row.root, R.attr.colorError))
      } else if (mirror != null) {
        row.versionMeta.text = getString(R.string.sdk_available_mirror_arm)
        row.versionMeta.setTextColor(style.hot)
      }
    }
    if (optional) row.environmentBadge(style, getString(R.string.build_env_optional))
    val label = "${getString(component.titleRes)} ${displayVersion(component, version)}"
    if (installed) {
      row.versionMore.isVisible = true
      row.versionMore.contentDescription = getString(R.string.build_env_more_actions, label)
      row.versionMore.setOnClickListener { anchor ->
        PopupMenu(requireContext(), anchor).apply {
          menu.add(R.string.jdk_uninstall_action).setOnMenuItemClickListener {
            confirmUninstall(component, version)
            true
          }
        }.show()
      }
    } else {
      row.versionAction.isVisible = true
      row.versionAction.setText(R.string.jdk_install_action)
      row.versionAction.contentDescription = getString(R.string.build_env_install_item, label)
      row.versionAction.setOnClickListener { confirmInstall(component, version) }
    }
    container.addView(row.root)
  }

  private fun addAction(container: android.widget.LinearLayout, label: String, onClick: () -> Unit) {
    container.addView(MaterialButton(requireContext()).apply {
      backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
      elevation = 0f
      stateListAnimator = null
      text = label
      isAllCaps = false
      gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
      setTextAppearance(R.style.acs_ui_text_caption)
      setTextColor(host.environmentStyle.hot)
      minHeight = resources.getDimensionPixelSize(R.dimen.acs_ui_touch_target)
      setPaddingRelative(0, 0, 0, 0)
      setOnClickListener { onClick() }
    }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT))
  }

  /**
   * 给已装的 cmake / ndk 版本行做「能否在本机运行」试跑标注。
   *
   * <p><b>为什么必须试跑而不是看目录名</b>（黑鲨 2026-12-13 实测）：官方
   * sdkmanager / AGP 下载的 cmake 3.22.1、4.1.2 与 NDK 28.2 都是 x86-64 ELF，
   * arm64 设备 exec 直接 ENOEXEC；镜像装的 cmake 4.5.1 / NDK 29 目录名虽叫
   * `linux-x86_64`，内部却是 arm64 工具，能正常跑。UI 只列版本号时用户和 AI
   * 都无法分辨，照版本号选错构建就挂。
   *
   * <p>试跑真执行一次 `--version`（秒级）：cmake 复用 [Check.validateCMakeVersion]
   * （返回非 null 即可运行），ndk 用 [Check.validateNdkRunnable]。IO 线程跑、
   * 主线程回写。**结果不缓存**——每次进页面重试：换装版本后缓存的旧状态比
   * 没有标注更有害，而单次 `--version` 成本可忽略。
   *
   * <p>x86 设备（CI / 模拟器）上官方包试跑会成功，自然显示 ✓，无需按架构特判。
   *
   * <p>防串行：versionContainer 每次 bindRow 都整体重建，回写前校验行还挂在
   * 容器里且版本没变（不是 RecyclerView 的 position 回收，但「行被重建/复用」
   * 的竞态等价——旧协程回写新行会显示错版本的状态）。
   */
  private fun annotateNativeRunnable(
      row: LayoutBuildEnvironmentVersionBinding,
      component: Component,
      version: String,
  ) {
    // 初始显示中性「已安装」；试跑完成后原地替换为可运行/不可运行。
    viewLifecycleOwner.lifecycleScope.launch {
      val runnable = withContext(Dispatchers.IO) {
        if (component.id == "cmake") Check.validateCMakeVersion(version) != null
        else Check.validateNdkRunnable(version)
      }
      // 行已随容器重建/收起而失效：versionTitle 仍显示同一版本才回写，
      // 否则丢弃（新行会发起新一轮试跑）。
      val stale = row.root.parent == null || row.versionTitle.text.toString() != displayVersion(component, version)
      if (stale) return@launch
      if (runnable) {
        row.versionMeta.setText(R.string.ws_environment_runnable)
        row.versionMeta.setTextColor(host.environmentStyle.ok)
      } else {
        row.versionMeta.text = getString(R.string.sdk_runnable_incompatible, version)
        row.versionMeta.setTextColor(host.environmentStyle.error)
      }
    }
  }

  private fun displayVersion(component: Component, version: String): String = when (component.id) {
    "platforms" -> getString(R.string.build_env_api_level, version)
    "platform-tools" -> getString(component.titleRes)
    else -> version
  }

  private fun isOptionalCMake(component: Component, version: String): Boolean =
      component.id == "cmake" && version == CMakeOptionalInstaller.VERSION && CMakeOptionalInstaller.isSupported()

  private fun packageId(component: Component, version: String): String = when (component.id) {
    "platforms" -> "platforms;android-$version"
    "platform-tools" -> "platform-tools"
    else -> "${component.id};$version"
  }

  private fun chooseDefaultVersion(installed: List<String>) {
    if (!host.canStartOperation()) return
    val items = (listOf(getString(R.string.sdk_default_version_auto)) + installed).toTypedArray()
    val current = installed.indexOf(BuildPreferences.defaultBuildToolsVersion)
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.sdk_default_version_title)
        .setSingleChoiceItems(items, if (current >= 0) current + 1 else 0) { dialog, which ->
          BuildPreferences.defaultBuildToolsVersion = if (which == 0) "" else installed[which - 1]
          dialog.dismiss()
          refreshRows()
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun confirmInstall(component: Component, version: String) {
    if (!host.canStartOperation()) return
    // arm 设备上官方 ndk/cmake 是 x86-64：默认安装流程会装进一个跑不了的包
    // （PJA110 2026-12-11 实测踩坑）。镜像有该版本时直接换镜像源装（arm64 可运行），
    // 镜像没有的版本给出警示但仍允许安装——官方 sdkmanager 失败后的回退路径
    // （startInstall 的 ACS_FALLBACK_COMPONENTS）处理「版本镜像也没有」的情形。
    // optional cmake（4.5.1）走 CMakeOptionalInstaller 专属安装，不参与镜像路由。
    val mirror = mirrorNative
    val optional = isOptionalCMake(component, version)
    val armNative = component.id in NATIVE_RUNNABLE_COMPONENTS && isArmDevice() && !optional
    val useMirror = armNative && mirror != null && version in mirror
    if (armNative && !useMirror && mirror != null) {
      MaterialAlertDialogBuilder(requireContext())
          .setTitle(getString(R.string.sdk_install_confirm_title, packageId(component, version)))
          .setMessage(getString(R.string.sdk_install_confirm_arch_warning,
              mirror.filter { it != CMakeOptionalInstaller.VERSION }.joinToString(", ")))
          .setPositiveButton(android.R.string.ok) { _, _ -> startInstall(component, version) }
          .setNegativeButton(android.R.string.cancel, null)
          .show()
      return
    }
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(getString(R.string.sdk_install_confirm_title, packageId(component, version)))
        .setMessage(if (optional)
          getString(R.string.cfg_cmake_optional_install, version)
          else getString(R.string.sdk_install_confirm_message))
        .setPositiveButton(android.R.string.ok) { _, _ ->
          if (useMirror) startMirrorInstall(component, version) else startInstall(component, version)
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  /** 走 IDE 镜像安装 ndk/cmake（arm64 包，官方仓库装不出来的版本）。 */
  private fun startMirrorInstall(component: Component, version: String) {
    val context = requireContext()
    performOperation(R.string.sdk_installing, R.string.sdk_install_ok, R.string.sdk_install_failed,
        packageId(component, version)) { log ->
      withContext(Dispatchers.IO) {
        AcsSdkPackageInstaller.install(context, component.id, version, log::append)
      }
    }
  }

  private fun confirmUninstall(component: Component, version: String) {
    if (!host.canStartOperation()) return
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(getString(R.string.sdk_uninstall_confirm_title, packageId(component, version)))
        .setMessage(R.string.sdk_uninstall_confirm_message)
        .setPositiveButton(android.R.string.ok) { _, _ -> startUninstall(component, version) }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun loadAvailable() {
    viewLifecycleOwner.lifecycleScope.launch {
      available = withContext(Dispatchers.IO) { runCatching { installer.listAvailable() }.getOrNull() }
      // 镜像可装版本（本机架构）：与 loadAvailable 并行不必要——一次 IO 顺序拉即可
      // （10s 超时；失败置空，未安装行只显示中性的「未安装」而不是误导性的标注）。
      mirrorNative = withContext(Dispatchers.IO) { fetchMirrorNativeVersions() }
      listLoaded = true
      refreshStatusAndRows()
    }
  }

  /**
   * 镜像清单里**本机架构**可装的 ndk/cmake 版本（CMakeOptionalInstaller 的 4.5.1 恒定
   * 追加——它不在 manifest 里，走 ReleaseAssets 分发）。
   *
   * <p>用途：未安装的 ndk/cmake 行的「官方包 x86-64 / 镜像包可运行」标注，与
   * `confirmInstall` 的架构警示。与 SdkListTool.fetchMirrorVersions 同源同构
   * （同一份在线 manifest）；网络失败返回静态兜底（与 AI 工具的离线快照一致）。
   */
  private fun fetchMirrorNativeVersions(): Set<String> {
    val fallback =
        setOf("31.0.16996043", "29.0.14033849", "28.2.13676358", "27.3.13750724",
            "4.1.2", CMakeOptionalInstaller.VERSION)
    return try {
      val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: return fallback
      val url = java.net.URL(AcsProvider.getManifestUrl())
      val conn = url.openConnection() as java.net.HttpURLConnection
      conn.connectTimeout = 10_000
      conn.readTimeout = 10_000
      try {
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        val root = org.json.JSONObject(text)
        val packages = root.optJSONArray("packages") ?: return fallback
        val out = mutableSetOf<String>()
        for (i in 0 until packages.length()) {
          val pkg = packages.optJSONObject(i) ?: continue
          if (abi != pkg.optString("architecture")) continue
          val id = pkg.optString("id")
          if (id == "android-native-kit" || id == "android-cmake") {
            pkg.optString("version").takeIf { it.isNotEmpty() }?.let { out.add(it) }
          }
        }
        out.add(CMakeOptionalInstaller.VERSION)
        // 拉到了清单但本机架构没有原生包（x86 设备）：保持空集，UI 按「官方包」
        // 正常显示安装——x86 设备上官方包本来就能跑，不标警告。
        out
      } finally {
        conn.disconnect()
      }
    } catch (e: Exception) {
      fallback
    }
  }

  private fun startInstall(component: Component, version: String) {
    val context = requireContext()
    val fullId = packageId(component, version)
    performOperation(R.string.sdk_installing, R.string.sdk_install_ok, R.string.sdk_install_failed, fullId) { log ->
      if (isOptionalCMake(component, version)) {
        CMakeOptionalInstaller.install(context, log::append)
      } else {
        // 安装前确保 cmdline-tools ≥ 19：用户点安装时的等待可接受，且保证本次安装
        // 就用上新解析器（存量设备的 2.0 装不了 36.1+/37.x/38 的包名）。幂等——
        // 已是 19+ 或 19.0 目录已就位时立即返回，不重复下载。
        withContext(Dispatchers.IO) {
          runCatching { SdkManagerInstaller.upgradeCmdlineToolsIfNeeded(log::append) }
        }
        val ok = withContext(Dispatchers.IO) { installer.install(fullId, log::append) }
        if (!ok && component.id in ACS_FALLBACK_COMPONENTS) {
          log.append("[sdkmanager 失败，改用镜像]")
          withContext(Dispatchers.IO) {
            AcsSdkPackageInstaller.install(context, component.id, version, log::append)
          }
        } else ok
      }
    }
  }

  private fun startUninstall(component: Component, version: String) {
    performOperation(R.string.sdk_uninstalling, R.string.sdk_uninstall_ok, R.string.sdk_uninstall_failed,
        packageId(component, version)) { log ->
      if (component.id == "cmake" && CMakeOptionalInstaller.isManaged(version)) {
        CMakeOptionalInstaller.uninstall().also {
          if (!it) log.append(getString(R.string.cfg_cmake_remove_failed, version))
        }
      } else {
        withContext(Dispatchers.IO) { installer.uninstall(packageId(component, version), log::append) }
      }
    }
  }

  private fun performOperation(
      @StringRes running: Int,
      @StringRes success: Int,
      @StringRes failure: Int,
      packageId: String = "",
      action: suspend (BuildEnvironmentLog) -> Boolean,
  ) {
    val log = checkNotNull(output)
    viewLifecycleOwner.lifecycleScope.launch {
      host.runOperation {
        log.begin(getString(running, packageId))
        val ok = try {
          action(log)
        } catch (e: kotlinx.coroutines.CancellationException) {
          throw e
        } catch (e: Exception) {
          log.append(e.message ?: e.javaClass.simpleName)
          false
        }
        log.end(getString(if (ok) success else failure, packageId), ok)
        refreshStatusAndRows()
      }
    }
  }

  private fun fixPermissions() {
    if (!host.canStartOperation()) return
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(R.string.sdk_fix_perms_confirm_title)
        .setMessage(R.string.sdk_fix_perms_confirm_message)
        .setPositiveButton(android.R.string.ok) { _, _ ->
          performOperation(R.string.sdk_fix_perms_running, R.string.sdk_fix_perms_ok,
              R.string.sdk_fix_perms_failed) { log ->
            withContext(Dispatchers.IO) { installer.fixPermissions(log::append) }
          }
        }
        .setNegativeButton(android.R.string.cancel, null)
        .show()
  }

  private fun refreshStatusAndRows() {
    val reason = SdkManagerInstaller.unavailableReason()
    val blocked = SdkManagerInstaller.writeBlockedReason()
    val message = reason ?: blocked ?: if (listLoaded && available == null) getString(R.string.sdk_list_failed) else null
    binding.statusText.isVisible = message != null
    binding.statusText.text = message
    binding.fixPermsButton.isVisible = reason == null && blocked != null
    refreshRows()
  }

  override fun onSaveInstanceState(outState: Bundle) {
    super.onSaveInstanceState(outState)
    outState.putStringArrayList(STATE_COMPONENTS, ArrayList(expandedComponents))
    outState.putStringArrayList(STATE_VERSIONS, ArrayList(expandedVersions))
  }

  override fun onDestroyView() {
    super.onDestroyView()
    rows.clear()
    output = null
    _binding = null
  }

  private data class Component(
      val id: String,
      @StringRes val titleRes: Int,
      val iconRes: Int,
      val installed: () -> List<String>,
      val availableOf: (SdkManagerInstaller.AvailableSdk) -> List<String>,
  )

  private companion object {
    const val STATE_COMPONENTS = "expanded_components"
    const val STATE_VERSIONS = "expanded_versions"
    const val VISIBLE_VERSIONS = 4
    const val MIN_USEFUL_PLATFORM_API = 21
    val ACS_FALLBACK_COMPONENTS = setOf("ndk", "cmake")

    /** 需要「可运行性」试跑标注的组件（宿主二进制有架构匹配问题的只有这两个）。 */
    val NATIVE_RUNNABLE_COMPONENTS = setOf("ndk", "cmake")

    /** arm 设备：官方仓库的 ndk/cmake 宿主工具只有 x86-64，装了也跑不了。 */
    fun isArmDevice(): Boolean =
        getCpuArchitecture() == "arm64-v8a" || getCpuArchitecture() == "armeabi-v7a"

    fun sdkVersionGreaterThan(a: String, b: String): Boolean {
      val pa = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
      val pb = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
      for (i in 0 until maxOf(pa.size, pb.size)) {
        val result = pa.getOrElse(i) { 0 }.compareTo(pb.getOrElse(i) { 0 })
        if (result != 0) return result > 0
      }
      return false
    }
  }
}
