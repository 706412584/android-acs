# markdown-preview-plugin（示例插件）

01 P2 的 `EditorDecorationProvider` 示例：为 Markdown 标题（`#` 标记与标题文字）叠加前景色，
深色/浅色主题使用不同配色。宿主 `EditorDecorationBridge` 会把已启用插件的 provider 推入
`EditorDecorationRegistry`，tree-sitter span 生成器在基础高亮之上合并返回的区间。

- 只依赖 `plugin-api` 公共面（`IPlugin` / `EditorDecorationProvider` / `DecorationSpan`）。
- 构建：`./gradlew assemblePlugin` 产出 `build/plugin/markdown-preview-plugin.cgp`。
- 注意：装饰只对使用 tree-sitter 语言的文件生效（`LineSpansGenerator` 管线）。
