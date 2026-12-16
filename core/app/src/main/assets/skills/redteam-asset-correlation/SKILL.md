---
name: redteam-asset-correlation
description: 信息收集阶段性收口，需要形成资产关系视图时——资产关联：域名↔IP↔C 段↔证书↔服务的图谱化
---

# 红队技能：asset-correlation（移植自 dsh-purge）

- **适用角色**：recon
- **Android 可用性**：可直接用

## 本机可用性（Termux / Ubuntu proot）
纯数据整理，无外部依赖；用 redteam_asset_link 写关系边。

> **执行原则**：下面是原版方法学。凡本机可用的命令照做并在结果里如实标注「实际执行」；不可用的写明「该步骤需要 X（本机不可用），降级为 Y / 跳过」，不要编造执行结果。所有产出按落库纪律写入 redteam_* 工具。


## 关联规则
- 域名解析 → `resolves` 边（domain → asset）
- C 段归属 → `contains` 边（segment → asset）
- 端口开放 → `exposes` 边（asset → port）
- 证书 SAN 共享 → `shares_cert` 边

## 落库要求
通过 redteam_asset_link 写入 edge 表；重复关系幂等。
