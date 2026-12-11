package com.tom.rv2ide.ai.tool;

import com.tom.rv2ide.ai.tool.ProjectBindingPort.BindingDecision;
import com.tom.rv2ide.ai.tool.ProjectBindingPort.BindingIntent;
import com.tom.rv2ide.ai.tool.api.ToolCategory;
import com.tom.rv2ide.ai.tool.api.ToolNames;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** 只申请用户选择，不接受模型提供的路径；一次运行最多询问一次。 */
public final class RequestProjectBindingTool extends BaseTool {
  private final AtomicBoolean asked = new AtomicBoolean();

  @Override public String getName() { return ToolNames.REQUEST_PROJECT_BINDING; }
  @Override public ToolCategory getCategory() { return ToolCategory.READ; }
  @Override public boolean isAllowedInReadonlyMode() { return true; }
  @Override public String getDescription() {
    return "需要项目才能继续时，申请用户做出选择。普通聊天无需绑定。"
        + "intent=auto（默认）：用户在弹窗里选「创建新项目 / 绑定已有项目」；"
        + "用户明确想新建项目时传 intent=create；明确想用已有项目传 intent=bind。"
        + "若用户选择新建项目，返回内容会明确告知——接着 list_project_templates + create_project，"
        + "缺项目名/包名时用 ask_user_question 询问。用户拒绝后继续解释，"
        + "不得重复申请或猜测目录。";
  }

  @Override public JSONObject getParameters() throws org.json.JSONException {
    return new JSONObject().put("type", "object")
        .put("properties", new JSONObject()
            .put("reason", new JSONObject()
                .put("type", "string").put("description", "需要项目的具体原因"))
            .put("intent", new JSONObject()
                .put("type", "string")
                .put("enum", new JSONArray().put("auto").put("create").put("bind"))
                .put("description", "用户意图：auto=弹窗二选一（默认）；create=用户想新建项目；bind=用户想用已有项目")))
        .put("required", new JSONArray().put("reason"))
        .put("additionalProperties", false);
  }

  @Override public ToolResult execute(JSONObject input, ToolContext context) {
    Object value = input.opt("reason");
    if (!(value instanceof String)) return error("请用文字说明需要绑定项目的原因。");
    String reason = ((String) value).trim();
    if (reason.isEmpty()) return error("请说明需要绑定项目的原因。");
    if (input.has("path") || input.has("cwd") || input.has("project_path")) {
      return error("项目必须由用户选择，不能由模型指定路径。");
    }
    BindingIntent intent = parseIntent(input.optString("intent", "auto"));
    if (intent == null) {
      return error("intent 只能是 auto / create / bind，收到：" + input.optString("intent"));
    }
    ProjectBindingPort binding = context == null ? null : context.getProjectBinding();
    if (binding == null) return error("当前入口无法选择项目，请用户主动选择。");
    if (!binding.getWorkspacePath().isEmpty()) return ok("已绑定项目：" + binding.getWorkspacePath());
    if (!asked.compareAndSet(false, true)) return ok("本次任务已申请过项目绑定，请保持未绑定并继续解释。");
    try {
      BindingDecision decision = binding.requestBinding(reason, intent);
      switch (decision) {
        case BOUND:
          return ok("用户已绑定项目：" + binding.getWorkspacePath());
        case CREATE_REQUESTED:
          return ok("用户选择新建项目。请先 list_project_templates 获取模板，再 create_project 创建；"
              + "用户没给项目名/包名时用 ask_user_question 询问，不要编造。");
        case DECLINED:
        default:
          return ok("用户未绑定项目（拒绝、关闭或超时）。继续普通聊天；不要再次申请或访问项目。");
      }
    } catch (Exception e) {
      ExceptionUtils.restoreInterrupt(e);
      return error("项目绑定未完成：" + ExceptionUtils.describeException(e));
    }
  }

  private static BindingIntent parseIntent(String raw) {
    if (raw == null || raw.trim().isEmpty()) return BindingIntent.AUTO;
    switch (raw.trim()) {
      case "auto": return BindingIntent.AUTO;
      case "create": return BindingIntent.CREATE;
      case "bind": return BindingIntent.BIND;
      default: return null;
    }
  }
}
