package com.tom.rv2ide.templates

import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment as AndroidEnvironment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.provider.DocumentsContractCompat
import androidx.core.view.descendants
import androidx.core.view.doOnNextLayout
import com.google.android.material.textfield.TextInputLayout
import com.tom.rv2ide.ui.WorkspaceStyle
import androidx.databinding.DataBindingUtil
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.MaterialColors
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialSharedAxis
import com.tom.androidcodestudio.project.manager.PackageHelper
import com.tom.androidcodestudio.project.manager.builder.LanguageType
import com.tom.rv2ide.R
import com.tom.rv2ide.activities.FolderPickerActivity
import com.tom.rv2ide.activities.IDEConfigurations
import com.tom.rv2ide.databinding.DialogAtcWizardBinding
import com.tom.rv2ide.handlers.system.installer.CMakeOptionalInstaller
import com.tom.rv2ide.handlers.system.installer.SdkManagerInstaller
import com.tom.rv2ide.templates.android.Template
import com.tom.rv2ide.templates.android.TemplateRegistry
import com.tom.rv2ide.templates.android.etc.NativeCpp.Check
import com.tom.rv2ide.templates.preferences.Options
import com.tom.rv2ide.templates.preferences.WizardPreferences
import com.tom.rv2ide.utils.Environment
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AtcWizardDialog : BottomSheetDialogFragment() {

  private companion object {
    const val TAG = "AtcWizardDialog"
  }

  private var listener: AtcInterface.TemplateCreationListener? = null
  private var selectedTemplate: Template? = null
  private var configuredTemplate: Template? = null
  private lateinit var templateAdapter: TemplateAdapter
  private var showingOptions = false
  private var templatesScrollY = 0
  private val optionsBack = object : OnBackPressedCallback(false) {
    override fun handleOnBackPressed() = showTemplatePage()
  }
  private lateinit var colors: WorkspaceStyle
  private var buildOptionsExpanded = false
  private var _binding: DialogAtcWizardBinding? = null
  private val binding
    get() = _binding!!

  fun init(listener: AtcInterface.TemplateCreationListener?) {
    this.listener = listener
  }

  /**
   * 报告一次创建结果。
   *
   * <p><b>为什么需要兜底</b>：调用方可以完全不传 listener——实测
   * `MainActivity.kt:168` 就是 `AtcInterface().create(this)`（无 listener）。
   * 那样失败回调无处可去，用户看到的是「点创建 → 回到首页 → 什么都没发生」，
   * 完全不知道出了什么事（跨平台模板的「静默失败」报告就是这么来的）。
   *
   * <p>所以 listener 为 null 时兜底弹窗，不依赖调用方配合。
   * 成功时不提示——成功路径是「自动打开新项目」，本身已是反馈。
   */
  private fun notifyResult(success: Boolean, message: String, projectDir: File? = null) {
    val l = listener
    if (l != null) {
      if (projectDir != null) l.onTemplateCreated(success, message, projectDir)
      else l.onTemplateCreated(success, message)
      return
    }
    if (!success) {
      TemplateCreateFailure.show(context, message)
    }
  }

  override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
    val dialog = BottomSheetDialog(requireContext(), theme)
    val ctx = requireContext()

    _binding =
        DataBindingUtil.inflate(LayoutInflater.from(ctx), R.layout.dialog_atc_wizard, null, false)

    colors = WorkspaceStyle(ctx)
    dialog.onBackPressedDispatcher.addCallback(optionsBack)
    with(binding) {
      root.background = colors.shape(colors.page, radius = 28, bottom = false)
      pageTemplates.descendants.filterIsInstance<com.google.android.material.chip.Chip>().forEach(colors::chip)
      wizardContainer.descendants.filterIsInstance<TextInputLayout>().forEach(colors::field)
      colors.button(nextButton)
      colors.button(createButton)
      colors.button(backButton, colors.low, colors.ink)
      colors.button(buildOptionsHeader, colors.tint, colors.hot)
      changeTemplate.setTextColor(colors.hot)
      selectionTitle.setTypeface(selectionTitle.typeface, android.graphics.Typeface.BOLD)
      selectedTemplateTitle.setTextColor(colors.ink)
      selectedTemplateDescription.setTextColor(colors.muted)
    }
    setupSwitches()
    setupInputs(ctx)
    setupTemplatesGrid(ctx)
    setupButtons(ctx)

    com.tom.rv2ide.services.AssistantOverlayService.suppressWhileShown(
        dialog, this, "atc-wizard")
    dialog.setContentView(binding.root)
    dialog.behavior.maxHeight = (resources.displayMetrics.heightPixels * 0.85f).toInt()
    dialog.behavior.skipCollapsed = true
    dialog.setOnShowListener {
      dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
        sheet.layoutParams = sheet.layoutParams.apply {
          height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        }
      }
      dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
    }
    dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    return dialog
  }

  private fun setupSwitches() {
    with(binding) {
      useCMakeSwitch.visibility = View.GONE
      cmakeVersionButton.visibility = View.GONE
      cmakeVersionButton.setOnClickListener { selectCMakeVersion(requireContext()) }
      useKtsSwitch.isChecked = Options.OPT_USE_GRADLE_KTS

      useCMakeSwitch.setOnCheckedChangeListener { _, isChecked ->
        Options.OPT_BUILD_SYSTEM_USE_CMAKE = isChecked
        bindCMakeVersionButton()
      }

      useKtsSwitch.setOnCheckedChangeListener { _, isChecked ->
        Options.OPT_USE_GRADLE_KTS = isChecked
        bindBuildOptions()
      }

      ndkVersionButton.visibility = View.GONE
      ndkVersionButton.setOnClickListener { showNdkVersionPicker(requireContext()) }
    }
  }

  private fun setupInputs(ctx: Context) {
    val lastSaveLocation = WizardPreferences.getLastSaveLocation(ctx)
    val suffix = kotlin.random.Random.nextInt(100_000, 1_000_000).toString()
    binding.projectNameInput.setText("MyProject$suffix")
    binding.appDisplayNameInput.setText("MyProject$suffix")
    binding.packageNameInput.setText("com.example.myapp$suffix")
    binding.saveLocationInput.setText(lastSaveLocation ?: Environment.PROJECTS_DIR.absolutePath)

    listOf(
        binding.projectNameInput,
        binding.appDisplayNameInput,
        binding.packageNameInput,
        binding.saveLocationInput,
    ).forEach { input -> input.addTextChangedListener(SimpleTextWatcher { validateInputs() }) }
    validateInputs()

    binding.saveLocationLayout.setEndIconOnClickListener {
      (activity as? FragmentActivity)?.let { act ->
        FolderPickerActivity.onFolderPicked = { uriStr ->
          val path = SafResolver.resolveToPath(ctx, uriStr)
          binding.saveLocationInput.setText(path)
          WizardPreferences.setLastSaveLocation(ctx, path)
        }
        act.startActivity(Intent(act, FolderPickerActivity::class.java))
      }
    }

    setupDropdowns(ctx)
  }

  private fun setupDropdowns(ctx: Context) {
    val languageItems = arrayOf(ctx.getString(R.string.kotlin), ctx.getString(R.string.java))
    binding.languageInput.apply {
      setSimpleItems(languageItems)
      setText(languageItems[0], false)
      setOnClickListener { showDropDown() }
    }

    val sdkValues = Sdk.values()
    val minSdkDisplay = sdkValues.map { it.displayName() }.toTypedArray()
    val defIdx = sdkValues.indexOfFirst { it.api == 21 }.coerceAtLeast(0)
    Options.OPT_MIN_SDK = sdkValues.getOrNull(defIdx)?.api ?: 21
    binding.minSdkInput.apply {
      setSimpleItems(minSdkDisplay)
      setText(minSdkDisplay[defIdx], false)
      setOnClickListener { showDropDown() }
      setOnItemClickListener { parent, _, position, _ ->
        sdkValues.firstOrNull { it.displayName() == parent.getItemAtPosition(position).toString() }
            ?.let { Options.OPT_MIN_SDK = it.api }
      }
    }

    setupCompileSdkDropdown(ctx)

    val nativeLangValues = arrayOf("C++", "C")
    binding.nativeLanguageInput.apply {
      setSimpleItems(nativeLangValues)
      setText(nativeLangValues[0], false)
      setOnClickListener { showDropDown() }
      setOnItemClickListener { _, _, position, _ ->
        Options.OPT_NATIVE_LANGUAGE = if (position == 1) "c" else "cpp"
      }
    }
  }

  /**
   * compileSdk 下拉：**只列设备已安装的 platforms**。
   *
   * <p><b>为什么只列已装的</b>：compileSdk 对应 `$ANDROID_HOME/platforms/android-NN/`
   * 里的 android.jar，选一个没装的会让构建直接报「找不到 platform」。
   * 想装新平台请用 设置 → 构建与运行 → SDK 管理器。
   *
   * <p><b>为什么是项目级而非全局</b>：compileSdk 决定「能用哪些 API」，
   * 写进项目的 build.gradle，不同项目可以不同——这与 build-tools（设备级工具链）
   * 是两类东西。后者放在 SDK 管理器里设默认（见 `SdkManagerActivity`）。
   *
   * <p>默认取 `PROJECTS_COMPILE_SDK_VERSION`（36）——模板长期行为；设备上恰好没装
   * 该平台时退到已装列表中的最高版本，而不是硬写一个用不了的。
   *
   * <p>设备上一个 platforms 都没有时隐藏下拉：列空列表会让用户以为「没得选」
   * 而不是「还没装」。
   */
  private fun setupCompileSdkDropdown(ctx: Context) {
    // 平台目录名形如 `android-36` 或 **`android-37.2`**（带 minor）。
    // 早先这里用 `toIntOrNull()` 解析，带 minor 的会被**静默丢掉**——
    // 用户明明装了 37 却看不到它。改为分别解析主/次版本。
    val installed =
        SdkManagerInstaller.installedPlatforms()
            .mapNotNull { parsePlatformDir(it) }
            .distinctBy { it.major to it.minor }
            .sortedWith(compareByDescending<PlatformSdk> { it.major }.thenByDescending { it.minor })
    if (installed.isEmpty()) {
      binding.compileSdkInputLayout.visibility = View.GONE
      Options.OPT_COMPILE_SDK = PROJECTS_COMPILE_SDK_VERSION
      Options.OPT_COMPILE_SDK_MINOR = null
      return
    }
    // 默认：模板值（36）在列表里就用它，否则用最高可用版本。
    val default =
        installed.firstOrNull { it.major == PROJECTS_COMPILE_SDK_VERSION && it.minor == null }
            ?: installed.first()
    setCompileSdk(default)
    val labels = installed.map { it.label() }.toTypedArray()
    binding.compileSdkInput.apply {
      setSimpleItems(labels)
      setText(labels[installed.indexOf(default)], false)
      setOnClickListener { showDropDown() }
      setOnItemClickListener { parent, _, position, _ ->
        installed.firstOrNull { it.label() == parent.getItemAtPosition(position).toString() }
            ?.let(::setCompileSdk)
        bindBuildOptions()
      }
    }
  }

  /** 把选择写入全局 Options（主版本 + minor 一起，二者必须成对）。 */
  private fun setCompileSdk(sdk: PlatformSdk) {
    Options.OPT_COMPILE_SDK = sdk.major
    Options.OPT_COMPILE_SDK_MINOR = sdk.minor
  }

  private fun setupTemplatesGrid(ctx: Context) {
    val templates = TemplateRegistry.getAllTemplates()
    binding.templatesGrid.layoutManager = LinearLayoutManager(ctx)
    templateAdapter = TemplateAdapter(ctx, templates) { template ->
      selectedTemplate = template
      binding.selectionTitle.text = template?.displayName ?: getString(R.string.atc_select_one_template)
      binding.nextButton.isEnabled = template != null
    }
    binding.templatesGrid.adapter = templateAdapter
    binding.templatesGrid.itemAnimator = null
    binding.categoryAll.text = getString(R.string.atc_category_all_count, templates.size)
    binding.templateSearch.addTextChangedListener(SimpleTextWatcher { filterTemplates() })
    binding.templateCategories.setOnCheckedStateChangeListener { _, _ -> filterTemplates() }
    binding.resetTemplates.setOnClickListener {
      binding.templateSearch.text?.clear()
      binding.templateCategories.check(R.id.categoryAll)
    }
  }

  private fun filterTemplates() {
    val category = when (binding.templateCategories.checkedChipId) {
      R.id.categoryAndroid -> 0
      R.id.categoryNative -> 1
      R.id.categoryMcu -> 3
      R.id.categoryCross -> 2
      else -> null
    }
    val empty = templateAdapter.filter(binding.templateSearch.text.toString(), category) == 0
    binding.templatesEmpty.visibility = if (empty) View.VISIBLE else View.GONE
    binding.resetTemplates.visibility = if (empty) View.VISIBLE else View.GONE
  }

  private val templateInputs = mutableMapOf<Parameter<*>, () -> Any>()

  private fun bindTemplateInputs(template: Template) = with(binding.templateParameters) {
    removeAllViews()
    templateInputs.clear()
    val params = (template as? CgtTemplateAdapter)?.userParameters.orEmpty()
    visibility = if (params.isEmpty()) View.GONE else View.VISIBLE
    if (params.isEmpty()) return@with
    val ui = com.tom.rv2ide.ui.WorkspaceViews(context)
    addView(ui.label(getString(R.string.ws_template_options), 14, colors.hot, true).apply {
      setPadding(0, colors.dp(14), 0, colors.dp(6))
    })
    params.forEachIndexed { index, param ->
      val title = param.nameStr.orEmpty().ifBlank { getString(R.string.ws_parameter, index + 1) }
      when (param) {
        is StringParameter -> {
          val box = TextInputLayout(context, null, com.google.android.material.R.attr.textInputOutlinedStyle)
          val input = com.google.android.material.textfield.TextInputEditText(box.context).apply {
            isSingleLine = true
            setText(param.default)
          }
          box.hint = title
          box.addView(input, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
          colors.field(box)
          addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = colors.dp(8) })
          templateInputs[param] = { input.text.toString() }
        }
        is BooleanParameter -> {
          val toggle = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
            text = title
            isChecked = param.default
            minHeight = colors.dp(48)
            setTextColor(colors.ink)
          }
          addView(toggle, -1, -2)
          templateInputs[param] = { toggle.isChecked }
        }
      }
    }
  }

  private fun setupButtons(ctx: Context) {
    binding.backButton.setOnClickListener { showTemplatePage() }
    binding.changeTemplate.setOnClickListener { showTemplatePage() }
    binding.stepTemplates.setOnClickListener { if (showingOptions) showTemplatePage() }
    binding.wizardBack.setOnClickListener { if (showingOptions) showTemplatePage() else dismiss() }
    binding.nextButton.setOnClickListener {
      val template = selectedTemplate ?: return@setOnClickListener
      if (configuredTemplate !== template) {
        template.configureOptions()
        bindTemplateInputs(template)
        configuredTemplate = template
        // configureOptions 可能改了默认方言（如 Ubuntu 服务模板强制 KTS）；先回填开关，
        // 否则下面的 syncOptionsFromInputs 会用旧控件值把它覆盖掉。
        binding.useKtsSwitch.isChecked = Options.OPT_USE_GRADLE_KTS
      }
      syncOptionsFromInputs()
      if (template.javaClass.simpleName == "NativeCpp" && Options.OPT_SELECTED_NDK_VERSION == null) {
        validateNativeTemplate(ctx)
      } else {
        proceedToOptionsPage(ctx)
      }
    }
    binding.buildOptionsHeader.setOnClickListener {
      buildOptionsExpanded = !buildOptionsExpanded
      bindBuildOptions()
    }
    binding.createButton.setOnClickListener { createProject(ctx) }
    binding.selectedTemplateSurface.background = colors.shape(colors.card, stroke = colors.line)
    bindSteps()
  }

  private fun showTemplatePage() {
    if (!showingOptions) return
    showingOptions = false
    SheetTransitions.slide(binding.wizardContainer, binding.pageOptions, binding.pageTemplates,
        MaterialSharedAxis.X, false)
    binding.wizardActions.visibility = View.GONE
    binding.templateActions.visibility = View.VISIBLE
    bindSteps()
    binding.wizardScroll.doOnNextLayout { it.scrollTo(0, templatesScrollY) }
  }

  private fun bindSteps() {
    optionsBack.isEnabled = showingOptions
    binding.stepOptions.isEnabled = showingOptions
    listOf(binding.stepTemplates to !showingOptions, binding.stepOptions to showingOptions)
        .forEach { (button, active) ->
          button.cornerRadius = colors.dp(22)
          button.backgroundTintList = android.content.res.ColorStateList.valueOf(
              if (active) colors.tint else colors.low)
          button.setTextColor(if (active) colors.hot else colors.muted)
          button.typeface = if (active) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
          androidx.core.view.ViewCompat.setStateDescription(button,
              if (active) getString(R.string.atc_current_step) else null)
        }
  }

  private fun bindBuildOptions() {
    binding.buildOptionsBody.visibility = if (buildOptionsExpanded) View.VISIBLE else View.GONE
    binding.buildOptionsHeader.setIconResource(
        if (buildOptionsExpanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right)
    androidx.core.view.ViewCompat.setStateDescription(binding.buildOptionsHeader,
        getString(if (buildOptionsExpanded) R.string.build_env_expanded else R.string.build_env_collapsed))
    binding.buildOptionsHeader.text = getString(R.string.atc_build_options_summary,
        Options.OPT_COMPILE_SDK.toString() + (Options.OPT_COMPILE_SDK_MINOR?.let { ".$it" } ?: ""),
        if (Options.OPT_USE_GRADLE_KTS) "Kotlin DSL" else "Groovy")
  }

  private fun syncOptionsFromInputs() {
    Options.OPT_MIN_SDK = Sdk.values().firstOrNull {
      it.displayName() == binding.minSdkInput.text.toString()
    }?.api ?: 21
    binding.compileSdkInput.text.toString().let { label ->
      SdkManagerInstaller.installedPlatforms().mapNotNull { parsePlatformDir(it) }
          .firstOrNull { it.label() == label }?.let(::setCompileSdk)
    }
    Options.OPT_USE_GRADLE_KTS = binding.useKtsSwitch.isChecked
    Options.OPT_NATIVE_LANGUAGE = if (binding.nativeLanguageInput.text.toString() == "C") "c" else "cpp"
  }

  private fun bindCMakeVersionButton() {
    binding.cmakeVersionButton.apply {
      visibility =
          if (Options.OPT_IS_NATIVE_CPP && Options.OPT_BUILD_SYSTEM_USE_CMAKE) View.VISIBLE
          else View.GONE
      text = Options.OPT_CMAKE_VERSION?.let { getString(R.string.native_cmake_version_selected, it) }
          ?: getString(R.string.native_cmake_version_auto)
    }
  }

  private fun selectCMakeVersion(ctx: Context) {
    checkInBackground(
        getString(R.string.cfg_cmake_choose_version), getString(R.string.native_cmake_checking),
        check = {
          Check.getAllCMakeVersions().associateWith { Check.validateCMakeVersion(it) != null }
        },
    ) { runnable ->
      val versions = runnable.filterValues { it }.keys.toList()
      if (versions.isEmpty()) showCmakeError(ctx, runnable.keys)
      else showCMakeVersionPicker(ctx, versions)
    }
  }

  private fun <T> checkInBackground(
      title: String,
      message: String,
      check: () -> T,
      onChecked: (T) -> Unit,
  ) {
    val views = binding
    lifecycleScope.launch {
      val progress = showProgress(title, message)
      val result = try {
        withContext(Dispatchers.IO) { check() }
      } finally {
        progress.dismiss()
      }
      if (_binding === views && dialog?.isShowing == true) onChecked(result)
    }
  }

  private fun validateNativeTemplate(ctx: Context) {
    checkInBackground(
        "Checking NDK...", "Please wait while we validate your NDK installation.",
        check = {
          com.tom.rv2ide.utils.NdkUtils.logState()
          val highest = Check.getHighestNdkVersion()
          highest to (highest != null && Check.validateNdkVersion(highest))
        },
    ) { (highestNdk, valid) ->
      when {
        highestNdk == null -> showNdkError(ctx, getString(R.string.error_ndk_not_found_or_incompatible))
        !valid -> showNdkError(ctx, getString(R.string.error_ndk_incomplete, highestNdk))
        else -> {
          Options.OPT_SELECTED_NDK_VERSION = highestNdk
          // 进入选项后仍可切换到 ndk-build 或明确选择可选的 CMake。
          proceedToOptionsPage(ctx)
        }
      }
    }
  }

  /**
   * 没有可运行的 CMake 时的提示。
   *
   * <p>把「装了但架构不对」的版本号列出来。实测 Android SDK 官方仓库的 CMake
   * **只有 x86-64**，arm64 设备上装了也跑不了；只说「未找到 CMake」会让用户
   * 以为自己没装，于是反复重装同一个跑不起来的版本。
   */
  private fun showCmakeError(ctx: Context, broken: Collection<String>) {
    val detail = if (broken.isEmpty()) {
      getString(R.string.native_cmake_not_installed)
    } else {
      getString(R.string.native_cmake_versions_unusable, broken.joinToString(", "))
    }
    showAlert(getString(R.string.native_cmake_error_title), detail) {
      startActivity(Intent(ctx, IDEConfigurations::class.java))
    }
  }

  private fun showNdkError(ctx: Context, message: String) {
    showAlert(getString(R.string.native_error_title), message) {
      startActivity(Intent(ctx, IDEConfigurations::class.java))
    }
  }

  private fun proceedToOptionsPage(ctx: Context) {
    val views = binding
    views.root.post {
      if (_binding !== views) return@post
      // 返回重选模板时保留输入，只重算目录状态。
      validateInputs()

      // 语言是否可选由模板元数据决定：只支持一种源码语言时锁定下拉（QuickDevelop → Java；
      // Compose / RN / Flutter / Ubuntu 服务 → Kotlin），避免 UI 选项与生成结果不一致。
      val lockedLanguage = selectedTemplate?.supportedLanguages?.singleOrNull()
      binding.languageInput.isEnabled = lockedLanguage == null
      if (lockedLanguage != null) {
        binding.languageInput.setText(
            ctx.getString(if (lockedLanguage == "java") R.string.java else R.string.kotlin), false)
      }

      // 构建脚本方言由模板固定时（Flutter/CMP/Ubuntu → KTS，RN → Groovy）锁定开关，
      // 不再允许选一个实际会被忽略的方言。
      val forcedKts = selectedTemplate?.forcedUseGradleKts
      if (forcedKts != null) {
        Options.OPT_USE_GRADLE_KTS = forcedKts
      }
      binding.useKtsSwitch.isEnabled = forcedKts == null
      binding.useKtsSwitch.isChecked = Options.OPT_USE_GRADLE_KTS

      val isNative = Options.OPT_IS_NATIVE_CPP
      binding.useCMakeSwitch.visibility = if (isNative) View.VISIBLE else View.GONE
      binding.useCMakeSwitch.isChecked = Options.OPT_BUILD_SYSTEM_USE_CMAKE
      bindCMakeVersionButton()
      binding.nativeLanguageInputLayout.visibility = if (isNative) View.VISIBLE else View.GONE
      binding.ndkVersionButton.visibility = if (isNative) View.VISIBLE else View.GONE
      binding.ndkVersionButton.text = "NDK: ${Options.OPT_SELECTED_NDK_VERSION ?: "Auto"}"

      templatesScrollY = binding.wizardScroll.scrollY
      SheetTransitions.slide(
          binding.wizardContainer,
          binding.pageTemplates,
          binding.pageOptions,
          MaterialSharedAxis.X,
          true,
      )
      showingOptions = true
      binding.selectedTemplateTitle.text = selectedTemplate?.displayName
      binding.selectedTemplateDescription.text = selectedTemplate?.description
      binding.templateActions.visibility = View.GONE
      binding.wizardActions.visibility = View.VISIBLE
      bindSteps()
      bindBuildOptions()
      binding.wizardScroll.scrollTo(0, 0)
    }
  }

  private fun createProject(ctx: Context) {
    if (selectedTemplate == null || !validateInputs()) return
    if (!Options.OPT_IS_NATIVE_CPP || !Options.OPT_BUILD_SYSTEM_USE_CMAKE) {
      generateProject(ctx, cmakeVersion = null)
      return
    }

    val selected = Options.OPT_CMAKE_VERSION
    checkInBackground(
        getString(R.string.cfg_cmake_choose_version), getString(R.string.native_cmake_checking),
        check = {
          val versions = Check.getAllCMakeVersions()
          val version = Check.resolveRunnableCMakeVersion(selected, versions)
          val optional = CMakeOptionalInstaller.VERSION
          val needsSelection = version == null && selected == null && optional in versions &&
              Check.validateCMakeVersion(optional) != null
          Triple(version, versions, needsSelection)
        },
    ) { (version, versions, needsSelection) ->
      when {
        version != null -> generateProject(ctx, version)
        selected != null -> MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.native_cmake_error_title)
            .setMessage(getString(R.string.native_cmake_version_unusable, selected))
            .setPositiveButton(R.string.cfg_cmake_choose_version) { _, _ -> selectCMakeVersion(ctx) }
            .setNegativeButton(R.string.cancel, null)
            .show()
        needsSelection -> MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.native_cmake_error_title)
            .setMessage(R.string.native_cmake_version_required)
            .setPositiveButton(R.string.cfg_cmake_choose_version) { _, _ ->
              showCMakeVersionPicker(ctx, listOf(CMakeOptionalInstaller.VERSION))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
        else -> showCmakeError(ctx, versions)
      }
    }
  }

  private fun generateProject(ctx: Context, cmakeVersion: String?) {
    val proj = binding.projectNameInput.text.toString()
    val displayName = binding.appDisplayNameInput.text.toString()
    val pkg = binding.packageNameInput.text.toString()

    val lang =
        if (binding.languageInput.text?.toString()?.lowercase()?.startsWith("java") == true)
            LanguageType.JAVA
        else LanguageType.KOTLIN

    val sdkApi = Options.OPT_MIN_SDK ?: 21
    val savePath = binding.saveLocationInput.text.toString()
    val projectDir = File(savePath, proj)

    if (
        Options.OPT_IS_NATIVE_GAME_ACTIVITY == true &&
            WizardPreferences.getLastSaveLocation(ctx) != Environment.AT_ACSHOME_PROJECTS.toString()
    ) {
      requireAcsHomeProjectsDir()
      return
    }

    val template = selectedTemplate ?: return

    // 目录创建与「是否已存在」的判定都归 TemplateProjectCreator（r02 发布实测：
    // 这里先 mkdirs 预建、Creator 又一律拒绝已存在目录——向导 100% 撞上自己
    // 刚建的目录，全部项目创建报「目录已存在」）。这里只做 UI 特有的事。

    // 生成本体交给共享服务（AI 助手的 create_project 工具走同一条链路）：
    // 语言强制规则、失败清理、精简打包配置与 wrapper 换源都在那边。
    TemplateProjectCreator.create(
        ctx,
        TemplateProjectCreator.Request(
            template = if (template is CgtTemplateAdapter && templateInputs.isNotEmpty())
                template.withInputs(templateInputs.mapValues { it.value() }) else template,
            projectName = proj,
            packageName = pkg,
            displayName = displayName,
            language = lang,
            minSdk = sdkApi,
            useKts = Options.OPT_USE_GRADLE_KTS,
            saveLocation = File(savePath),
            cmakeVersion = cmakeVersion,
        ),
    ) { success, message, dir ->
      // 向导 listener 的两个回调形态：带目录给有 projectDir 重载的调用方
      // （MainActivity.openProject 链路），否则走旧签名。
      if (dir != null) notifyResult(success, message, dir)
      else notifyResult(success, message)
    }

    dismiss()
  }

  // 精简打包配置与 Gradle 镜像换源已搬入 TemplateProjectCreator（AI 工具共用）。

  private fun requireAcsHomeProjectsDir() {
    showAlert(
        "Invalid Save Location",
        "Game projects must be saved in the AndroidIDE-ACS home directory to work correctly.",
        "Automatically switch",
    ) {
      binding.saveLocationInput.setText(Environment.AT_ACSHOME_PROJECTS.toString())
      WizardPreferences.setLastSaveLocation(
          requireContext(),
          Environment.AT_ACSHOME_PROJECTS.toString(),
      )
    }
  }

  private fun validateInputs(): Boolean {
    val projectName = binding.projectNameInput.text?.toString().orEmpty()
    val displayName = binding.appDisplayNameInput.text?.toString().orEmpty()
    val packageName = binding.packageNameInput.text?.toString().orEmpty()
    val saveLocation = binding.saveLocationInput.text?.toString().orEmpty()
    val validLocation = saveLocation.isNotBlank() && File(saveLocation).isAbsolute
    val directoryError = when {
      !TemplateNames.isValidDirectoryName(projectName) -> R.string.atc_invalid_directory_name
      // 空目录放行（TemplateProjectCreator 会用掉它）；非空目录才拦——
      // 与创建服务同语义，避免 UI 拦了一个实际能建的名字。
      validLocation && run {
        val d = File(saveLocation, projectName)
        d.exists() && (!d.isDirectory || d.listFiles()?.isNotEmpty() == true)
      } -> R.string.atc_directory_exists
      else -> null
    }
    binding.projectNameLayout.error = directoryError?.let { getString(it) }
    binding.appDisplayNameLayout.error =
        if (TemplateNames.isValidDisplayName(displayName)) null
        else getString(R.string.atc_invalid_display_name)
    binding.packageNameLayout.error =
        if (PackageHelper.isValidPackageId(packageName)) null
        else getString(R.string.atc_invalid_package_name)
    binding.saveLocationLayout.error =
        if (validLocation) null else getString(R.string.atc_invalid_save_location)
    val valid = directoryError == null && binding.appDisplayNameLayout.error == null &&
        binding.packageNameLayout.error == null && validLocation
    binding.createButton.isEnabled = valid
    return valid
  }

  private fun showNdkVersionPicker(ctx: Context) {
    val versions = Check.getAllNdkVersions()
    if (versions.isEmpty()) {
      showAlert("No NDK Found", "No NDK versions are installed.")
      return
    }

    val versionLabels =
        versions.map { "$it ${if (Check.validateNdkVersion(it)) "✓" else "✗"}" }.toTypedArray()
    val currentIndex = versions.indexOf(Options.OPT_SELECTED_NDK_VERSION).coerceAtLeast(0)

    MaterialAlertDialogBuilder(ctx)
        .setTitle("Select NDK Version")
        .setSingleChoiceItems(versionLabels, currentIndex) { dialog, which ->
          val selectedVersion = versions[which]
          if (Check.validateNdkVersion(selectedVersion)) {
            Options.OPT_SELECTED_NDK_VERSION = selectedVersion
            binding.ndkVersionButton.text = "NDK: $selectedVersion"
            dialog.dismiss()
          } else {
            Toast.makeText(ctx, "Invalid NDK: $selectedVersion", Toast.LENGTH_SHORT).show()
          }
        }
        .setNegativeButton("Cancel", null)
        .show()
  }

  /**
   * 只列能在本机运行的版本。仅有可选版本时不提供「自动」，也不预选任何一项。
   */
  private fun showCMakeVersionPicker(ctx: Context, versions: List<String>) {
    val optional = CMakeOptionalInstaller.VERSION
    val choices: List<String?> = if (versions.any { it != optional }) listOf(null) + versions else versions
    val labels = choices.map { version ->
      when (version) {
        null -> getString(R.string.native_cmake_version_auto)
        optional -> getString(R.string.cfg_cmake_optional_version, version)
        else -> version
      }
    }.toTypedArray()

    MaterialAlertDialogBuilder(ctx)
        .setTitle(R.string.cfg_cmake_choose_version)
        .setSingleChoiceItems(labels, choices.indexOf(Options.OPT_CMAKE_VERSION)) { dialog, which ->
          Options.OPT_CMAKE_VERSION = choices[which]
          bindCMakeVersionButton()
          dialog.dismiss()
        }
        .setNegativeButton(R.string.cancel, null)
        .show()
  }

  private fun showAlert(
      title: String,
      message: String,
      positiveText: String = "OK",
      onPositive: (() -> Unit)? = null,
  ) {
    MaterialAlertDialogBuilder(requireContext())
        .setTitle(title)
        .setMessage(message)
        .setPositiveButton(positiveText) { _, _ -> onPositive?.invoke() }
        .setNegativeButton("Cancel", null)
        .show()
  }

  private fun showProgress(title: String, message: String) =
      MaterialAlertDialogBuilder(requireContext())
          .setTitle(title)
          .setMessage(message)
          .setCancelable(false)
          .create()
          .apply { show() }

  override fun onDestroyView() {
    super.onDestroyView()
    templateInputs.clear()
    configuredTemplate = null
    _binding = null
  }
}

class TemplateAdapter(
    private val ctx: Context,
    private val templates: List<Template>,
    private val onTemplateClick: (Template?) -> Unit,
) : RecyclerView.Adapter<TemplateVH>() {

  private val colors = WorkspaceStyle(ctx)
  private var visibleTemplates = templates
  private var selected: Template? = null

  fun filter(query: String, category: Int?): Int {
    visibleTemplates = templates.filter { template ->
      // 分类分组：0=Android 1=原生/游戏 2=跨平台 3=单片机。
      // 单片机（固件工程，无 Gradle）与原生（含 NDK 的 Android 工程）
      // 是不同世界，独立分类避免用户在「原生」里误选。
      val group = when {
        template.isCrossPlatform -> 2
        template.javaClass.simpleName in setOf(
            "McuEsp32Template", "McuStm32Template") -> 3
        template.javaClass.simpleName in setOf(
            "GameActivity", "NativeCpp", "LibGdx") -> 1
        else -> 0
      }
      (category == null || group == category) &&
          "${template.displayName} ${template.description}".contains(query.trim(), ignoreCase = true)
    }
    if (selected != null && selected !in visibleTemplates) {
      selected = null
      onTemplateClick(null)
    }
    notifyDataSetChanged()
    return visibleTemplates.size
  }

  override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TemplateVH {
    val row = LinearLayout(ctx).apply {
      orientation = LinearLayout.HORIZONTAL
      gravity = android.view.Gravity.CENTER_VERTICAL
      minimumHeight = 82.dp
      setPadding(12.dp, 12.dp, 6.dp, 12.dp)
      layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = 8.dp
      }
      isClickable = true
      isFocusable = true
    }
    val image = ImageView(ctx).apply {
      scaleType = ImageView.ScaleType.CENTER_INSIDE
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    row.addView(image, LinearLayout.LayoutParams(40.dp, 48.dp).apply { marginEnd = 12.dp })
    val copy = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    val title = TextView(ctx).apply { setTextAppearance(R.style.acs_ui_text_body); setTypeface(typeface, android.graphics.Typeface.BOLD) }
    val description = TextView(ctx).apply { setTextAppearance(R.style.acs_ui_text_caption); maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END }
    val badge = TextView(ctx).apply {
      setTextAppearance(R.style.acs_ui_text_caption)
      text = ctx.getString(R.string.template_cross_platform_badge)
      setTextColor(MaterialColors.getColor(this, R.attr.colorPrimary))
    }
    copy.addView(title)
    copy.addView(description)
    copy.addView(badge)
    row.addView(copy, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    val check = com.google.android.material.radiobutton.MaterialRadioButton(ctx).apply {
      isClickable = false
      isFocusable = false
      importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    row.addView(check)
    return TemplateVH(row, title, image, description, badge, check)
  }

  override fun onBindViewHolder(holder: TemplateVH, position: Int) {
    val template = visibleTemplates[position]
    holder.title.text = template.displayName
    holder.description.text = template.description
    holder.crossPlatformBadge.visibility = if (template.isCrossPlatform) View.VISIBLE else View.GONE
    holder.check.isChecked = selected === template
    holder.itemView.isSelected = selected === template
    holder.title.setTextColor(colors.ink)
    holder.description.setTextColor(colors.muted)
    holder.check.buttonTintList = colors.state(colors.hot, colors.muted, android.R.attr.state_checked)
    holder.itemView.background = colors.ripple(if (selected === template)
        colors.shape(colors.focus, stroke = colors.rim) else colors.shape(colors.card, stroke = colors.line))
    androidx.core.view.ViewCompat.setAccessibilityDelegate(holder.itemView,
        object : androidx.core.view.AccessibilityDelegateCompat() {
          override fun onInitializeAccessibilityNodeInfo(host: View, info: androidx.core.view.accessibility.AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.RadioButton"
            info.isCheckable = true
            info.isChecked = selected === template
          }
        })
    val resId = ctx.resources.getIdentifier(
        template.javaClass.simpleName.replace(Regex("([a-z])([A-Z])"), "$1_$2").lowercase(),
        "drawable", ctx.packageName)
    holder.image.setImageResource(if (resId != 0) resId else android.R.drawable.ic_menu_gallery)
    holder.itemView.setOnClickListener {
      val previous = visibleTemplates.indexOf(selected)
      selected = template
      if (previous >= 0) notifyItemChanged(previous)
      val current = visibleTemplates.indexOf(template)
      if (current >= 0) notifyItemChanged(current)
      onTemplateClick(template)
    }
  }

  override fun getItemCount() = visibleTemplates.size
}

class TemplateVH(
    row: View,
    val title: TextView,
    val image: ImageView,
    val description: TextView,
    val crossPlatformBadge: TextView,
    val check: com.google.android.material.radiobutton.MaterialRadioButton,
) : RecyclerView.ViewHolder(row)

class SimpleTextWatcher(private val afterChanged: (CharSequence?) -> Unit) :
    android.text.TextWatcher {
  override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

  override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

  override fun afterTextChanged(s: android.text.Editable?) = afterChanged(s)
}

private val Int.dp: Int
  get() = (this * android.content.res.Resources.getSystem().displayMetrics.density).toInt()

internal object SafResolver {
  private const val ANDROID_DOCS_AUTHORITY = "com.android.externalstorage.documents"

  fun resolveToPath(context: Context, uriStr: String): String {
    return try {
      val uri = Uri.parse(uriStr)
      val docUri =
          DocumentsContractCompat.buildDocumentUriUsingTree(
              uri,
              DocumentsContractCompat.getTreeDocumentId(uri)!!,
          ) ?: return Environment.PROJECTS_DIR.absolutePath

      val docId =
          DocumentsContractCompat.getDocumentId(docUri)
              ?: return Environment.PROJECTS_DIR.absolutePath

      when (docUri.authority) {
        "${context.packageName}.documents" -> docId
        ANDROID_DOCS_AUTHORITY -> {
          val split = docId.split(':')
          if (split.size != 2) return Environment.PROJECTS_DIR.absolutePath

          if (split[0] == "primary") {
            File(AndroidEnvironment.getExternalStorageDirectory(), split[1]).absolutePath
          } else {
            "/storage/${split[0]}/${split[1]}"
          }
        }
        else -> Environment.PROJECTS_DIR.absolutePath
      }
    } catch (e: Exception) {
      e.printStackTrace()
      Environment.PROJECTS_DIR.absolutePath
    }
  }
}

/**
 * 一个已安装的 SDK 平台：主版本 + 可选次要版本。
 *
 * <p>从 API 36 起 Google 引入了次要版本（`android-36` / `android-36.1` / `android-37.2`），
 * 目录名因此可能带 `.N` 后缀——早先按 `toIntOrNull()` 解析会把带 minor 的**静默丢掉**，
 * 用户明明装了 37 却在向导里看不到。这个类型与 [parsePlatformDir] 就是为修那个问题引入的。
 */
data class PlatformSdk(val major: Int, val minor: Int?) {

  /** 下拉里显示的文案；复用 `Sdk` 枚举的 displayName 与「最低 SDK」保持一致。 */
  fun label(): String {
    val base =
        Sdk.values().firstOrNull { it.api == major }?.displayName()
            ?: "API $major: Android $major"
    // 带 minor 时补后缀，如 `API 37: Android 17 [37.2]`。
    return if (minor == null) base else "$base [$major.$minor]"
  }
}

/**
 * 解析平台目录名：`android-36` → (36, null)，**`android-37.2` → (37, 2)**。
 *
 * <p>抽成顶层函数以便 JVM 单测（[AtcWizardDialog] 是 Fragment，测不了）；
 * 解析规则本身是纯函数，且正是曾经出错的地方，值得钉住。
 *
 * @return 不认识的形态返回 null（调用方跳过），而不是当成 0 混进列表
 */
fun parsePlatformDir(dirName: String): PlatformSdk? {
  val ver = dirName.removePrefix("android-")
  val parts = ver.split('.')
  val major = parts.getOrNull(0)?.toIntOrNull() ?: return null
  // 只有 "37.2" 这种才带 minor；"36" 的第二个元素不存在 → null。
  val minor = parts.getOrNull(1)?.toIntOrNull()
  return PlatformSdk(major, minor)
}
