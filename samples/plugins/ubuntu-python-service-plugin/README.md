# ubuntu-python-service-plugin（示例插件）

演示 `IdeUbuntuService`（需 `ubuntu.services` 权限，`startService` 另需 `system.commands`）：

- `isUbuntuReady()` / `runCommand("python3 --version")`：在宿主现有 Ubuntu（proot）环境执行一次性命令；
- `startService("http", "python3 -m http.server 18081 --bind 127.0.0.1", port = 18081)`：启动插件私有的
  本地 Python HTTP 服务（端口 18081，避开本地 mock AI 常用的 18080），返回状态与端口就绪标记；
- `status` / `logs`（轮询读取）/ `stopService`：查询与停止；
- 插件设置页自带返回按钮（宿主只提供全屏容器，不提供工具栏/返回键）。

## 前置条件

- 宿主已安装 Ubuntu rootfs（设置 → 构建环境 → 工具链/Ubuntu）且其中 `python3` 可用（基础工具）；
- 编辑器里打开了一个项目（工作目录默认项目根，未打开项目返回 `Failed(NO_PROJECT)`）；
- 插件运行在宿主同 UID 下，权限是声明式访问控制，不是沙箱。

## 构建（仓库内离线示例）

在仓库根目录执行（示例工程没有自带 gradlew）：

```bash
JAVA_HOME=/path/to/jdk17 ./gradlew -p samples/plugins/ubuntu-python-service-plugin assemblePlugin --offline
```

产出 `samples/plugins/ubuntu-python-service-plugin/build/plugin/ubuntu-python-service-plugin.cgp`。
设备端可改用 AI 的 `plugin_build` 工具。

## 安装与使用

1. 设置 → 工作方式 → 插件管理 → 安装插件，选择上面的 `.cgp` 并启用；
2. 在编辑器中先打开一个项目。当前宿主尚未在设置页渲染 `SettingsExtension` 条目；示例页面可由
   插件全屏宿主直接打开（`openPluginScreen` 的同一宿主）：

   ```bash
   adb shell am start -n dev.acs.ide/com.tom.rv2ide.activities.PluginScreenActivity \
     --es org.appdevforall.codeonthego.plugins.extra.PLUGIN_ID sample.ubuntu-python-service \
     --es org.appdevforall.codeonthego.plugins.extra.FRAGMENT_CLASS_NAME com.example.ubuntupythonservice.UbuntuPythonServiceFragment \
     --es org.appdevforall.codeonthego.plugins.extra.TITLE "Ubuntu Python Service"
   ```

   （后续 UI 接入 `SettingsExtension` 后将从设置页入口进入。）
3. 在示例页面中：
   - 「检查 Ubuntu / Python」验证命令执行；
   - 「启动 HTTP 服务」在 Ubuntu 里启动 `python3 -m http.server 18081 --bind 127.0.0.1`，
     可在设备浏览器访问 `http://127.0.0.1:18081/` 查看项目目录；
   - 「刷新状态与日志」「停止服务」管理运行中的服务；
4. 插件禁用/卸载时宿主会停止该插件的服务并取消进行中的命令；服务不持久化、不自动重启，
   日志写在 `filesDir/ubuntu/plugin-services/<pluginId 哈希>/http.log`，卸载时清理。
