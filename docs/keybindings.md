# 键位（Keybindings）

> 来源：CoGo（`appdevforall/CodeOnTheGo`）命令与键位系统，Phase 1（命令层 + 键位层 + 文件 + 重载 + Esc）。
> 相关设计：`docs/cogo-port/03-commands-keybindings.md`。

## 文件位置

用户键位文件位于应用私有的 IDE home 目录：

```
~/.androidide/keybindings.json
```

终端里的 `~` 即 `<filesDir>/home`（`Environment.HOME`），与 `Environment.ANDROIDIDE_HOME`
（`<filesDir>/home/.androidide`）一致。文件不存在时只使用内置默认键位；可用
「打开键位文件」命令（默认 `Ctrl+Shift+Comma`）创建并打开它。

编辑器里保存该文件（或回到编辑器/主屏时）会自动重载，按**内容**判断是否变化。

## 文件格式

```json
{
  "version": 1,
  "bindings": [
    {
      "key": "ctrl+shift+e",
      "command": "ide.command.sidebar.show",
      "args": { "destination": "ide.editor.sidebar.fileTree" },
      "when": ["editor"],
      "inTextInput": true
    },
    { "key": "ctrl+s", "command": "-ide.editor.files.saveAll" }
  ]
}
```

顶层：

| 字段 | 必填 | 语义 |
| --- | --- | --- |
| `version` | 是 | 必须是 `1`，其它值整份文件拒绝 |
| `bindings` | 是 | 条目数组；非数组整份文件拒绝 |

条目：

| 字段 | 必填 | 语义 |
| --- | --- | --- |
| `key` | 是 | 单次按键，`ctrl+shift+e` 形式（修饰键 `ctrl` / `shift` / `alt` / `meta`，键名大小写不敏感，例如 `escape`、`f12`、`comma`、`1`）；**不支持多键序列** |
| `command` | 是 | 命令 ID 或 action ID；`-` 前缀表示解绑（只影响更低层） |
| `args` | 否 | JSON 对象；只对命令有效，按命令的参数 schema 校验 |
| `when` | 否 | 上下文名数组：`global` / `main` / `editor` / `modal`；缺省为 `["global"]` |
| `inTextInput` | 否 | 文本输入框有焦点时是否仍触发；默认 `false` |

## 上下文与优先级

- 激活的上下文：有对话框覆盖时只激活 `APP_GLOBAL` + `MODAL`；否则激活 `APP_GLOBAL` + 当前屏（`MAIN` / `EDITOR`）。
- 候选排序：**层优先**（用户层高于默认层）→ 覆盖上下文的**具体度**（`MODAL` > `EDITOR` > `MAIN` > `APP_GLOBAL`）→ 同层条目顺序（越后越优先）。
- 只响应首次 `ACTION_DOWN`（忽略重复与抬起）；AltGr（右 Alt）按下不匹配任何绑定。
- 命中第一个 `isEnabled` 的命令即消费按键；无命中时透传（`super.dispatchKeyEvent`）。
- `-` 解绑只移除**更低层**的绑定；带 `when` 时只扣掉指定上下文。

## 内置默认键位（Phase 1）

| 键 | 目标 | 上下文 | `inTextInput` |
| --- | --- | --- | --- |
| Ctrl+S | `ide.editor.files.saveAll` | EDITOR | false |
| Ctrl+F4 | `ide.editor.fileTab.close.current` | EDITOR | false |
| Ctrl+F | `ide.editor.find.inFile` | EDITOR | false |
| Ctrl+Shift+F | `ide.editor.find.inProject` | EDITOR | false |
| Ctrl+Alt+S | `ide.editor.sidebar.preferences` | EDITOR | false |
| Alt+F12 | `ide.command.openTerminal` | EDITOR | false |
| Alt+1 | `ide.command.sidebar.show`（`destination: ide.editor.sidebar.fileTree`） | EDITOR | true |
| Alt+4 | `ide.command.bottomPanel.show`（`tab: buildOutput`） | EDITOR | true |
| Escape | `ide.command.dismiss` | EDITOR | true |
| Ctrl+Shift+Comma | `ide.command.keymap.openFile` | EDITOR | true |

- `Ctrl+A/C/V/X/Z/Y/Space` 等文本编辑键留给 sora-editor 处理，默认不绑定。
- 底部面板 tab 词汇：`buildOutput` / `appLogs` / `terminal` / `ideLogs` / `diagnostics` / `searchResults`。
- 主屏命令与默认键位（`MAIN` 上下文）在 Phase 2 接入；文件树搜索（`Ctrl+Shift+N`）在 Phase 3 接入。

## 错误语义

- 坏条目（未知键名、未知上下文、类型不对、参数校验失败等）跳过并报告，其余条目继续生效；保存后第一个错误会以闪示条提示（`文件: 问题`）。
- 坏文件（非 JSON、缺少 `bindings`、`version` 不是 `1`）整份拒绝，默认层不受影响。
- 未注册且以 `ide.command.` 开头的命令 ID 视为拼写错误并报告；其它未解析 ID 保留，按下时再解析（action 或插件可能稍后注册）。

## 插件键位层（03 Phase 4）

层顺序固定为 **defaults < plugin < user**：插件默认键位不会覆盖用户绑定，用户可用 `-` 解绑插件层绑定。

- 插件实现 `UIExtension.getMainMenuItems()` 返回 `MenuItem.shortcut`（如 `Ctrl+Shift+P` /
  `ctrl+shift+p` / `Ctrl Shift P`）时，作为 `plugin:<pluginId>` 层的默认绑定，上下文为 `EDITOR`、
  文本输入框内不触发。
- 插件菜单项与工具栏动作都会注册为命令 ID `plugin.<pluginId>.<itemId>`（`PluginKeymapBridge`），
  因此即使插件没声明 `shortcut`，用户也能在 `keybindings.json` 中手动绑定：

```json
{ "key": "ctrl+alt+p", "command": "plugin.my.plugin.run", "when": ["editor"] }
```

- 通用入口命令 `ide.command.plugin.run` 接受 `plugin` 与 `item` 两个参数：

```json
{ "key": "ctrl+alt+p", "command": "ide.command.plugin.run",
  "args": { "plugin": "my.plugin", "item": "run" } }
```

- 插件禁用/卸载后，其键位层与 `plugin.*` 命令在下次刷新时移除，不留下残留引用；插件动作回调异常
  由宿主隔离并记录日志。
