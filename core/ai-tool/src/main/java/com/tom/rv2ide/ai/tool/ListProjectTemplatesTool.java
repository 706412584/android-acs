package com.tom.rv2ide.ai.tool;

import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolDisplayCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 列出创建项目向导支持的全部模板及其元数据。
 *
 * <p><b>为什么需要它</b>：create_project 需要一个稳定的 template_id，以及「每个模板要
 * 哪些参数」（Android 模板要包名、固件模板不要、原生模板要 NDK）——模型不查清单就只能
 * 猜，猜错包名/模板 id 就白烧一次调用。清单唯一来源是应用内的模板注册表（与创建项目
 * 向导同一份），不维护第二份。
 *
 * <p><b>为什么与 create_project 分开</b>：查清单是纯只读、不需要确认、未绑定会话也该
 * 可用（用户「帮我建个项目」的第一步就是看有什么模板）；创建是写操作，两者权限语义
 * 不同，合在一个工具里会让「查一下」也吃确认弹窗。
 */
public final class ListProjectTemplatesTool extends BaseTool {

  private final ProjectCreationPort port;

  public ListProjectTemplatesTool(ProjectCreationPort port) {
    this.port = port;
  }

  @Override
  public String getName() {
    return ToolNames.LIST_PROJECT_TEMPLATES;
  }

  @Override
  public String getDescription() {
    return "列出可用的项目模板（与创建项目向导同一清单），含 Android 应用、跨平台"
        + "（Compose Multiplatform / React Native / Flutter）与非 Android（ESP32/STM32 固件）"
        + "模板。返回每个模板的 id、适用场景、是否需要 package_name、是否需要 NDK。"
        + "创建项目前先调用它，把 template_id 和必填参数拿对。只读。";
  }

  @Override
  public ToolCategory getCategory() {
    return ToolCategory.READ;
  }

  @Override
  public ToolDisplayCategory getDisplayCategory() {
    return ToolDisplayCategory.GENERIC;
  }

  @Override
  public boolean isAllowedInReadonlyMode() {
    return true;
  }

  @Override
  public boolean isConcurrencySafe() {
    return true;
  }

  @Override
  public JSONObject getParameters() throws org.json.JSONException {
    return new JSONObject()
        .put("type", "object")
        .put("properties", new JSONObject())
        .put("additionalProperties", false);
  }

  @Override
  public ToolResult execute(JSONObject input, ToolContext context) {
    if (port == null) {
      return error("当前入口不支持项目创建，请使用界面上的创建项目向导。");
    }
    List<ProjectCreationPort.TemplateInfo> templates;
    try {
      templates = port.listTemplates();
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("读取模板清单失败：" + ExceptionUtils.describeException(e));
    }
    if (templates == null || templates.isEmpty()) {
      return error("模板清单为空（模板注册表异常），请使用界面上的创建项目向导。");
    }
    try {
      JSONArray array = new JSONArray();
      for (ProjectCreationPort.TemplateInfo info : templates) {
        JSONObject item = new JSONObject();
        item.put("id", info.id);
        item.put("display_name", info.displayName);
        if (info.description != null && !info.description.isEmpty()) {
          item.put("description", info.description);
        }
        item.put("kind", info.kind);
        JSONArray langs = new JSONArray();
        if (info.languages != null) {
          for (String language : info.languages) {
            langs.put(language);
          }
        }
        item.put("languages", langs);
        item.put("needs_package_name", info.needsPackage);
        item.put("needs_ndk", info.needsNdk);
        if (info.crossPlatform) {
          item.put("cross_platform", true);
        }
        if (info.requiresAcsHomeProjectsDir) {
          item.put("requires_acs_home_dir", true);
        }
        if (info.forcedUseKts != null) {
          item.put("forced_use_kts", info.forcedUseKts);
          item.put("build_script", info.forcedUseKts ? "kts" : "groovy");
        }
        array.put(item);
      }
      JSONObject result = new JSONObject();
      result.put("count", templates.size());
      result.put("templates", array);
      result.put(
          "usage",
          "用 create_project 创建；template_id 取这里的 id。"
              + "needs_package_name=true 的模板必须给 package_name（如 com.example.myapp），"
              + "缺失时先用 ask_user_question 询问用户，不要编造。"
              + "带 forced_use_kts/build_script 的模板构建脚本方言由模板固定，"
              + "languages 只有一种时源码语言也不可改。");
      return ok(ToolResult.truncateContent(result.toString()));
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("序列化模板清单失败：" + ExceptionUtils.describeException(e));
    }
  }
}
