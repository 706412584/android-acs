# plugin-api 发布与兼容治理清单（01 P4 / 09 阶段 4）

> 契约文档：`docs/plugin-api.md`、`docs/PLUGIN_AUTHORING.md`、`PLUGIN_API_CHANGELOG.md`。
> 工作流：`.github/workflows/release-plugin-api.yml`（手工触发，发布到 `plugin-api-latest`）。

## 1. 发布资产（已发布）

| 资产 | 来源 | 说明 |
|---|---|---|
| `plugin-api.jar` | `:plugin-api:createPluginApiJar` | 插件编译期 API jar（`plugin-api-1.0.0.jar`） |
| `gradle-plugin.jar` | `plugin-api/plugin-builder` 发布产物 | builder 实现 jar |
| `plugin-maven-repo.zip` | `tools/plugin-sdk-package.py` | 离线 Maven 仓库（plugin-api POM/jar + builder marker/实现），固定 1980-02-01 时间戳 |
| `checksums.txt` | workflow 生成 | 上述资产 SHA-256 校验和 |

**三源同步（硬性）**：GitHub Release `plugin-api-latest` 与 Gitee 镜像仓库 Release **同名同内容**；
GitHub 转发站无需单独上传。上传后逐项核对资产名/大小并抽样下载校验 `checksums.txt` 与
`plugin-api/api/plugin-api.api` 的 ABI 快照。

> 当前状态（2026-12-19）：`Release plugin-api (manual)` 工作流已成功执行，GitHub Release
> `plugin-api-latest` 与 Gitee 镜像仓库 Release 均已上传同名同内容资产；GitHub 侧 `checksums.txt`
> 校验通过（`plugin-api.jar` 451067 bytes、`gradle-plugin.jar` 46629 bytes、
> `plugin-maven-repo.zip` 451328 bytes）。

## 2. 兼容矩阵（发布前验证）

- **API level / ABI**：`tools/plugin-api-snapshot.py --check`（源码面）+ `tools/plugin-api-abi-dump.py --check`
  （`javap -public -s` descriptor 面）；两者均在 CI `checks.yml`。
- **版本门禁**：`PluginCompatibility` 校验 `min_ide_version`/`max_ide_version`（忽略 `+` 构建元数据）；
  `dependencies` 缺失阻止激活并在依赖补齐后重试，阻塞原因经 `PluginInfo.loadError` 显示在插件管理页
  「异常」筛选与行状态（2026-12-26 修复接线）。单测 `PluginCompatibilityTest`。
- **R8 / release ABI keep**：release 构建未开启 minify（`core/app/build.gradle.kts` 仅
  `isShrinkResources=false`、无 R8），不存在裁剪 `plugin-api` 公共面的路径。2026-12-25 用
  `:plugin-api:bundleLibRuntimeToJarRelease` 的 `classes.jar` 跑 `tools/plugin-api-abi-dump.py --check`
  通过：与 debug 快照唯一的差异是 Kotlin `internal` 成员按变体改写后缀
  （`fixedEntryTime$plugin_api_debug` / `$plugin_api_release`），已让 ABI 工具忽略该变体内名并
  同步 `plugin-api/api/plugin-api.api`（5549 行）；debug 与 release jar 均 `--check` 通过。
- **升级/降级**：同一 `.cgp` 在新旧宿主上分别安装；范围外应明确失败并显示原因。2026-12-26 黑鲨实机
  兼容矩阵补录（宿主 `1.0.0+gh.r12-local`）：`min_ide_version 9.9.9` / `max_ide_version 0.9.0`
  拒绝 Toast 文案、`plugin.dependencies` 缺失阻塞与补齐恢复/冷启并行重试、同 id `1.0.0↔1.1.0`
  升降级；详见 `docs/cogo-port/01-p2-p4-wrapup-verification.md`「补充：实机兼容矩阵」。

## 3. 安全评审清单（发布前签字）

- [ ] 插件权限表与 `PluginManager` 服务包装一致（`system.commands`、`debugger.endpoints`、
      `filesystem.*`、`network.access`）；越权抛 `SecurityException`（`PluginServicePermissionMatrixTest` 覆盖构建/命令）。
- [ ] 路径白名单（`PluginPathAllowlist` / `PluginWorkingDirectory`）拒绝 `..`、符号链接与项目根外路径。
- [ ] 插件语言服务器：声明需 `system.commands`；空命令/非法环境变量在注册前拒绝；宿主高亮扩展名不可认领。
- [ ] 插件 `.cgt` 模板：保留名 `core` 拒绝、归档校验（条目/大小/路径穿越）、`extensions.jar` 默认禁用。
- [ ] 插件密钥使用独立 alias（`KeystoreSecretStore("acs_plugin_<id>_v1")`）；日志/异常不含明文密钥。
- [ ] 插件网络 URL 走 `ServerUrl` 判定；公网明文默认拒绝（`ProviderUrlValidator`/`ProviderUrlPolicy`）。
- [ ] 插件 Ubuntu 服务（`IdeUbuntuService`）：`ubuntu.services` 为除 `isUbuntuReady` 外全部方法门槛
      （`startService` 另需 `system.commands`），工作目录限制在项目根内；独立
      `PluginUbuntuServiceRegistry` 不写全局 `services.json`/不进全局服务列表/AI 工具/keepalive；
      禁用/卸载停服并取消命令，卸载清理 `ubuntu/plugin-services/<hash>/` 日志；rootfs 卸载先 `stopAll()`，
      快照/OCI 导入守卫计入插件服务；`IdeUbuntuServiceImplTest` / `PluginManagerUbuntuServiceTest` 覆盖。
      旧宿主因未知权限 key 拒绝声明 `ubuntu.services` 的插件；宿主版本未提升前 `min_ide_version` 无法
      区分同 `1.0.0+gh.rNN` 构建（后续发布任务再升 1.1.0）。
- [ ] 插件崩溃隔离：`PluginCrashTracker` / `recordPluginCrash`；搜索/动作回调异常不拖垮宿主。
- [ ] 插件运行在宿主进程/UID（非安全沙箱）已在作者指南与设置页说明；仅安装可信 `.cgp`。

## 4. 性能/崩溃基线（示例插件可用后补测）

- 多插件启动：冷启动到 `Plugins loaded: N installed` 耗时、常驻内存（0 / 3 / 10 插件）。
- 编辑器打开大文件（如 5k 行 Java）时插件语法/装饰/语言服务器对首帧与输入延迟的影响。
- 插件搜索超时（5s）与语言服务器崩溃重启次数（≤3）日志基线；崩溃记录进入 `PluginCrashTracker`。
- 基线结果记录在 `docs/cogo-port/01-09-06-03-04-nonui-verification.md` 的后续实测节。

### 实测（2026-12-19，黑鲨 9c18cb30 / Android 10，debug APK）

| 场景 | 结果 |
|---|---|
| 3 个示例插件冷启动 | 进程启动 → `Plugins loaded: 3 installed` **约 746 ms**（`12:54:10.597` → `12:54:11.343`）；插件加载异步，`MainActivity` 显示 +797 ms |
| 插件装载后的 crash tracker | `files/plugin_crash_counts.properties` 无任何条目（0 次崩溃） |
| 禁用/启用清理 | `markdown-preview` 禁用 `Disabled plugin`、装饰注册移除，启用后 `decorations active` 恢复；`ai-echo-backend` 注册/注销幂等 |

未测：0/10 插件规模、5k 行 Java 编辑延迟、搜索超时/语言服务器崩溃重启基线（需更大样本与设备时段）。

### 安全评审自动化核对（2026-12-19）

- `PluginServicePermissionMatrixTest`（构建/命令/共享服务/调试端点越权）通过；
- `PluginPathAllowlist`/`PluginWorkingDirectory` 路径拒绝、插件 LSP 空命令校验、`.cgt` 保留名/穿越拒绝、
  `extensions.jar` 默认禁用均有定向测试（见 `01-09-06-03-04-nonui-verification.md` §2/§3）；
- 插件密钥 alias 隔离（`acs_plugin_<id>_v1`）与 AI 服务商 alias（`acs_ai_provider_<id>_v1`）分离；
- 人工评审签字仍待评审人执行（本表不代替签字）。
