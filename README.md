# Vimix

Vimix 是面向抖音博主资料分析、同风格创作和参考视频复刻的桌面工作台，包含 Electron 客户端、管理后台、Spring Boot 业务后端和 Node Agent 宿主。

创作空间提供创作总览、创作工坊、影像工坊和项目管理。创作工坊按“输入剧本 → 角色与场景 → 分镜生成”制作，AI 在后台执行，设置、进度、历史和结果在页面内展开。使用方法见[工坊简单说明](frontend/apps/desktop/public/studio/creative-workshop-guide.txt)，实现与交互约定见[创作空间实现](docs/02_开发/创作空间实现.md)。

当前接入固定的 Agent Foundation SDK **0.14.1**。文本断流在原模型、授权及时间预算内恢复未完成步骤；原结果核实只重投已有回执，手动新执行仍需正常授权。来源、制品校验和恢复边界由 [SDK 集成方案](docs/02_开发/Agent内核SDK集成方案.md)维护。真实模型已有阶段联调记录，正式成本、商业支付及干净环境安装的未验证范围见[开发进度表](docs/02_开发/开发进度表.md)。

## 本机运行

准备 JDK 21、Maven、Node 22.19+、Corepack、MySQL 8、Python 3.12 和 FFmpeg。前端通过 Corepack 使用仓库固定的 pnpm 8.15.4；Python 集成使用项目 `.venv`。本机数据库 `root / 123456` 及开发种子账号仅用于开发环境。首次安装、可选语音依赖和脚本用途见[运行与验证说明](scripts/README.md)。

在仓库根目录执行：

```powershell
python scripts/manage.py db migrate --with-dev-seed
python scripts/manage.py start source host backend admin renderer desktop
python scripts/manage.py status
```

启动后端前会检查并执行待应用迁移；失败则中止启动。`python scripts/manage.py db status` 区分 `APPLIED`、`PENDING` 和 `CHANGED`。开发账号位于[开发种子](database/seed/002_development_seed.sql)。

| 服务 | 默认地址 |
|---|---|
| 客户端渲染器 | `http://127.0.0.1:18173` |
| 管理后台 | `http://127.0.0.1:18174` |
| 业务后端 | `http://127.0.0.1:18080` |
| Agent 宿主 | `http://127.0.0.1:18090` |
| 抖音数据源 | `http://127.0.0.1:18095` |

## 检查与构建

确认没有活动任务后，先停止需要重新编译的后端和宿主，避免运行服务读取正在替换的产物。检查入口遇到运行中的相关服务会中止，不会自行停服务。

```powershell
python scripts/manage.py stop backend host
python scripts/manage.py check
python scripts/manage.py start host backend
```

| 目的 | 仓库根目录命令 |
|---|---|
| 后端离线测试 | `python scripts/manage.py check backend` |
| 显式启用隔离 MySQL 验证 | `python scripts/manage.py check backend --mysql` |
| 宿主类型、构建与 SDK 回归 | `python scripts/manage.py check host` |
| 两端前端测试、类型与构建 | `python scripts/manage.py check frontend` |
| 客户端或后台专项 | `python scripts/manage.py check desktop` / `check admin` |
| Python 集成与脚本测试 | `python scripts/manage.py check integrations` |
| 本地文档链接与仓库检查 | `python scripts/manage.py check repository` |
| 构建全部产物 / 仅构建宿主 | `python scripts/manage.py build` / `build host` |
| 构建 Windows 客户端安装包 | `python scripts/manage.py package` |

默认检查不执行真实供应商调用或写入业务数据的验收脚本；MySQL 用例的环境条件和显式写入脚本入口见[脚本说明](scripts/README.md)。客户端安装包只包含桌面端，后端、宿主、数据源、数据库及可选语音服务仍需独立部署。

## 文档入口

| 需要了解什么 | 主维护文档 |
|---|---|
| 当前状态、已验证范围与剩余工作 | [开发进度表](docs/02_开发/开发进度表.md) |
| 功能、费用及生命周期规则 | [PRD](docs/01_需求/PRD.md)、[会员积分与到期保护](docs/01_需求/会员积分与到期保护.md) |
| 页面交互与设计基线 | [页面设计规范](docs/02_开发/UI设计/页面设计规范.md)、[客户端 UI 对照](docs/03_验收/客户端UI对照/对照记录.md) |
| 模型、供应商及通知支付配置 | [真实模型接入](docs/02_开发/真实模型接入.md)、[通道配置](docs/02_开发/通道配置.md) |
| 2026-10-31 审计及断流修复证据 | [代码审计](docs/03_验收/整体优化/项目代码审计-20261031.json)、[断流恢复验收](docs/03_验收/整体优化/上游断流恢复-20261031.json) |
| 完整文档导航与历史记录 | [文档导航](docs/README.md) |
