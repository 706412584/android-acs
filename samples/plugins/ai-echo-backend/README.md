# ai-echo-backend（示例插件）

09 阶段 4 的最小 AI 后端插件示例：实现 `LlmInferenceService.LlmBackend`，在 `activate()` 里通过
`LlmBackendRegistration.start()` 注册 `sample.ai-echo` 后端；`deactivate()`/`dispose()` 幂等注销。

- 只依赖 `plugin-api` 公共面（`IPlugin` / `PluginContext` / `LlmBackendRegistration` / `LlmInferenceService`）。
- 宿主未安装/未启用 ai-core 路由器时 `start()` 返回 false 并等待生命周期回调重新注册，不崩溃。
- 构建：`./gradlew assemblePlugin` 产出 `build/plugin/ai-echo-backend.cgp`（见仓库 `docs/PLUGIN_AUTHORING.md`）。
  离线/设备端请把 `plugin-maven-repo.zip` 解压后的本地仓库加入 `settings.gradle.kts` 的
  `dependencyResolutionManagement.repositories`，并使用 `compileOnly("org.appdevforall.codeonthego:plugin-api:1.0.0")`。
