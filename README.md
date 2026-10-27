# Vimix

Vimix 是面向抖音博主资料分析、同风格创作和参考视频复刻的桌面工作台。

2026-10-27 新增“创作空间”：图片创作、视频创作、剧本输入、角色与场景、分镜制作共享独立项目，入口为客户端左侧“创作空间”。实现与算法见 [创作空间实现](docs/02_开发/创作空间实现.md)，最新功能与验证见 [兼容分镜验收](docs/03_验收/创作空间/缺失逻辑兼容实现与验收-20261027.md)。生成使用现有模型配置及费用授权，点击生成直接开始，没有额外报价确认步骤；取得的原算法继续复用，缺失的服务端逻辑按功能兼容实现。

当前状态：本地业务全链路（P02—P08）与 28 张客户端界面对照（P09）已完成；文本、图片、视频的真实模型适配和核对脚本已就绪，**等待真实模型密钥后联调**（P10、P11）。分析、方案与生成在本机默认使用“开发模拟”模型，界面均有标注。

| 需要了解什么 | 从这里开始 | 完整路径 |
|---|---|---|
| 当前做到哪一步、还缺什么 | [开发进度表](docs/02_开发/开发进度表.md) | `E:\Vimix\docs\02_开发\开发进度表.md` |
| 客户端与设计稿对照 | [对照记录](docs/03_验收/客户端UI对照/对照记录.md) | `E:\Vimix\docs\03_验收\客户端UI对照\对照记录.md` |
| 接入真实模型 | [真实模型接入](docs/02_开发/真实模型接入.md) | `E:\Vimix\docs\02_开发\真实模型接入.md` |
| 邮件、短信、易支付 | [通道配置](docs/02_开发/通道配置.md) | `E:\Vimix\docs\02_开发\通道配置.md` |
| 文档结构与需求覆盖 | [文档导航](docs/README.md) | `E:\Vimix\docs\README.md` |

## 本机运行

依赖：JDK 21、Maven、Node 22、pnpm 8、MySQL 8（root／123456，仅本机）、Python 3.12（`.venv` 内含 F2）、FFmpeg（PATH）。

```
python scripts\manage.py db migrate --with-dev-seed
python scripts\manage.py start source host backend admin desktop
python scripts\manage.py status
```

启动目标包含 `backend` 时，会先检查并执行尚未应用的数据库升级；升级失败会中止启动。`python scripts\manage.py db status` 同时显示已执行、待执行（`PENDING`）以及内容已变更（`CHANGED`）的迁移，便于核对代码与本机数据库是否同步。

| 服务 | 地址 |
|---|---|
| 桌面端（Electron，渲染层 Vite） | `http://127.0.0.1:18173` |
| 管理后台 | `http://127.0.0.1:18174` |
| 后端 API | `http://127.0.0.1:18080` |
| Agent 宿主 | `http://127.0.0.1:18090` |
| 抖音数据源 | `http://127.0.0.1:18095` |

开发账号与管理员只在 `database\seed\002_development_seed.sql` 中记录，仅限本机。检查与构建：`python scripts\manage.py check`、`python scripts\manage.py build`。

管理后台专项检查：`python scripts\manage.py check admin`（回归测试、类型检查与生产构建）。本轮结果与截图见 [后台优化验收](docs/03_验收/后台优化/验收记录.md)，完整路径：`E:\Vimix\docs\03_验收\后台优化\验收记录.md`。

客户端专项检查：`python scripts\manage.py check desktop`（客户端回归测试、类型检查、渲染进程及 Electron 构建）。

Agent 宿主专项检查：`python scripts\manage.py check host`（类型检查、构建、SDK 接入回归测试）；仅构建宿主使用 `python scripts\manage.py build host`。SDK 的固定提交、制品校验和验证边界见 [Agent内核SDK集成方案](docs/02_开发/Agent内核SDK集成方案.md)，完整路径：`E:\Vimix\docs\02_开发\Agent内核SDK集成方案.md`。

客户端与后台联合检查：`python scripts\manage.py check frontend`（两端回归测试、类型检查、渲染进程及 Electron 构建）。分页条数与滚动条调整的实际验证见 [分页与滚动条验收](docs/03_验收/分页与滚动条/验收记录.md)，完整路径：`E:\Vimix\docs\03_验收\分页与滚动条\验收记录.md`。

后端专项检查：`python scripts\manage.py check backend`。编译检查前先停止本机后端，完成后再启动，避免运行中的服务读取到正在替换的类文件。后台删除能力与关联保护的实际验证见 [管理删除验收](docs/03_验收/管理删除/验收记录.md)，完整路径：`E:\Vimix\docs\03_验收\管理删除\验收记录.md`。

管理后台默认首页：`http://127.0.0.1:18174/#/dashboard`，展示真实聚合指标、六类图表和客户端共享品牌 Logo，支持周期与开发数据筛选。增量记录见 [首页与品牌验收](docs/03_验收/2026-10-19_首页与品牌验收.md)，完整路径：`E:\Vimix\docs\03_验收\2026-10-19_首页与品牌验收.md`。

业务规则由 PRD 维护，技术栈和实施顺序由开发规划维护。Agent 内核使用固定制品的 agent-foundation SDK，直接接入 `BillingProvider`；内核缺陷在独立上游源码仓库修复并提交，Vimix 不保留私有内核分支或旧事件计费通道。SDK 的 `unknown` 结果由后端持久接管待核，投递确认不代表费用已经结清。

本文件完整路径：`E:\Vimix\README.md`。
