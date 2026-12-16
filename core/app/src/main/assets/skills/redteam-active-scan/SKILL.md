---
name: redteam-active-scan
description: 需要确认资产存活与开放端口时——主动端口与服务扫描（nmap/masscan），严格遵守授权范围
---

# 红队技能：active-scan（移植自 dsh-purge）

- **适用角色**：recon
- **Android 可用性**：部分可用

## 本机可用性（Termux / Ubuntu proot）
nmap 在 Termux 有社区包（pkg install nmap）可装；masscan 需要 raw socket（proot 下受限，通常不可用）。nmap 可用，masscan 降级为 nmap -T4。

示例（可直接照做或改编）：
```bash
pkg install nmap 2>/dev/null; nmap -sV --top-ports 1000 <target>
```

> **执行原则**：下面是原版方法学。凡本机可用的命令照做并在结果里如实标注「实际执行」；不可用的写明「该步骤需要 X（本机不可用），降级为 Y / 跳过」，不要编造执行结果。所有产出按落库纪律写入 redteam_* 工具。


## 前置检查
1. 确认目标 CIDR 在授权范围内。
2. 确认当前时间窗口允许主动扫描。

## 命令
- 快速存活：`nmap -sn <cidr>`
- 全端口（限速）：`nmap -sS -p- --min-rate 1000 -T4 <target> -oX runs/nmap-full.xml`
- 服务版本：`nmap -sV -sC -p <ports> <target> -oX runs/nmap-svc.xml`

## 本地已备好的工具（绝对路径，优先用它们，不要手搓）
| 用途 | 命令 |
| --- | --- |
| 端口扫描 | `nmap` / `masscan` / `~/.dsh/redteam/toolkit/naabu/naabu`（SYN 需 root，否则加 `-scan-type c`） |
| 内网综合扫描 | `~/.dsh/redteam/toolkit/fscan/fscan`（技能 fscan-intranet） |
| 内网测绘/指纹 | `~/.dsh/redteam/toolkit/gogo/gogo`（技能 gogo-intranet） |
| HTTP 探测（ProjectDiscovery） | `~/.local/bin/pd-httpx`（**注意：`/usr/bin/httpx` 是 Python httpx 库的 CLI，不是这个**） |
| 子域/解析 | `~/.dsh/redteam/toolkit/subfinder/subfinder`、`~/.dsh/redteam/toolkit/dnsx/dnsx` |
| POC 扫描 | `nuclei`（模板已在 `~/.local/nuclei-templates`） |
| 目录爆破 | `ffuf`、`~/.dsh/redteam/toolkit/dirsearch/dirsearch` |
| 隧道 | `~/.dsh/redteam/toolkit/suo5/suo5-linux-amd64`、`toolkit/chisel/chisel`、`toolkit/frp/{frpc,frps}` |
| 完整清单 | `~/.dsh/redteam/toolkit/清单.md`、`技能工具清单.md` |

`setup.sh` 不下载 dirsearch。`清单.md` 是说明文件，缺了不代表扫描器没装。Windows 与 ARM 构建也不在安装脚本里。

## 落库要求
provenance = `active`，tool = `nmap`/`masscan`，记录 scan_run。
