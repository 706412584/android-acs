package com.tom.rv2ide.ai.tool;

import java.io.File;
import java.util.List;

/**
 * 项目创建端口：create_project / list_project_templates 工具经它触达应用内的
 * 模板系统（{@code TemplateRegistry} 与向导共用的生成链路）。
 *
 * <p><b>为什么放端口层</b>：{@code core/ai-tool} 保持零 Android 依赖，而模板创建
 * 需要 {@code android.content.Context} 与向导同款的收尾（Gradle 镜像、精简打包配置）。
 * 工具只做参数校验与结果编排，创建本体由 app 层适配器实现。
 *
 * <p><b>临时目录契约</b>：实现必须在目标父目录旁的临时目录里生成，全部成功后原子
 * 移动到最终位置；任一步失败或取消都删除临时目录——失败不留半成品。
 */
public interface ProjectCreationPort {

  /** 模板的对外元数据（唯一来源是应用内模板注册表）。 */
  final class TemplateInfo {
    /** 模板 id（传给 create_project 的 template_id）。 */
    public final String id;
    /** 用户可见名称（与向导卡片一致）。 */
    public final String displayName;
    /** 模板一句话描述。 */
    public final String description;
    /** 模板大类：android / firmware / other。 */
    public final String kind;
    /** 支持的语言（"kotlin"/"java"）；空列表表示语言不适用（如纯 C 固件）。 */
    public final List<String> languages;
    /** 是否需要 package_name。 */
    public final boolean needsPackage;
    /** 是否是原生 C++ 模板（需要 NDK，可选 CMake）。 */
    public final boolean needsNdk;
    /** 是否是跨平台模板（Compose Multiplatform / RN / Flutter）。 */
    public final boolean crossPlatform;
    /** 是否强制保存在 ACS 主目录（GameActivity 的既有约束）。 */
    public final boolean requiresAcsHomeProjectsDir;

    /**
     * 构建脚本方言是否由模板固定：true=只生成 Gradle Kotlin DSL（.kts），false=只生成
     * Groovy，null=用户可选。Flutter/Compose Multiplatform/Ubuntu 服务固定 KTS，RN 固定 Groovy。
     */
    public final Boolean forcedUseKts;

    public TemplateInfo(
        String id,
        String displayName,
        String description,
        String kind,
        List<String> languages,
        boolean needsPackage,
        boolean needsNdk,
        boolean crossPlatform,
        boolean requiresAcsHomeProjectsDir) {
      this(id, displayName, description, kind, languages, needsPackage, needsNdk, crossPlatform,
          requiresAcsHomeProjectsDir, null);
    }

    public TemplateInfo(
        String id,
        String displayName,
        String description,
        String kind,
        List<String> languages,
        boolean needsPackage,
        boolean needsNdk,
        boolean crossPlatform,
        boolean requiresAcsHomeProjectsDir,
        Boolean forcedUseKts) {
      this.id = id;
      this.displayName = displayName;
      this.description = description;
      this.kind = kind;
      this.languages = languages;
      this.needsPackage = needsPackage;
      this.needsNdk = needsNdk;
      this.crossPlatform = crossPlatform;
      this.requiresAcsHomeProjectsDir = requiresAcsHomeProjectsDir;
      this.forcedUseKts = forcedUseKts;
    }
  }

  /** 列出全部可用模板（与创建项目向导同一注册表）。 */
  List<TemplateInfo> listTemplates();

  /**
   * 解析项目父目录。
   *
   * <p>空输入返回默认（上次保存位置或默认项目目录）。非空输入必须是**允许根目录之下**
   * 的真实存在目录——模型不能把项目建到任意路径。
   *
   * @throws ProjectCreationException 不可用时的原因（面向模型的文案）
   */
  File resolveParentDir(String parentDir) throws ProjectCreationException;

  /** 创建请求。字段语义与 create_project 工具参数一一对应（dry_run 在工具层短路，不进端口）。 */
  final class Request {
    public final String templateId;
    public final String projectName;
    /** Android 模板的包名；空串表示模板不需要包名（固件等）。 */
    public final String packageName;
    /** null 表示用 projectName。 */
    public final String displayName;
    /** "kotlin" / "java"；null 表示用模板默认。 */
    public final String language;
    public final int minSdk;
    public final boolean useKts;
    /** 目标父目录；最终项目目录 = parentDir/projectName。 */
    public final File parentDir;
    /** null = 自动选最高。 */
    public final String ndkVersion;
    /** null = 按设备可用性自动挑。 */
    public final String cmakeVersion;

    public Request(
        String templateId,
        String projectName,
        String packageName,
        String displayName,
        String language,
        int minSdk,
        boolean useKts,
        File parentDir,
        String ndkVersion,
        String cmakeVersion) {
      this.templateId = templateId;
      this.projectName = projectName;
      this.packageName = packageName;
      this.displayName = displayName;
      this.language = language;
      this.minSdk = minSdk;
      this.useKts = useKts;
      this.parentDir = parentDir;
      this.ndkVersion = ndkVersion;
      this.cmakeVersion = cmakeVersion;
    }
  }

  /** 创建结果。 */
  final class Result {
    public final File projectDir;
    public final String templateId;
    /** 最终语言（模板强制规则可能覆盖请求值）。 */
    public final String language;
    public final List<String> warnings;

    public Result(File projectDir, String templateId, String language, List<String> warnings) {
      this.projectDir = projectDir;
      this.templateId = templateId;
      this.language = language;
      this.warnings = warnings;
    }
  }

  /**
   * 创建项目。
   *
   * @throws ProjectCreationException 失败原因（含可执行的下一步建议）；实现保证失败时
   *     不留半成品目录。
   */
  Result create(Request request) throws ProjectCreationException;

  /** 创建失败：message 面向模型，应给出具体原因与可执行的下一步。 */
  final class ProjectCreationException extends Exception {
    public ProjectCreationException(String message) {
      super(message);
    }

    public ProjectCreationException(String message, Throwable cause) {
      super(message, cause);
    }
  }
}
