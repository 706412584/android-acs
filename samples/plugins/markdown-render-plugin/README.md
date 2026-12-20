# markdown-render-plugin（示例插件）

展示 `FileOpenExtension` + `IdeUIService.openEditorTab` 的完整用法：

- 插件实现 `FileOpenExtension`，`canHandleFileOpen` 识别 `.md` / `.markdown` 等 Markdown 文件；
- `handleFileOpen` 记录待预览文件并调用
  `context.services.get(IdeUIService::class.java).openEditorTab(...)`，在编辑器标签栏内打开
  插件 Fragment 标签；旧宿主不支持时回退 `openPluginScreen(...)` 全屏页面；
- 宿主 `EditorHandlerActivity` 按插件 id 取 ClassLoader、挂载 `MarkdownRenderFragment`，
  标签可与代码编辑器标签切换/关闭，同一文件再次打开复用已有标签；
- Fragment 内用只读 WebView（禁用 JavaScript）展示自带的轻量 Markdown → HTML 渲染结果，
  支持标题、代码块、引用、列表、表格、强调、链接与深浅色配色，不依赖外部库或网络。

构建（仓库内离线示例）：

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew assemblePlugin --offline
```

产出 `build/plugin/markdown-render-plugin.cgp`。
