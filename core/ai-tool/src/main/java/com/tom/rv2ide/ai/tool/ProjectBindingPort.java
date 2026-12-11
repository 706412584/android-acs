package com.tom.rv2ide.ai.tool;

/**
 * 仅由宿主的用户选择更新；模型不能传入目录。实例只属于一次运行。
 *
 * <p><b>为什么新方法都用 default</b>：这个端口有多个实现方与测试 fake
 * （{@code RunProjectBinding}、{@code AgentSessionTest}、{@code ToolContextCopyTest} 等）。
 * 新语义以默认方法给出，旧实现不改一行也能继续编译，行为退化为既有语义；
 * 宿主实现覆写后新语义才生效。
 */
public interface ProjectBindingPort {
  String getWorkspacePath();

  /** 取消、拒绝、超时返回 false；持久化成功后才更新工作目录。 */
  boolean requestBinding(String reason) throws Exception;

  /** 当前项目与工具对应的完整系统提示词，在下一轮请求前刷新。 */
  String getSystemPrompt();

  /** 绑定询问的意图：模型从用户话语里读出的「新建还是绑定」。 */
  enum BindingIntent {
    /** 未明确：由用户在弹窗里选「创建新项目 / 绑定已有项目」。 */
    AUTO,
    /** 用户明确想新建项目。 */
    CREATE,
    /** 用户明确想用已有项目（保留旧行为：直接列最近项目）。 */
    BIND
  }

  /**
   * 绑定询问的结果。
   *
   * <p>与 boolean 的区别：用户可能选了「新建项目」——这不是绑定成功也不是拒绝，
   * 而是第三种决定，调用方（request_project_binding 工具）要据此引导模型走
   * create_project 链路，而不是把「要新建」误读成「拒绝」。
   */
  enum BindingDecision {
    /** 用户选了已有项目并持久化成功。 */
    BOUND,
    /** 用户拒绝、关闭、超时或取消。 */
    DECLINED,
    /** 用户选择新建项目；调用方应转而引导 create_project。 */
    CREATE_REQUESTED
  }

  /**
   * 带意图的绑定询问。
   *
   * <p>默认实现退化为旧 {@link #requestBinding(String)}（BOUND/DECLINED 两态），
   * 因此未升级的实现方与测试 fake 行为不变。
   */
  default BindingDecision requestBinding(String reason, BindingIntent intent) throws Exception {
    return requestBinding(reason) ? BindingDecision.BOUND : BindingDecision.DECLINED;
  }

  /**
   * 把本会话绑定到刚创建好的项目（create_project 成功后的收尾）。
   *
   * <p>与 {@code requestBinding} 的区别：这里**不需要用户再选一次**——用户刚在
   * 工具确认里批准了创建，目录也是刚生成的已知量。会话此前绑定了别的项目时，
   * 语义是「切到新项目」（旧项目数据不动）。
   *
   * @param projectPath 新项目的绝对路径
   * @return 绑定并持久化成功
   */
  default boolean bindCreatedProject(String projectPath) throws Exception {
    return false;
  }
}
