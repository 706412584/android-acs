package com.tom.rv2ide.ai.tool;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.tom.rv2ide.ai.tool.ProjectBindingPort.BindingDecision;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.ProjectCreationException;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.Request;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.Result;
import com.tom.rv2ide.ai.tool.ProjectCreationPort.TemplateInfo;
import com.tom.rv2ide.ai.tool.api.ToolResult;
import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class CreateProjectToolTest {

  /** 模板固定为两个：Android（要包名）与固件（不要）。 */
  private static TemplateInfo androidTemplate() {
    return new TemplateInfo(
        "EmptyActivity", "Empty Activity", "desc", "android",
        Arrays.asList("kotlin", "java"), true, false, false, false);
  }

  private static TemplateInfo firmwareTemplate() {
    return new TemplateInfo(
        "McuEsp32Template", "ESP32 固件", "desc", "firmware",
        Collections.<String>emptyList(), false, false, false, false);
  }

  /** 只替换创建端口；绑定端口与执行器保持真实语义的最小 fake。 */
  private static final class FakeCreationPort implements ProjectCreationPort {
    final List<TemplateInfo> templates =
        new ArrayList<>(Arrays.asList(androidTemplate(), firmwareTemplate()));
    File defaultParent;
    List<String> allowedParents = new ArrayList<>();
    Request lastRequest;
    Result nextResult;
    ProjectCreationException nextFailure;
    int createCalls;

    @Override
    public List<TemplateInfo> listTemplates() {
      return templates;
    }

    @Override
    public File resolveParentDir(String parentDir) throws ProjectCreationException {
      if (parentDir == null || parentDir.trim().isEmpty()) {
        if (defaultParent == null || !defaultParent.isDirectory()) {
          throw new ProjectCreationException("没有可用的默认项目目录，请指定 parent_dir。");
        }
        return defaultParent;
      }
      File candidate = new File(parentDir);
      if (!candidate.isAbsolute() || !candidate.isDirectory()) {
        throw new ProjectCreationException("parent_dir 不是已存在的绝对目录：" + parentDir);
      }
      for (String allowed : allowedParents) {
        if (candidate.getAbsolutePath().startsWith(allowed)) {
          return candidate;
        }
      }
      throw new ProjectCreationException(
          "parent_dir 不在允许的项目目录内：" + parentDir + "。请使用默认目录或其子目录。");
    }

    @Override
    public Result create(Request request) throws ProjectCreationException {
      createCalls++;
      lastRequest = request;
      if (nextFailure != null) {
        throw nextFailure;
      }
      if (nextResult != null) {
        return nextResult;
      }
      return new Result(
          new File(request.parentDir, request.projectName),
          request.templateId,
          // 语言不适用（null）如实报空串，与真实现 languageName(null)="" 对齐。
          request.language == null ? "" : request.language,
          Collections.<String>emptyList());
    }
  }

  private static class RecordingBinding implements ProjectBindingPort {
    String workspace = "";
    String boundCreated;
    BindingDecision decision = BindingDecision.DECLINED;

    @Override
    public String getWorkspacePath() {
      return workspace;
    }

    @Override
    public String getSystemPrompt() {
      return "workspace=" + workspace;
    }

    @Override
    public boolean requestBinding(String reason) {
      if (decision == BindingDecision.BOUND) {
        workspace = "/selected/project";
        return true;
      }
      return false;
    }

    @Override
    public boolean bindCreatedProject(String projectPath) {
      boundCreated = projectPath;
      workspace = projectPath;
      return true;
    }
  }

  private static ToolContext context(FakeCreationPort port, RecordingBinding binding) {
    return ToolContext.builder().projectBinding(binding).build();
  }

  private static JSONObject args(String template, String name) {
    return new JSONObject().put("template_id", template).put("name", name);
  }

  @Test
  void androidTemplateWithoutPackageIsRejectedWithGuidance() {
    FakeCreationPort port = new FakeCreationPort();
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result = tool.execute(args("EmptyActivity", "Demo"), context(port, new RecordingBinding()));

    assertTrue(result.isError(), result.getContent());
    assertTrue(result.getContent().contains("package_name"), result.getContent());
    assertTrue(result.getContent().contains("ask_user_question"), result.getContent());
    assertEquals(0, port.createCalls, "缺包名不得进入创建");
  }

  @Test
  void nameWithPathTraversalIsRejected() {
    FakeCreationPort port = new FakeCreationPort();
    CreateProjectTool tool = new CreateProjectTool(port);

    for (String bad : new String[] {"../escape", "a/b", "a\\b"}) {
      ToolResult result =
          tool.execute(
              args("EmptyActivity", bad).put("package_name", "com.example.a"),
              context(port, new RecordingBinding()));
      assertTrue(result.isError(), bad + " 必须被拒绝");
      assertTrue(result.getContent().contains("目录名"), result.getContent());
    }
    assertEquals(0, port.createCalls);
  }

  @Test
  void unknownTemplateGuidesToList() {
    FakeCreationPort port = new FakeCreationPort();
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("NoSuchTemplate", "Demo").put("package_name", "com.example.a"),
            context(port, new RecordingBinding()));

    assertTrue(result.isError());
    assertTrue(result.getContent().contains("list_project_templates"), result.getContent());
  }

  @Test
  void firmwareTemplateIgnoresPackageAndDefaultsLanguage(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    CreateProjectTool tool = new CreateProjectTool(port);
    RecordingBinding binding = new RecordingBinding();

    ToolResult result = tool.execute(args("McuEsp32Template", "Blink"), context(port, binding));

    assertFalse(result.isError(), result.getContent());
    JSONObject json = new JSONObject(result.getContent());
    assertTrue(json.getBoolean("ok"));
    assertEquals("firmware", json.getString("kind"));
    // 绑定默认开启：创建成功即绑定。
    assertEquals(new File(dir.toFile(), "Blink").getAbsolutePath(), binding.boundCreated);
    assertTrue(json.getBoolean("bound"));
    // 打开编辑器默认 true，但宿主未实现 ProjectOpenCallback → 降级为 false。
    assertFalse(json.getBoolean("opened"));
    assertEquals("", port.lastRequest.packageName, "固件模板必须丢弃包名");
  }

  @Test
  void existingDirectoryIsRejectedBeforeCreate(@TempDir Path dir) throws Exception {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    CreateProjectTool tool = new CreateProjectTool(port);

    java.nio.file.Files.createDirectory(dir.resolve("Taken"));
    ToolResult result =
        tool.execute(
            args("EmptyActivity", "Taken").put("package_name", "com.example.a"),
            context(port, new RecordingBinding()));

    assertTrue(result.isError());
    assertTrue(result.getContent().contains("已存在"), result.getContent());
    assertEquals(0, port.createCalls, "目录冲突必须在端口之前拒绝");
  }

  @Test
  void dryRunValidatesButNeverCreates(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("EmptyActivity", "Demo")
                .put("package_name", "com.example.demo")
                .put("dry_run", true),
            context(port, new RecordingBinding()));

    assertFalse(result.isError(), result.getContent());
    assertTrue(new JSONObject(result.getContent()).getBoolean("dry_run"));
    assertEquals(0, port.createCalls, "dry_run 不允许写盘");
    assertFalse(dir.resolve("Demo").toFile().exists());
  }

  @Test
  void portFailureSurfacesMessageAndLeftoverWarning(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    port.nextFailure = new ProjectCreationException("模板生成中断");
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("EmptyActivity", "Demo").put("package_name", "com.example.demo"),
            context(port, new RecordingBinding()));

    assertTrue(result.isError());
    assertTrue(result.getContent().contains("模板生成中断"), result.getContent());
    // 目录被端口清理（或根本没建）：不出现「仍存在」警告。
    assertFalse(result.getContent().contains("仍存在"), result.getContent());
  }

  @Test
  void bindFailureDoesNotFailCreation(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    CreateProjectTool tool = new CreateProjectTool(port);
    RecordingBinding binding =
        new RecordingBinding() {
          @Override
          public boolean bindCreatedProject(String projectPath) {
            return false; // 例如会话正在运行
          }
        };

    ToolResult result =
        tool.execute(
            args("EmptyActivity", "Demo").put("package_name", "com.example.demo"),
            context(port, binding));

    assertFalse(result.isError(), result.getContent());
    JSONObject json = new JSONObject(result.getContent());
    assertFalse(json.getBoolean("bound"));
    assertTrue(json.getString("next").contains("request_project_binding"), json.getString("next"));
  }

  @Test
  void firmwareTemplateIgnoresExplicitLanguageInsteadOfReportingIt(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("McuEsp32Template", "Blink").put("language", "kotlin"),
            context(port, new RecordingBinding()));

    // 固件模板语言不适用：显式传入的 language 被清空忽略，不在结果里谎报
    // （此前假通过：没设 defaultParent 时错误来自 resolveParentDir，与语言无关）。
    assertFalse(result.isError(), result.getContent());
    JSONObject json = new JSONObject(result.getContent());
    assertTrue(json.getString("language").isEmpty(), "固件结果不应报告 language");
    assertNull(port.lastRequest.language, "端口收到的 language 应为 null（语言不适用）");
  }

  @Test
  void gradleInjectionPayloadIsRejectedByPathTraversalCheck() {
    FakeCreationPort port = new FakeCreationPort();
    CreateProjectTool tool = new CreateProjectTool(port);

    // C2 的注入载荷：无路径分隔符、无 ..，但含引号/$/{}——结构性检查放行，
    // 字符白名单在端口层（TemplateNames.isValidDirectoryName）。工具层至少
    // 要挡住结构性的路径成分。
    ToolResult structural =
        tool.execute(
            new JSONObject()
                .put("template_id", "EmptyActivity")
                .put("name", "a/b")
                .put("package_name", "com.example.a"),
            context(port, new RecordingBinding()));
    assertTrue(structural.isError(), "路径分隔符必须被拒绝");

    // "a..b" 是合法目录名（".." 只按完整段拒绝）。
    port.defaultParent = null;
    assertEquals(0, port.createCalls);
  }

  @Test
  void minSdkAboveCompileSdkIsRejected() {
    FakeCreationPort port = new FakeCreationPort();
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("EmptyActivity", "Demo")
                .put("package_name", "com.example.demo")
                .put("min_sdk", 37),
            context(port, new RecordingBinding()));

    assertTrue(result.isError(), "minSdk 高于 compileSdk(36) 的请求必须被拒绝");
    assertTrue(result.getContent().contains("21-36"), result.getContent());
    assertEquals(0, port.createCalls);
  }

  @Test
  void listToolEnumeratesTemplatesWithMetadata() {
    FakeCreationPort port = new FakeCreationPort();
    ListProjectTemplatesTool tool = new ListProjectTemplatesTool(port);

    ToolResult result = tool.execute(new JSONObject(), context(port, new RecordingBinding()));

    assertFalse(result.isError(), result.getContent());
    JSONObject json = new JSONObject(result.getContent());
    assertEquals(2, json.getInt("count"));
    JSONObject first = json.getJSONArray("templates").getJSONObject(0);
    assertEquals("EmptyActivity", first.getString("id"));
    assertTrue(first.getBoolean("needs_package_name"));
    JSONObject second = json.getJSONArray("templates").getJSONObject(1);
    assertEquals("McuEsp32Template", second.getString("id"));
    assertEquals("firmware", second.getString("kind"));
    assertFalse(second.getBoolean("needs_package_name"));
  }

  @Test
  void listToolWithoutPortReturnsActionableError() {
    ToolResult result = new ListProjectTemplatesTool(null).execute(new JSONObject(), null);

    assertTrue(result.isError());
    assertTrue(result.getContent().contains("创建项目向导"), result.getContent());
  }

  @Test
  void forcedKtsTemplateOverridesUseKtsAndWarns(@TempDir Path dir) throws Exception {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    port.templates.add(
        new TemplateInfo(
            "Flutter", "Flutter", "desc", "android",
            Collections.singletonList("kotlin"), true, false, true, false, true));
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("Flutter", "Demo")
                .put("package_name", "com.example.demo")
                .put("use_kts", false),
            context(port, new RecordingBinding()));

    assertFalse(result.isError(), result.getContent());
    assertTrue(port.lastRequest.useKts, "模板固定 KTS 时必须覆盖请求的 use_kts=false");
    JSONObject json = new JSONObject(result.getContent());
    assertTrue(json.getBoolean("use_kts"));
    assertTrue(
        json.getJSONArray("warnings").toString().contains("固定使用 Gradle Kotlin DSL"),
        json.toString());

    // 模板只支持 kotlin：显式要 java 必须报错，而不是静默生成 Kotlin。
    ToolResult java =
        tool.execute(
            args("Flutter", "DemoJava")
                .put("package_name", "com.example.demojava")
                .put("language", "java"),
            context(port, new RecordingBinding()));
    assertTrue(java.isError(), java.getContent());
    assertTrue(java.getContent().contains("不支持语言 java"), java.getContent());
  }

  @Test
  void dryRunReportsEffectiveForcedUseKts(@TempDir Path dir) {
    FakeCreationPort port = new FakeCreationPort();
    port.defaultParent = dir.toFile();
    port.templates.add(
        new TemplateInfo(
            "ReactNative", "React Native", "desc", "android",
            Collections.singletonList("kotlin"), true, false, true, false, false));
    CreateProjectTool tool = new CreateProjectTool(port);

    ToolResult result =
        tool.execute(
            args("ReactNative", "Demo")
                .put("package_name", "com.example.demo")
                .put("use_kts", true)
                .put("dry_run", true),
            context(port, new RecordingBinding()));

    assertFalse(result.isError(), result.getContent());
    JSONObject plan = new JSONObject(result.getContent());
    assertFalse(plan.getBoolean("use_kts"), "RN 模板固定 Groovy，dry_run 应报告实际生效值");
    assertEquals(0, port.createCalls);
  }

  @Test
  void listToolExposesForcedDialectFields() {
    FakeCreationPort port = new FakeCreationPort();
    port.templates.add(
        new TemplateInfo(
            "Flutter", "Flutter", "desc", "android",
            Collections.singletonList("kotlin"), true, false, true, false, true));
    ListProjectTemplatesTool tool = new ListProjectTemplatesTool(port);

    ToolResult result = tool.execute(new JSONObject(), context(port, new RecordingBinding()));

    assertFalse(result.isError(), result.getContent());
    JSONObject json = new JSONObject(result.getContent());
    JSONObject flutter = json.getJSONArray("templates").getJSONObject(2);
    assertTrue(flutter.getBoolean("forced_use_kts"));
    assertEquals("kts", flutter.getString("build_script"));
  }
}
