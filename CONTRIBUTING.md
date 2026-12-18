# Contributing to AndroidIDE-ACS

## 分支模型

- `dev`：集成分支，日常开发与推送目标（`git push origin dev`）。
- `main`：仅发布使用；不要直接向 `main` 推送。
- 特性分支从 `dev` 切出，合回 `dev`。

## 提交规范

- 仓库已有 `.commitlintrc.js`（cz-git 风格，按修改模块生成 scope）。
- 提交信息用简短 type(scope): subject，正文说明「为什么」与影响；例如：
  `fix(builder): 同步迁移时清理旧 build 输出`
- 提交前确保构建/测试/真机验证结论与改动一致；功能验收以日志触发为准。

## 开发环境

见 `docs/DEVELOPMENT.md`（Windows 本地构建、签名密钥、设备、CI）。构建命令与设备约束也见 `CLAUDE.md`。

## 代码与文档

- 架构与模块地图：`ARCHITECTURE.md`；重要决策记录在 `docs/adr/`（新增 ADR，不修改已接受 ADR）。
- 测试约定：`docs/testing.md`；评审清单：`REVIEW.md`；安全政策：`SECURITY.md`。
- 注释与文档保持中文（代码标识符保留原文）；新文件保留 GPL-3.0 版权头。
- 从其它项目（如 CodeOnTheGo）移植代码时：保留原版权头并注明出处；两边均为 GPL-3.0。

## PR 描述

建议包含：

1. 改了什么、为什么（关联 issue/文档）。
2. 验证：构建命令、单测/仪器测试、真机（设备 + 日志/截图证据）。
3. 风险与回滚方式（若涉及构建/发布/签名/存储迁移）。
4. 发布说明（若用户可见）：`whatsnew/<versionName>.md` 只写 3–8 行简短条目，不写叙事。
