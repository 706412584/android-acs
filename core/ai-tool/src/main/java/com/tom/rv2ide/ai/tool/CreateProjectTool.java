package com.tom.rv2ide.ai.tool;

import com.tom.rv2ide.ai.tool.ProjectBindingPort.BindingDecision;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.ProjectCreationException;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.Request;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.Result;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 用现有模板创建项目（与创建项目向导同一条生成链路）。
 *
 * <p><b>参数纪律</b>：项目名与包名缺失时返回错误引导模型用 ask_user_question 询问，
 * 不编造——包名写进生成的源码与清单，猜错了用户要全盘返工。
 *
 * <p><b>目录安全</b>：parent_dir 必须落在允许的根目录（默认项目目录、ACS 主目录）之下
 * 且真实存在可写；模型不能把项目建到任意路径。
 *
 * <p><b>失败不留半成品</b>：生成本体在 ProjectCreationPort 实现里，契约要求失败清理；
 * 本工具负责在端口异常后复核目录状态并把结果如实报给模型。
 */
public final class CreateProjectTool extends BaseTool {

  private final ProjectCreationPort port;

  public CreateProjectTool(ProjectCreationPort port) {
    this.port = port;
  }

  @Override
  public String getName() {
    return ToolNames.CREATE_PROJECT;
  }

  @Override
  public String getDescription() {
    return "用模板创建一个新项目（与创建项目向导同一套模板与生成链路），支持 Android 应用"
        + "与 ESP32/STM32 固件等非 Android 模板。先 list_project_templates 拿 template_id。"
        + "Android 模板的 package_name 必填——用户没说就用 ask_user_question 问，不要编造。"
        + "创建成功后默认把当前会话绑定到新项目（bind=false 可关）；可选打开到编辑器"
        + "（open_in_editor，默认 true）。dry_run=true 只校验不写盘。"
        + "更新已有项目不要用本工具：改配置/依赖用 file_edit 后 gradle_build 验证。";
  }

  @Override
  public ToolCategory getCategory() {
    // 在用户磁盘上新建目录树，写类。
    return ToolCategory.WRITE;
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return ToolDisplayCategory.GENERIC;
  }

  @Override
  public boolean needsConfirmation() {
    // 新建整个项目目录是重操作：CONFIRM 模式下要弹确认（AUTO 模式按既有语义放行）。
    return true;
  }

  @Override
  public boolean isAllowedInReadonlyMode() {
    return false;
  }

  @Override
  public boolean isConcurrencySafe() {
    // 串行：创建会读改全局 Options（模板 configureOptions），并发创建会互相踩。
    return false;
  }

  @Override
  public JSONObject getParameters() throws org.json.JSONException {
    JSONObject props = new JSONObject();
    props.put(
        "template_id",
        new JSONObject()
            .put("type", "string")
            .put("description", "模板 id，来自 list_project_templates（如 \"EmptyActivity\"）"));
    props.put(
        "name",
        new JSONObject()
            .put("type", "string")
            .put("description", "项目目录名（同时是 Gradle 工程名），不含路径分隔符"));
    props.put(
        "package_name",
        new JSONObject()
            .put("type", "string")
            .put("description", "Android 包名（如 com.example.myapp）。Android 模板必填；固件模板忽略"));
    props.put(
        "parent_dir",
        new JSONObject()
            .put("type", "string")
            .put("description", "项目父目录（绝对路径）。默认用上次保存位置或默认项目目录"));
    props.put(
        "language",
        new JSONObject()
            .put("type", "string")
            .put("enum", new JSONArray().put("kotlin").put("java"))
            .put("description", "源码语言，默认 kotlin。Compose/RN/Flutter 强制 kotlin、QuickDevelop 强制 java"));
    props.put(
        "display_name",
        new JSONObject()
            .put("type", "string")
            .put("description", "应用显示名，默认同 name"));
    props.put(
        "min_sdk",
        new JSONObject()
            .put("type", "integer")
            .put("description", "Android minSdk，默认 21"));
    props.put(
        "use_kts",
        new JSONObject()
            .put("type", "boolean")
            .put(
                "description",
                "Gradle Kotlin DSL（true）或 Groovy（false），默认 false。"
                    + "部分模板固定方言（见 list_project_templates 的 forced_use_kts/build_script），"
                    + "冲突时以模板为准并在结果 warnings 中说明"));
    props.put(
        "ndk_version",
        new JSONObject()
            .put("type", "string")
            .put(
                "description",
                "原生模板的 NDK 版本。**留空即可**：模板会自动选本设备可运行的最高版本"
                    + "（官方仓库的 NDK 宿主工具是 x86-64，arm64 设备只有 IDE 镜像的 NDK 可运行，"
                    + "自动选择已处理此事）。显式传入的版本需先经 sdk_list 确认已安装"));
    props.put(
        "cmake_version",
        new JSONObject()
            .put("type", "string")
            .put(
                "description",
                "原生模板的 CMake 版本。留空时 CMake 模板默认用 ndk-build；传入的版本必须"
                    + "是本设备可运行的（官方仓库的 cmake 均为 x86-64，arm64 设备只有 IDE 镜像"
                    + "提供的版本可运行，传错版本创建会被拒绝并提示可用版本）"));
    props.put(
        "bind",
        new JSONObject()
            .put("type", "boolean")
            .put("description", "创建成功后把当前会话绑定到新项目（默认 true）"));
    props.put(
        "open_in_editor",
        new JSONObject()
            .put("type", "boolean")
            .put("description", "创建成功后在编辑器打开新项目（默认 true；宿主不支持时自动降级）"));
    props.put(
        "dry_run",
        new JSONObject()
            .put("type", "boolean")
            .put("description", "只校验参数并返回计划，不写盘（默认 false）"));
    return new JSONObject()
        .put("type", "object")
        .put("properties", props)
        .put("required", new JSONArray().put("template_id").put("name"))
        .put("additionalProperties", false);
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    if (port == null) {
      return error("当前入口不支持项目创建，请使用界面上的创建项目向导。");
    }

    // ---- 参数解析与校验 ----
    String templateId = input.optString("template_id", "").trim();
    if (templateId.isEmpty()) {
      return error("template_id 不能为空。请先 list_project_templates 获取可用模板。");
    }
    String name = input.optString("name", "").trim();
    if (name.isEmpty()) {
      return error("name 不能为空。用户没说项目名时用 ask_user_question 询问，不要编造。");
    }
    // 防路径注入：项目名只能是目录名，不能借它跳出 parent_dir。
    // ".." 只按完整段拒绝（"a..b" 是合法目录名）；更严的字符白名单在端口层
    // （TemplateNames.isValidDirectoryName），这里只挡结构性的路径成分。
    if (name.contains("/") || name.contains("\\") || name.equals("..") || name.equals(".")) {
      return error("name 只能是目录名（不含路径分隔符，不能是 . 或 ..）：" + name);
    }

    String packageName = input.optString("package_name", "").trim();
    String language = input.optString("language", "").trim();
    if (!language.isEmpty() && !"kotlin".equals(language) && !"java".equals(language)) {
      return error("language 只能是 kotlin 或 java，收到：" + language);
    }

    String displayName = input.optString("display_name", "").trim();

    // minSdk 上限 36 与模板 compileSdk 对齐（37 会生成 minSdk>compileSdk 的废工程）。
    int minSdk = input.optInt("min_sdk", 21);
    if (minSdk < 21 || minSdk > 36) {
      return error("min_sdk 超出范围（21-36）：" + minSdk);
    }

    boolean requestedUseKts = input.optBoolean("use_kts", false);
    boolean useKtsSpecified = input.has("use_kts");
    boolean bind = input.optBoolean("bind", true);
    boolean openInEditor = input.optBoolean("open_in_editor", true);
    boolean dryRun = input.optBoolean("dry_run", false);

    String parentDirRaw = input.optString("parent_dir", "").trim();

    ProjectCreationPort.TemplateInfo info;
    try {
      info = findTemplate(templateId);
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("读取模板清单失败：" + ExceptionUtils.describeException(e));
    }
    if (info == null) {
      return error("模板不存在：" + templateId + "。请先 list_project_templates 获取可用 id。");
    }

    if (info.needsPackage && packageName.isEmpty()) {
      return error(
          "模板 " + templateId + " 需要 package_name（如 com.example.myapp）。"
              + "用户没指定时用 ask_user_question 询问，不要编造。");
    }
    if (!info.needsPackage) {
      packageName = "";
      // 语言不适用（固件）：显式传了的也忽略，不在结果里谎报。
      language = "";
    }
    if (!info.languages.isEmpty() && !info.languages.contains(language)) {
      if (language.isEmpty()) {
        language = info.languages.get(0);
      } else {
        return error("模板 " + templateId + " 不支持语言 " + language + "，可用：" + info.languages);
      }
    }
    // 模板固定构建脚本方言时以模板为准（Flutter/CMP/Ubuntu → KTS，RN → Groovy）；
    // 用户显式传了相反值会在结果 warnings 里说明，dry_run 也报告实际生效值。
    Boolean forcedUseKts = info.forcedUseKts;
    boolean useKts = forcedUseKts != null ? forcedUseKts : requestedUseKts;

    // ---- 父目录 ----
    File parentDir;
    try {
      parentDir = port.resolveParentDir(parentDirRaw);
    } catch (ProjectCreationException e) {
      return error(e.getMessage());
    }
    File projectDir = new File(parentDir, name);
    if (projectDir.exists()) {
      return error("目录已存在：" + projectDir.getAbsolutePath() + "。请换一个项目名或目录。");
    }

    if (dryRun) {
      JSONObject plan = new JSONObject();
      try {
        plan.put("ok", true);
        plan.put("dry_run", true);
        plan.put("template_id", templateId);
        plan.put("template_kind", info.kind);
        plan.put("project_dir", projectDir.getAbsolutePath());
        if (!packageName.isEmpty()) {
          plan.put("package_name", packageName);
        }
        if (!language.isEmpty()) {
          plan.put("language", language);
        }
        plan.put("min_sdk", minSdk);
        plan.put("use_kts", useKts);
      } catch (Exception e) {
        ExceptionUtils.restoreInterrupt(e);
        return error("序列化 dry_run 结果失败：" + ExceptionUtils.describeException(e));
      }
      return ok(plan.toString());
    }

    context.reportProgress("正在用模板 " + info.displayName + " 创建项目 " + name + "…");

    // ---- 创建 ----
    Request request =
        new Request(
            templateId,
            name,
            packageName,
            displayName.isEmpty() ? null : displayName,
            language.isEmpty() ? null : language,
            minSdk,
            useKts,
            parentDir,
            input.optString("ndk_version", "").trim().isEmpty()
                ? null
                : input.optString("ndk_version", "").trim(),
            input.optString("cmake_version", "").trim().isEmpty()
                ? null
                : input.optString("cmake_version", "").trim());
    Result result;
    try {
      result = port.create(request);
    } catch (ProjectCreationException e) {
      // 端口契约保证失败清理；这里复核一遍，把「清理失败」也如实报出来。
      String leftover = projectDir.exists() ? "（警告：失败后目录仍存在，可能为半成品）" : "";
      return error("创建失败：" + e.getMessage() + leftover);
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("创建失败：" + ExceptionUtils.describeException(e));
    }

    // ---- 绑定与打开 ----
    context.reportProgress("项目已创建：" + result.projectDir.getAbsolutePath());

    boolean bound = false;
    if (bind) {
      ProjectBindingPort binding = context.getProjectBinding();
      if (binding == null) {
        // 不报错：项目已经建好，绑定失败不应把创建判成失败。
        context.reportProgress("当前入口不支持会话绑定，跳过。");
      } else {
        try {
          bound = binding.bindCreatedProject(result.projectDir.getAbsolutePath());
        } catch (Exception e) {
          ExceptionUtils.restoreInterrupt(e);
          context.reportProgress("会话绑定失败：" + e.getMessage());
        }
        if (!bound) {
          context.reportProgress("会话未能绑定到新项目（可能正在运行或已绑定其他项目）。");
        }
      }
    }

    boolean opened = false;
    if (openInEditor) {
      // 与绑定同型：打开失败只降级提示，不能把「已建好+已绑定」的创建判成失败。
      try {
        opened = context.getSettings().openProjectInEditor(result.projectDir);
      } catch (Exception e) {
        ExceptionUtils.restoreInterrupt(e);
        context.reportProgress("打开新项目失败：" + ExceptionUtils.describeException(e));
      }
      if (!opened) {
        context.reportProgress("宿主不支持自动打开，请从主页打开新项目。");
      }
    }

    JSONObject json = new JSONObject();
    try {
      json.put("ok", true);
      json.put("project_dir", result.projectDir.getAbsolutePath());
      json.put("template_id", result.templateId);
      json.put("kind", info.kind);
      if (!packageName.isEmpty()) {
        json.put("package_name", packageName);
      }
      json.put("language", result.language);
      json.put("use_kts", useKts);
      json.put("bound", bound);
      json.put("opened", opened);
      List<String> warnings = new ArrayList<>();
      if (result.warnings != null) {
        warnings.addAll(result.warnings);
      }
      if (forcedUseKts != null && useKtsSpecified && requestedUseKts != forcedUseKts) {
        warnings.add(
            "模板 " + templateId + " 固定使用 "
                + (forcedUseKts ? "Gradle Kotlin DSL (.kts)" : "Groovy 构建脚本")
                + "，已忽略 use_kts=" + requestedUseKts);
      }
      if (!warnings.isEmpty()) {
        json.put("warnings", new JSONArray(warnings));
      }
      json.put(
          "next",
          bound
              ? "会话已绑定新项目，可直接读代码、改配置或 gradle_build。"
              : "会话未绑定（可 request_project_binding 绑定），项目目录见 project_dir。");
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("序列化结果失败：" + ExceptionUtils.describeException(e));
    }
    return ok(json.toString());
  }

  private ProjectCreationPort.TemplateInfo findTemplate(String templateId) throws Exception {
    for (ProjectCreationPort.TemplateInfo info : port.listTemplates()) {
      if (info.id.equals(templateId)) {
        return info;
      }
    }
    return null;
  }
}
