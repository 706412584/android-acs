---
name: redteam-passive-recon
description: 需要在不暴露自身的情况下收集目标资产情报时——被动信息收集：不接触目标主机，仅使用公开数据源
---

# 红队技能：passive-recon（移植自 dsh-purge）

- **适用角色**：recon
- **Android 可用性**：可直接用

## 本机可用性（Termux / Ubuntu proot）
被动收集全部走 HTTP（crt.sh、whois API、被动 DNS），curl 可完成，无需二进制。

示例（可直接照做或改编）：
```bash
curl -s "https://crt.sh/?q=%25.<域名>&output=json"
```

> **执行原则**：下面是原版方法学。凡本机可用的命令照做并在结果里如实标注「实际执行」；不可用的写明「该步骤需要 X（本机不可用），降级为 Y / 跳过」，不要编造执行结果。所有产出按落库纪律写入 redteam_* 工具。




## 数据源
- 证书透明日志（crt.sh）：`curl -s "https://crt.sh/?q=%25.<domain>&output=json" | jq -r '.[].name_value' | sort -u`
- DNS 记录：`dig +short <domain> A/AAAA/MX/TXT/NS`
- whois：注册人、网段、ASN
- 搜索引擎与代码托管平台：泄露的子域、密钥、内部地址
- 公开端口测绘数据（Shodan/Censys/FOFA 等，需授权 API）

## 落库要求
每条发现调用 redteam_asset_upsert，provenance 固定为 `passive`，tool 记录具体数据源。
