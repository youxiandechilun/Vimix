# 运行、回归与验收脚本

所有命令从仓库根目录执行。Windows 使用 `.venv\Scripts\python.exe`，Linux/macOS 使用 `.venv/bin/python`；下文的 `python` 指这个已安装依赖的解释器。JDK 21、Maven、Node 22、Corepack 和 FFmpeg 由 PATH 提供，或通过各自的标准环境变量配置。脚本不依赖某台机器的盘符和工具安装目录。

## 自动离线检查

```powershell
python scripts/manage.py --help
python scripts/manage.py check repository
python scripts/manage.py check integrations
python scripts/manage.py check host
python scripts/manage.py check frontend
python scripts/manage.py check backend
python scripts/manage.py check
```

`check` 依次执行仓库文档/SDK 制品检查、后端、宿主、两端前端和 Python 回归。单项检查保留相同测试，不用真实验收代替自动回归。Python 入口仅发现 `test_*.py`，Node 入口使用测试运行器，下面的真实验收脚本不被自动执行。离线指不调用外部模型、支付或业务数据源；测试可以启动回环 HTTP 夹具和本机 FFmpeg。第一次安装依赖、Maven 缺少缓存时仍需联网取得依赖。

后端编译会替换 `backend/target`，宿主构建会替换 `agent-host/dist`。`check`、`build`、`package` 在执行任何步骤前检查对应服务的 PID 和回环健康端点；服务仍运行时返回失败，**不会自动停止服务**。先确认任务已结束，再由操作者停止服务，执行检查/构建并重新启动。需要保持服务运行时，可在独立工作区或隔离输出目录验证，不能一边运行日常服务一边覆盖它的类文件。

默认检查不会继承 `VIMIX_*_TEST_JDBC_URL`，避免操作者终端残留配置使自动离线检查意外连接数据库。显式运行本机 MySQL 测试：

```powershell
$env:VIMIX_SDK_BILLING_TEST_JDBC_URL = 'jdbc:mysql://127.0.0.1:3306/mysql?useSSL=false&allowPublicKeyRetrieval=true'
python scripts/manage.py check backend --mysql
```

`--mysql` 仅支持 `check backend`，要求显式的回环 JDBC 地址和端口；连接账号需有创建/删除随机测试库的权限。不同夹具有各自的 `VIMIX_*_TEST_JDBC_URL`，完整说明见[后端测试说明](../backend/src/test/README.md)。测试创建并清理随机命名的私有库，不要把日常业务库当成测试目标。没有启用环境条件的用例记为跳过，不能算作真实 MySQL 验收成功。默认数据库开发账号的约定保持在数据库配置中，本文件不复制密码。

## 启停与构建

```powershell
python scripts/manage.py status
python scripts/manage.py start source host backend admin desktop
python scripts/manage.py stop desktop renderer admin backend host source
python scripts/manage.py build host
python scripts/manage.py build
python scripts/manage.py package
```

`start backend` 会先执行待应用的数据库升级，失败即停止后续启动；`start desktop` 包含 Vite renderer。已经部署的本机配音模型会随 backend/desktop 启动。启动命令遇到依赖失败即返回，不继续启动依赖它的界面。进程存在但不健康时不重复启动；健康检查超时保留原 PID 和日志，先核对原进程，避免重复执行原任务。日志在 `logs/<服务>-console.log`，PID 在 `data/run`。

物理网卡直连配置与恢复限制见[媒体传输说明](../integrations/media/README.md)。不得删除原任务 receipt、`stopped.json`、SDK 待核账或下载断点来“恢复”请求；模型断线、结果投递和媒体已受理是不同状态。业务恢复使用原任务的核实/结束等待入口。

## 本机验收：必须显式执行

以下命令都会创建本机验收数据、写入文件或改变配置，均不属于自动离线 `check`。先用 `--help` 阅读参数；除已明确使用 `--send` 或专用历史标志的脚本外，实际执行需要 `--run`。API 验收仅访问回环服务，写入的新项目/素材保留供核对，不自动清理其他业务内容。

| 脚本 | 执行参数 | 作用和边界 |
|---|---|---|
| `creation_studio_check.py` | `--run`，可选 `--generate-dev` | 新建独立创作空间，验证保存/报价；只有明确 `isDev` 的报价才能提交模拟图片 |
| `studio_workshops_http_check.py` | `--run`，可选 `--readonly-project <ID>` | 新建工坊验收项目，验证接口与权限；不发起有效 AI 或媒体请求，不再假设本机存在项目 9 |
| `local_e2e.py` | `--run --creator-url <主页URL>` | 数据源联网与开发模拟模型全链路；要求当前 TEXT/IMAGE/VIDEO 均为 `isDev`，不会改选用户模型 |
| `demo_content.py` | `--run` | 同步数据源、补齐开发分析/规则与本机测试媒体；要求已选开发模拟 TEXT；重复执行复用已存在内容 |
| `capture_ui.py` | `--run [UI-04 UI-05 ...]` | 打开 Electron 截图；默认只读取已有业务内容，不偷偷新建项目、发送文字或提交生成 |
| `capture_ui.py` | `--run --generate-dev UI-07` | 显式为进度截图创建模拟任务；先核验媒体偏好和报价均为 `isDev` |
| `epay_local_check.py` | `--run` | 假支付网关验收，暂改本机测试通道并在 finally 恢复；已有真实 EPAY 配置时拒绝覆盖 |
| `receive_project_records.py` | `--source <ID> --target <ID> --projects <ID...> --stage <阶段>` | 审计式项目导入；先 prepare/check，execute 还须 `--run`；verify 复用原 journal 和请求键，不新增模型调用 |

账号优先从 `VIMIX_STUDIO_TEST_USERNAME` / `VIMIX_STUDIO_TEST_PASSWORD`、管理员从 `VIMIX_ADMIN_USERNAME` / `VIMIX_ADMIN_PASSWORD` 读取；每组必须同时提供。普通本机开发验收未提供时，可读取 `database/seed/002_development_seed.sql` 中的开发账号，不在脚本中复制密码，不打印或保存令牌。跨账号项目导入要求显式提供目标账号的既有 `VIMIX_EXISTING_SESSION_TOKEN` 并通过 `/me` 核验身份，不扫描桌面存储或 SQL 会话表查找令牌。

截图临时计划含短期登录令牌，保存在忽略的 `data/temporary`，使用随机文件名并在 Electron 构建或截图失败时也清理。截图本身保存在验收图目录；它不是当前数据一定能覆盖全部历史设计状态的保证。

## 真实模型与媒体：会产生实际费用

```powershell
python scripts/real_model_check.py --help
python scripts/real_model_check.py --run --model <模型代码> --reference <视频ID>
python scripts/real_media_check.py --run --image <商品图片> --shots 3
python scripts/real_canvas_check.py --run --reference <视频ID> --person-profile <资料ID>
python scripts/chat_runtime_check.py --send --project <项目ID> --output logs/chat-check.json
python scripts/real_user_reference_flow.py --run --reference <视频ID> --stage source
```

这些命令使用服务端当前配置/价格并创建真实任务，不属于“本机地址就免费”。真实媒体与画布脚本是早期全链路诊断入口，模型能力或默认偏好不匹配时应报告失败并核对原任务；不能修改上游返回、伪造验收成功或用重提替代核实。脚本输出只是一轮验收证据，不能替代用户的生成确认和预算授权。

`real_user_reference_flow.py` 支持 `--journal <路径>`；新收据必须显式指定 `--reference`，续查不能改变来源。各阶段 ID、原请求键和已保存结果随 journal 保留，响应不确定时沿原键查询，不删除 journal 换键重交。

两个 `real_reference_*_client_*.mjs` 是**历史付费验收的冻结复现**，只支持各自 `--help` 中记录的计划/任务与 `--run-submit` / `--run-repair`，不是通用生成入口。其项目、时长、预算白名单和 `.once` 文件是防重交的收据保护，保留原样；已有 `.once` 时先读原 JSON 记录，不能删掉 latch 后再点击。

## 本机语音与数据源

部署、联网下载、离线推理和回归是分开的操作，见[集成总览](../integrations/README.md)、[本机配音](../integrations/speech/README.md)、[本机转写](../integrations/asr/README.md)。模型文件、独立环境、令牌、断点和运行日志位于忽略的 `data`/`logs`，不提交到 Git。
