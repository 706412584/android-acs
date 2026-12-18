# ai-echo-tools（示例插件）

09 阶段 4 的最小 AI 工具来源插件示例：在 `activate()` 时解析 `SharedServices` 中的
`ToolSourceRegistry`（或回退到 ai-core 的插件服务），注册 `sample.ai-echo-tools` 来源，
提供只读工具 `echo`；`deactivate()` 注销来源并移除生命周期监听器。

- 跨插件参数/返回值只用 JDK 类型（`String` / `List` / `Map`）。
- 宿主 ai-core 未启用时不会崩溃，等待其 `onPluginActivated` 回调后自动注册。
- 构建：`./gradlew assemblePlugin` 产出 `build/plugin/ai-echo-tools.cgp`。
