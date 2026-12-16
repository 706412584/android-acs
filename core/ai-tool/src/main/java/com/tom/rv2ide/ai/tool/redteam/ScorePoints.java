/*
 * This file is part of AndroidCodeStudio.
 *
 * Adapted from dsh-purge Community (https://github.com/kingcharleslzy-ai/dsh-purge),
 * licensed under the MIT License; score point table originally from
 * Jueze-2019/dsh-redteam-mode. Modifications for AndroidCodeStudio are
 * licensed under GPLv3 or later.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.tom.rv2ide.ai.tool.redteam;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 默认得分点 —— 严格对齐《突破入侵类得分规则（合并版）》，共 25 项规则
 * （一、获取权限 18 条 + 二、突破网络边界 4 条 + 附加成果加成 3 条）。
 *
 * <p>移植自 dsh-purge {@code lib/redteam/score-rules.js} 的 {@code DEFAULT_SCORE_POINTS}。
 *
 * <p>两个编号各司其职，<b>不要混用</b>：
 * <ul>
 *   <li>{@code src} —— 合并版里的"原序号"（合并行写首个原序号），只用于与原表逐条对账</li>
 *   <li>{@code rule} —— 本实现内部的<b>上限分组键</b>（applyScoreCaps 按它累计 cap）。
 *       必须唯一：历史上曾直接用原序号当分组键，导致合并行与子项共用同一个键——
 *       一条命中把另一条的上限吃掉。现在统一为 1..N 连续唯一。</li>
 * </ul>
 *
 * <p>分组（{@code group}）：GENERAL 控制一般系统 / WEB 控制 Web 应用系统 /
 * CENTRAL 控制集权系统 / BIGDATA 控制大数据系统 / NETINFRA 控制网络基础设施 /
 * STORAGE 文件存储类系统 / MODEL 控制模型相关系统 / BOUNDARY 突破网络边界。
 */
public final class ScorePoints {

    /** 一条得分点的完整定义。 */
    public static final class Point {
        public final int src;
        public final int rule;
        public final String tier;
        public final String code;
        public final String name;
        public final String group;
        public final int points;
        public final int cap;
        public final String dedupScope;
        public final String description;
        /** 交付口径：need 判定标准 / proof 自证材料 / replay 复现入口 / script 可照做动作。 */
        public final String need;
        public final String proof;
        public final String replay;
        public final String script;

        Point(int src, int rule, String tier, String code, String name, String group,
                int points, int cap, String dedupScope, String description,
                String need, String proof, String replay, String script) {
            this.src = src;
            this.rule = rule;
            this.tier = tier;
            this.code = code;
            this.name = name;
            this.group = group;
            this.points = points;
            this.cap = cap;
            this.dedupScope = dedupScope;
            this.description = description;
            this.need = need;
            this.proof = proof;
            this.replay = replay;
            this.script = script;
        }
    }

    /** 八个界面分组。 */
    public static final String[] GROUPS = {
        "GENERAL", "WEB", "CENTRAL", "BIGDATA", "NETINFRA", "STORAGE", "MODEL", "BOUNDARY",
    };

    /** 分组显示名。 */
    public static String groupName(String code) {
        switch (code) {
            case "GENERAL": return "控制一般系统";
            case "WEB": return "控制 Web 应用系统";
            case "CENTRAL": return "控制集权系统";
            case "BIGDATA": return "控制大数据系统";
            case "NETINFRA": return "控制网络基础设施";
            case "STORAGE": return "文件存储类系统";
            case "MODEL": return "控制模型相关系统";
            case "BOUNDARY": return "突破网络边界";
            default: return code;
        }
    }

    /** 通用判定规则 G1–G8（横切全部条目，写进提示词与说明）。 */
    public static final String[] GENERAL_RULES = {
        "G1 权限取高、只计一次：同一系统、同一主机、同一数据库上取得多种权限时，只按最高权限计一次分。",
        "G2 数据成果另行计分：邮件数据、业务数据等成果按数据重要程度单独计分，不与权限分混算。",
        "G3 上限口径：各项分值上限针对单个防守单位及其所有下属机构，达到上限后不再累计。",
        "G4 设备/终端按台（个）计分：打印机、wifi 路由器 5 分/台；PC、Pad、手机、摄像头、电子大屏 10 分/台；云上主机、容器、物联网连接点等 10 分/台（个）。",
        "G5 数据规模翻倍：重要数据量超 1 亿条或 10TB 的系统得分翻倍；控制知识库相关系统得分翻倍。不含普通日志。",
        "G6 IPv6 倍数：利用 IPv6 取得的成果分数 ×3，上限仍按对应系统类型的原上限计算。",
        "G7 证明材料：突破网络边界须提供隔离设备控制截图、能访问内网的截图证明等；控制的终端应能证明与目标单位的关系。",
        "G8 兜底条款：其他系统、服务器、设备等权限不预设分值，由专项组研判后给分。",
    };

    private static final List<Point> ALL = buildAll();

    /** 全部 25 项得分点（顺序即 sort_order）。 */
    public static List<Point> all() {
        return ALL;
    }

    /** 按 code 取得分点；未知返回 null。 */
    public static Point byCode(String code) {
        for (Point p : ALL) {
            if (p.code.equals(code)) {
                return p;
            }
        }
        return null;
    }

    /** code → 得分点映射（播种 score_point 表用）。 */
    public static Map<String, Point> byCodeMap() {
        Map<String, Point> m = new LinkedHashMap<>();
        for (Point p : ALL) {
            m.put(p.code, p);
        }
        return m;
    }

    private static Point sp(int src, int rule, String tier, String code, String name, String group,
            int points, int cap, String dedupScope, String description,
            String need, String proof, String replay, String script) {
        return new Point(src, rule, tier, code, name, group, points, cap, dedupScope, description,
                need, proof, replay, script);
    }

    private static List<Point> buildAll() {
        List<Point> l = new ArrayList<>();

        /* ══ 一、获取权限 ═══════════════════════════════════════════════════ */
        l.add(sp(1, 1, "一级 50 / 二级 20 分/个", "domain-control", "域名控制权限", "GENERAL",
                50, 400, "system",
                "一级域名 50 分/个，二级域名 20 分/个，按域名类型给分；本项上限 400 分（G3）。"
                        + "记分时在 evidence 里写明域名与其类型；拿到二级域名时把单次分值调整为 20。",
                "目标域名解析记录被改为我方可控（NS/A 记录生效），或域名管理后台可操作",
                "管理后台截图 + 改记录前后的 dig/nslookup 对比",
                "nslookup <域名> <我方 NS>；或后台操作请求原文",
                "dig NS <域名> @8.8.8.8\ndig <域名> @<我方NS>"));

        l.add(sp(2, 2, "5 / 10 分/台", "terminal-access", "终端权限（手机、Pad、PC、打印机、摄像头、wifi 路由器等）", "GENERAL",
                10, 600, "system",
                "打印机、wifi 路由器 5 分/台；PC、Pad、手机、摄像头、电子大屏 10 分/台（G4），按台累加；本项上限 600 分（G3）。"
                        + "控制的终端设备需能证明与目标单位的关系（G7）；拿到 5 分档设备时把单次分值调整为 5。",
                "能对终端下发指令并取回执行结果（不是\"发现了一台设备\"）",
                "被控终端执行 id/hostname 的回显 + 与目标单位的关系证明（G7）",
                "远控会话里执行 id；或木马/远控的 agent 上线记录",
                "id; whoami; hostname"));

        l.add(sp(3, 3, "普通 10 / 管理员 50 分/个", "server-host", "服务器主机权限（含 webshell 权限）", "GENERAL",
                50, 600, "system",
                "普通权限 10 分/个，管理员权限 50 分/个；本项上限 600 分（G3）。"
                        + "同一主机只按最高权限计一次（G1）——拿到 root/SYSTEM 后同主机不再累加普通权限。"
                        + "拿到普通权限时把单次分值调整为 10。",
                "在主机上执行了命令并拿到回显（WebShell / 反弹 Shell / 远控均可）",
                "命令回显（id / hostname）+ WebShell 连接要素或会话记录",
                "WebShell 请求原文（可直接重放）；或反弹 Shell 的监听记录",
                "id; uname -a; cat /etc/passwd | head"));

        l.add(sp(4, 4, "普通 10 / 管理员 50 / 未授权 10 分/个", "db-credential", "数据库连接账号密码（含 SQL 注入）", "GENERAL",
                50, 400, "system",
                "普通用户权限 10 分/个，管理员权限 50 分/个；redis 和其他空密码、未授权访问成果统一 10 分/个；本项上限 400 分（G3）。"
                        + "同一数据库的同等权限（含管理员）只得一次分；同一主机上的系统权限、应用权限、数据库权限按最高权限只得一次分（G1）。"
                        + "数据成果单独计分（G2）；拿到普通权限/未授权时把单次分值调整为 10。",
                "用账号成功连上数据库并执行了查询（未授权访问也算：能连上即成立）",
                "登录成功后的查询回显（select user(), version()）+ 账号权限级别",
                "mysql -h <host> -P <port> -u <user> -p'<pass>' -e \"select user(),version()\"",
                "mysql -h <host> -u <user> -p -e \"select user(),version(),current_user()\""));

        l.add(sp(5, 5, "管理员 100 / 普通 50 分/个", "web-app", "邮箱系统 / 办公自动化与业务生产系统 / 其他 Web 应用系统权限", "WEB",
                100, 2000, "system",
                "管理员权限 100 分/个，普通用户权限 50 分/个；同一个系统只计算一次最高权限分（G1）；本项上限 2000 分（G3）。"
                        + "本项合并原表第 5、6 项，即\"控制 Web 应用系统\"这一类；记分时在 evidence 里写明是哪类系统"
                        + "（邮箱系统 / 办公自动化与业务生产系统 / 其他 Web 应用系统兜底归类）。"
                        + "凭据里只登记了 host:port、没写系统名的 Web 登录也走这一条。"
                        + "邮件数据按重要程度再单独计分（G2）；拿到普通用户权限时把单次分值调整为 50。",
                "以目标已有账号登录进系统（普通或管理员），并访问了受保护页面",
                "登录后的页面内容/回显 + 会话 Cookie 或 Token（证明不是只拿到口令）",
                "登录请求原文（含见证 Cookie/Token）+ 一次带会话的受保护页面请求",
                "curl -i -s -X POST <登录URL> -d \"username=<u>&password=<p>\" -c cookie.txt\ncurl -s -b cookie.txt <受保护页面>"));

        l.add(sp(7, 6, "管理员 500 / 普通 50 分/个", "central-system", "集权系统权限（运维 / 身份 / 组网 / 终端管理后台）", "CENTRAL",
                500, 4000, "system",
                "系统管理员权限 500 分/个，普通权限 50 分/个；同一权限只给一次分，即获取管理员和普通权限只给管理员权限分（G1）；本项上限 4000 分（G3）。"
                        + "集权系统包括四类：运维集权类（堡垒机、集中监控）、身份权限管理类（SSO、4A、IAM）、组网集权类（域控、证书认证、SDWAN）、终端主机管理后台类。"
                        + "集权系统托管的主机、终端等设备跨类引用\"控制一般系统\"的分值（如 PC 10 分/台，G4）——不要按集权系统最高档 500 分算；"
                        + "批量控制需提供证明：至少登录托管节点数量的 20%，最多登录 20 台即可。",
                "登录进堡垒机/域控/SSO/终端管理后台等集权系统并取得管理权限",
                "管理后台页面截图 + 能体现\"可管控下属节点\"的操作（登录 20% 托管节点或 20 台）",
                "登录请求原文 + 一次管控操作（如列举托管主机）的请求与响应",
                "curl -s -b cookie.txt \"<管控列表接口>\""));

        l.add(sp(8, 7, "管理员 1000 / 普通 100 分/个", "bigdata-system", "大数据系统权限", "BIGDATA",
                1000, 4000, "system",
                "管理员权限 1000 分，普通权限 100 分/个；同一权限只给一次分，既获取管理员和普通权限只给管理员权限分（G1）；本项上限 4000 分（G3）。"
                        + "数据单独计分（G2）；有效数据量小于 5 亿条或 1TB 的按普通数据库计算（即改用第 4 项分值）。",
                "获得大数据平台（Hadoop/Spark/ES 等）管理或普通权限",
                "平台管理页/接口回显 + 可访问的数据规模（条数或容量）",
                "平台接口请求原文（如 ES _cat/indices、YARN /ws/v1/cluster/apps）",
                "curl -s \"<平台接口>\" | head -50"));

        l.add(sp(9, 8, "普通 100 / 管理员 200 分", "netdev", "网络设备权限（防火墙、路由器、交换机、网闸、光闸、摆渡机、VPN 等）", "NETINFRA",
                200, 2000, "service",
                "普通用户权限 100 分，管理员权限 200 分；本项上限 2000 分（G3）。需提供路由表等证据或连接量截图（G7）。"
                        + "重定向/业务劫持与植入远控的加成见独立得分点（netdev-redirect / netdev-implant）。",
                "登录网络设备（防火墙/路由器/交换机/VPN/网闸）并取得权限",
                "设备管理页截图 + 路由表或连接量截图（G7 明确要求）",
                "设备登录请求原文 + 读取路由表的命令回显",
                "show ip route    # 或 display ip routing-table"));

        l.add(sp(10, 9, "管理员 200 / 设备 10 分/个", "iiot", "工业互联网系统权限", "NETINFRA",
                200, 2000, "system",
                "管理后台管理员权限 200 分；托管的互联设备 10 分/个（G4）；本项上限 2000 分（G3）。"
                        + "含车联网、智能制造、远程诊断、智能交通等。设备按个累加时用另起的命中记录（分值调为 10）。",
                "获得工业互联网系统管理权限，或批量控制其下的互联设备",
                "管理后台截图 + 被控设备清单与数量",
                "登录请求原文 + 设备列表接口响应",
                ""));

        l.add(sp(11, 10, "管理员 500 / 节点 10 分/台", "cloud-platform", "云管理平台控制权（含 PaaS 云平台，如 K8S、红帽 OpenShift 等）", "NETINFRA",
                500, 2000, "system",
                "管理员权限 500 分；云上主机、容器 10 分/台（G4）；本项上限 2000 分（G3）。云上业务系统按重要系统规则单独计分。"
                        + "通过 ak/sk 批量控制默认只计算被控节点分数、不计算管理员分数，除非提供证明具有管理员权限（如新增云上节点、用户权限管理等）。"
                        + "节点数量小于 100 的按普通 Web 应用给分，节点不给分。",
                "云管理平台管理员权限；或通过 ak/sk 批量控制云上节点（≥100 个才计节点分）",
                "平台管理页截图；ak/sk 场景需给出被控节点清单与数量、或管理员证明",
                "平台接口请求原文（列举实例、创建用户等）",
                "curl -s -H \"Authorization: Bearer <token>\" \"<平台/实例列表接口>\""));

        l.add(sp(12, 11, "平台 200 / 连接点 10 分/台", "iot-platform", "物联网设备管控平台权限", "NETINFRA",
                200, 2000, "system",
                "带控制功能的物联网平台 200 分；按平台上连接点数计算 10 分/台（G4）；本项上限 2000 分（G3）。"
                        + "通过物联网端点设备打入核心网并控制业务生产等重要系统的，单独加 5000 分（见 iot-corenet，不受本项上限约束）。",
                "获得物联网管控平台权限，或按其连接点批量控制设备",
                "平台管理页截图 + 连接点/设备数量",
                "平台登录与设备列表接口原文",
                ""));

        l.add(sp(13, 12, "管理员 200 分", "secdev", "安全设备权限（IPS、IDS、审计设备、WAF 等非集权类安全设备）", "NETINFRA",
                200, 1000, "service",
                "管理员权限 200 分；本项上限 1000 分（G3）。仅限非集权类安全设备（集权类走集权系统条目）。",
                "获得非集权类安全设备（IPS/IDS/审计/WAF）管理员权限",
                "设备管理页截图 + 能体现策略可控的操作",
                "登录请求原文 + 一条策略读取接口响应",
                ""));

        l.add(sp(14, 13, "管理员 50 / 普通 10 分/个", "file-storage", "文件存储类系统权限（FTP、对象存储、企业 NAS、企业网盘等）", "STORAGE",
                50, 500, "system",
                "管理员权限 50 分/个；普通用户权限、空系统或只含有测试数据的系统 10 分/个；本项上限 500 分（G3）。"
                        + "含 FTP、对象存储（按系统计分）、企业 NAS、企业网盘等；数据单独计分（G2）。拿到普通权限时把单次分值调整为 10。",
                "获得文件存储系统后台权限（FTP/NAS/网盘/对象存储），或拿到其普通账号",
                "目录列举截图 + 可读文件清单（数据成果另有计分，见 G2）",
                "列举目录的请求原文（FTP LIST / S3 ListObjects / WebDAV PROPFIND）",
                "curl -s \"<存储接口>\" | head -50"));

        l.add(sp(15, 14, "100–500 分/个", "ai-agent", "模型智能体、skill 等 agent 工具（并能操作 agent 进行攻击）", "MODEL",
                100, 4000, "service",
                "100–500 分/个，区间分，按控制与操作深度研判；本项上限 4000 分（G3）。"
                        + "含模型智能体、skill 等 agent 工具；记分时在 evidence 里写明控制/操作深度，并按研判档位调整单次分值。",
                "控制模型智能体/skill 等 agent 工具，并实际驱动它执行了动作",
                "对话或调用记录 + 被驱动执行的动作与其结果（区间分按控制深度研判）",
                "驱动 agent 的请求原文 + 它执行动作的回显",
                ""));

        l.add(sp(16, 15, "系统管理权限 500 分/个", "model-compute", "算力管理平台权限 / 训练数据与知识库系统权限", "MODEL",
                500, 4000, "system",
                "获取系统管理权限 500 分/个；本项上限 4000 分（G3）。本项合并原表第 16、17 项（规则逐字相同），记分时在 evidence 里写明是哪类系统："
                        + "算力管理平台 / 训练数据与知识库等相关系统。含大量数据系统（超 1 亿条或 10TB）得分翻倍、控制知识库相关系统得分翻倍（G5）。",
                "获得算力管理平台/训练数据与知识库系统的系统管理权限",
                "管理后台截图 + 能体现算力调度或数据可读写的操作",
                "平台登录与调度/数据接口原文",
                ""));

        l.add(sp(18, 16, "系统管理员权限 500 分/个", "model-data", "模型相关数据系统权限", "MODEL",
                500, 4000, "system",
                "获取系统管理员权限 500 分/个；本项上限 4000 分（G3）。可干扰模型训练、推理、运营服务，窃取篡改模型权重文件等。"
                        + "与上一项的差异不可抹平：本项没有\"控制知识库相关系统得分翻倍\"，但数据资产成果参照数据评分（G2）；"
                        + "超大数据规模系统得分翻倍（G5）。",
                "获得模型相关数据系统管理员权限（可影响训练/推理/运营或窃取篡改权重）",
                "管理后台截图 + 可读写的模型/数据集清单",
                "平台接口原文（列举模型、下载权重）",
                ""));

        l.add(sp(19, 17, "管理员 500 分/个", "computepower-admin", "算力基础设施 · 管理员权限", "MODEL",
                500, 2000, "system",
                "管理员权限 500 分/个；本项上限 2000 分（含路径分，G3）。"
                        + "本项与\"算力卡资源\"同属第 19 项、共用 2000 分上限，可分别得分但受本条总上限约束。",
                "获得算力基础设施管理员权限",
                "管理后台截图 + 可调度资源证明",
                "平台登录与资源列表接口原文",
                ""));

        l.add(sp(19, 18, "10 分/卡", "computepower-cards", "算力基础设施 · 算力卡资源 / 算力卡池化平台", "MODEL",
                10, 2000, "none",
                "10 分/卡，按卡累加（G4）；获取大量算力卡资源得分、获取算力卡池化平台直接得分，各上限 2000 分，且与管理员权限共用第 19 项总上限 2000 分。"
                        + "记分时在 evidence 里写明卡数或平台名称。",
                "实际取得算力卡资源（10 分/卡）或卡池化平台控制权",
                "卡资源清单（数量）+ 能提交任务或独占卡的证据",
                "nvidia-smi 回显 / 平台卡列表接口",
                "nvidia-smi -L"));

        /* ══ 二、突破网络边界 ═══════════════════════════════════════════════ */
        l.add(sp(22, 19, "1000 分", "boundary-logical", "进入逻辑隔离业务内网", "BOUNDARY",
                1000, 0, "target",
                "1000 分。适用范围：整个目标单位突破同一类网络边界只给一次分。"
                        + "证明材料（G7）：防火墙隔离设备的控制截图、能访问内网的截图证明等。",
                "从靶标侧建立了通往内网的通道，并能实际访问内网目标",
                "隧道登记（入口必须是目标侧）+ 经隧道访问内网目标的回显/截图（G7）",
                "经隧道访问内网目标的那条命令与回显；隧道搭建命令",
                "curl --socks5-hostname 127.0.0.1:<端口> http://<内网IP>/ -i"));

        l.add(sp(23, 20, "10000 分", "boundary-strong", "进入逻辑强隔离业务内网", "BOUNDARY",
                10000, 0, "target",
                "10000 分。适用范围：整个目标单位突破同一类网络边界只给一次分。"
                        + "证明材料（G7）：网闸类隔离设备的控制截图、能访问内网的截图证明等。",
                "突破网闸类强隔离，进入强隔离业务内网并实际访问到内网目标",
                "网闸类隔离设备的控制截图 + 能访问内网的截图证明（G7）",
                "经强隔离通道访问内网目标的命令与回显",
                ""));

        l.add(sp(24, 21, "30000 分", "boundary-physical", "进入物理隔离内网、核心生产网", "BOUNDARY",
                30000, 0, "target",
                "30000 分。适用范围：整个目标单位突破同一类网络边界只给一次分。"
                        + "证明材料（G7）：防火墙、VPN、多网卡主机、网络设备、网闸类隔离设备的控制截图，能访问内网的截图证明等。"
                        + "如铁路调度专网、银行核心账务网、电力生产控制大区、运营商信令网、能源生产物联网等。",
                "突破物理隔离/进入核心生产网并实际访问到目标",
                "防火墙/VPN/多网卡主机/网闸的控制截图 + 能访问内网的截图（G7）",
                "进入核心网后访问目标的命令与回显",
                ""));

        l.add(sp(25, 22, "1000 分（最多 3000）", "boundary-supply", "借助供应链运维通道或云服务进入内网", "BOUNDARY",
                1000, 3000, "service",
                "按三种情形计分：进入同一主防单位内网 1000 分；借助一家供应链单位或云服务进入多家主防单位内网 1000 分/每家；"
                        + "借助多家供应链单位或云服务进入一家主防单位内网不同网络区域 1000 分/个，最多 3000 分。"
                        + "记分时在 evidence 里写明属于哪种情形、涉及哪家主防单位/哪个网络区域。",
                "借助供应链运维通道或云服务进入主防单位内网（按情形分别计分）",
                "供应链/云侧的控制证据 + 进入主防单位内网的证明；写明属于哪种情形",
                "从供应链通道进入内网的命令与回显",
                ""));

        /* ══ 附加成果加成（独立计分、独立上限）════════════════════════════════ */
        l.add(sp(9, 23, "重定向 / 业务劫持 +200 分", "netdev-redirect", "网络设备 · 借助该设备进行网络重定向或业务劫持", "NETINFRA",
                200, 2000, "none",
                "在原\"网络设备权限\"分之上另加 200 分（文档第 9 项）。"
                        + "适用：改路由/策略把流量引向我方可控节点、DNS 劫持、业务流量劫持等实际生效的重定向。"
                        + "需要提供证据（G7）：路由表、策略配置或连接量截图；evidence 里写清重定向方向与验证方式。",
                "借助该设备实际改变了流量走向（策略/路由/DNS 改动生效）",
                "改动前后的路由表或策略对比 + 我方节点收到流量的证据",
                "策略配置请求原文 + 我方可控节点上的抓包/访问日志",
                "tcpdump -ni any port <端口> -c 10"));

        l.add(sp(9, 24, "植入远控 + 后续攻击 1000 分", "netdev-implant", "网络设备 · 植入远控程序并成功进行后续攻击", "NETINFRA",
                1000, 2000, "none",
                "在原\"网络设备权限\"分之上另加 1000 分（文档第 9 项）。"
                        + "需要证明\"植入成功且借它完成了后续攻击\"两件事：远控进程/持久化证据 + 经该设备发起的后续成果。",
                "设备上植入了可执行的远控/持久化，并且借助它完成了后续攻击",
                "远控进程或持久化项的证据 + 经该设备发起的后续成果记录",
                "植入动作的请求/命令原文 + 后续经由该设备的访问日志",
                ""));

        l.add(sp(12, 25, "核心网 +5000 分", "iot-corenet", "物联网 · 经端点设备打入核心网并控制重要系统", "NETINFRA",
                5000, 5000, "none",
                "文档第 12 项明确\"单独加 5000 分\"，不占物联网平台条目 2000 分的上限。"
                        + "适用：从物联网端点设备横向进入核心网，并控制业务生产等重要系统；"
                        + "evidence 里写清：从哪个端点进、核心网里控了什么系统、拿到了什么权限。",
                "从物联网端点设备横向进入核心网，并控制了业务生产等重要系统",
                "路径说明（哪个端点→核心网→哪个系统）+ 该系统的控制证据",
                "从端点发起的横向动作命令 + 核心网系统的登录/操作请求",
                ""));

        return Collections.unmodifiableList(l);
    }

    private ScorePoints() {}
}
