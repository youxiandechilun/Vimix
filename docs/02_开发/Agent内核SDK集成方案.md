# Vimix Agent 内核 SDK 集成方案

| 项目 | 内容 |
|---|---|
| 文档版本 | v0.14.1 |
| 业务基线 | PRD v0.9；本文维护SDK来源、公开契约、宿主接入与已知限制，业务及积分算法引用需求文档 |
| 更新日期 | 2026-10-31 |
| 文档状态 | SDK 已集成；当前制品和验证见 2.2，其他历史调查链接保留原提交 |
| 本次整理 | 接入 SDK 0.14.1 的 EOF 截断识别，启用工坊有界步骤恢复，补齐原任务核实与失联等待出口 |
| 指定内核 | [youxiandechilun/agent-foundation](https://github.com/youxiandechilun/agent-foundation) |
| 调查基线 | `main` 在调查时指向 `e096487441c93ca5b9d1bc69aafee01fe825ecf9`；包版本 `0.12.1` |
| 当前接入 | `edf9ad3d3eef8f7fd1e738c6a36ada07061ffa8c`；包版本 `0.14.1`；[SDK 修复源码](https://github.com/youxiandechilun/agent-foundation/commit/edf9ad3d3eef8f7fd1e738c6a36ada07061ffa8c) |
| 本文位置 | `E:\Vimix\docs\02_开发\Agent内核SDK集成方案.md` |

## 1. 已确定的集成边界

实施顺序以 [开发规划](开发规划.md) 为准，完整路径：`E:\Vimix\docs\02_开发\开发规划.md`。早期只核对制品与公开契约；正式真实文本／视觉在功能开发与客户端截图对照后联调，图片／视频最后接入。替代服务不能作为真实通过证据。

客户端聊天、会员及资产行为以 [PRD](../01_需求/PRD.md) 为准，完整路径：`E:\Vimix\docs\01_需求\PRD.md`；精确计量与账本见 [会员积分与到期保护](../01_需求/会员积分与到期保护.md)，完整路径：`E:\Vimix\docs\01_需求\会员积分与到期保护.md`。持续可见的业务会话与一次有界SDK实例分别管理；会员、积分与恢复区均是Vimix业务职责，不是调查所得的SDK现成产品API。

Vimix 必须通过指定项目的 SDK 使用 Agent 内核。模型执行循环、工具调度与执行、MCP 客户端、上下文、会话、恢复和记忆直接复用 SDK；不复制源码，也不在 Spring Boot 或 Node 宿主中另写一套 Agent 循环。2026-10-24 用户明确授权将内核问题在独立上游源码仓库修复并提交 GitHub；2026-10-31 的断流修复继续沿用该授权。这替代早期“不修改内核”的约束，Vimix 仍只消费固定 SDK 制品。[S1][S2][S3]

Electron＋Vue 3＋strict TypeScript＋Vite提供客户端，Spring Boot承担业务后端，Vue 3＋Element Plus中文提供管理后台。SDK是Node.js ESM包，服务端Node宿主使用ESM及strict TypeScript，通过公开包入口实例化内核。Spring Boot经受控内部HTTP／SSE通信，不在Java中伪称直接运行TypeScript包，不把供应商密钥或内核宿主令牌下发Electron。工程细则以仓库 AGENTS.md、页面设计规范与开发规划为准，精确版本以各工程清单和锁文件为准。

最初调查时仓库为私有；2026-10-23 GitHub 元数据为公开仓库，但 `package.json` 仍声明 `private: true`、`license: UNLICENSED`，未发布到 npm。源码修复在独立上游仓库验证后提交；本轮 0.14.1 已推送其 main。公开源码不改变 SDK 现有授权声明。[S1][S2]

## 2. 实际 SDK、安装方式与版本固定

### 2.1 已核对的发行形态

| 项目 | 源码或文档事实 | Vimix 接入安排 |
|---|---|---|
| 包名 | `@local/agent-foundation`，当前 `0.14.1` | 固定制品安装；不假设存在公开 npm 版本 |
| 包结构 | 根 `package.json` 为单个 npm 包，未声明 `workspaces` | 不将其规划为需要复制源码的 monorepo 子工程 |
| 模块形式 | `type: module`，编译后的 ESM JavaScript 与 `.d.ts` | Node 服务使用 ESM，TypeScript 开发使用 NodeNext |
| 核心公开入口 | `@local/agent-foundation` | `Kernel`、配置、Agent、Skill、MCP、集成与服务入口 |
| 客户端入口 | `@local/agent-foundation/client` | `FoundationClient`、`FoundationHttpError`，封装 HTTP／SSE；本方案由服务端可信调用方使用 |
| 可选宿主入口 | `@local/agent-foundation/host` | 浏览器／电脑／办公工具按需显式启用，Vimix 首版不默认安装全部可选能力 |
| 运行环境 | Node `^22.19.0` 或 `>=24.0.0`；README 要求 npm ≥10；使用 `node:sqlite` | 部署固定一个受支持的 LTS 精确版本并验证；不以 Electron 内置 Node 版本推断兼容 |
| 核心第三方依赖 | Ajv、TypeBox、YAML、Zod；具体版本在锁文件中 | 锁定依赖，不自行改动内核依赖或引入另一 Agent SDK 替换 |
| 私有交付方式 | 本地 `.tgz`、清单与 SHA256；公开入口不依赖 `src/` | CI 从受控制品仓库取得包，以 lockfile 和 SHA256 固定 |

事实依据为根包配置、SDK 文档和公开导出入口。[S1][S2][S3]

维护者文档中的安装形式为：

~~~powershell
npm install --omit=optional --ignore-scripts C:\delivery\local-agent-foundation-0.14.1.tgz
~~~

上面是安装形式示例，交付路径需替换为实际制品。当前宿主使用 `agent-host/vendor/` 中经验证的固定制品。SDK 包不会附带 Node 运行时或全部离线依赖，离线部署还需要受控镜像／缓存。[S2]

### 2.2 固定提交与制品不能只看版本号

2026-10-31 当前制品来自源码 `edf9ad3d3eef8f7fd1e738c6a36ada07061ffa8c`，版本 `0.14.1`，413 个文件，SHA256 为 `08b0fa02d19888e11c8129eaed0313b2a99112c3239b015e35ffe26f3ff4507a`。源码已验证后推送上游 `main`；Vimix 固定使用 `agent-host/vendor/local-agent-foundation-0.14.1-edf9ad3.tgz`，来源清单和独立消费者报告同步更新，未修改安装包中的源码。

SDK 仅将 EOF 处仍可补成合法 JSON 的截断内容归为传输中断。流式响应的最后未结束帧进入原有模型步骤恢复；非流式 JSON 进入原路由重试。完整畸形帧、语义矛盾、鉴权与预算拒绝不作为断流处理；不修补半截工具参数。已经确认模型终态后，即使连接又中断也不重放该步骤。修复按 SDK 原有风格实现，没有 Vimix 模型、供应商或业务特判，通用 SDK 的自动恢复仍默认关闭。

Vimix 对工坊也启用原有的每 run 最多 3 次步骤恢复、2 秒起始指数等待、20 秒等待上限和当前步骤 5 分钟恢复窗口，仍受原任务总时限、取消及积分授权约束。每个真实请求独立授权和计量，失败请求的 unknown 用量继续待核；已有完整消息和已执行工具不会因步骤恢复重做。仅用于显示的未完成文字保留为草稿，不当作完整产物应用。

用户可以在原任务核实已保存的回执，宿主只重投原结果和账单，不再请求模型。已经结束的失败通过原业务入口按新授权重试。只有业务单元已停止且宿主无法恢复原回执的失联任务，才允许显式结束等待；宿主先持久保存停止屏障，后端再关闭业务等待。原未知费用、成功步骤和稿件保留，迟到的旧请求与结果不能重新覆盖项目。运行心跳每 30 秒发送一次，不覆盖进度文案，防止健康长任务因创建时间较早被误判失联。

SDK 最终质量检查、874 项核心测试、正规打包和 Node v22.23.2 隔离消费者验证通过。Vimix 的专项回归、界面检查及实际运行版本见[2026-10-31 恢复验收](../03_验收/整体优化/上游断流恢复-20261031.json)；本机 HTTP 断流夹具不代表真实供应商费用验收。

#### 历史版本验证（2026-10-18—25）

以下版本记录保留当时的提交、制品哈希和通过数，不代表当前安装。当前包、清单及消费者报告以[宿主 vendor 清单](../../agent-host/vendor/manifest.json)和本节上半部分为准。

2026-10-25 当前制品来自源码 `afb338fc746ce78c8026badf8e80a83fbf4392cb`，版本 `0.14.0`，411 个文件，SHA256 为 `6e0028d052d82aaa75ae6697ebeda10fe623fc5e30354f758a51d4ca5b6cc12e`。固定文件位于 `E:\Vimix\agent-host\vendor\local-agent-foundation-0.14.0-afb338f.tgz`，完整来源清单与消费者报告仍分别为同目录 `manifest.json`、`sdk-consumer-verification.json`。

Vimix 显式启用 `limits.modelRecovery`：每 run 累计最多恢复 3 次，初始等待 2 秒、指数增长至最多 20 秒；每个模型步骤从首次可恢复故障开始最多恢复 5 分钟，包含在途模型请求，仍受原 run 总时限、取消与预算限制。仅在已经输出且明确网络中断、请求超时或传输截断时，SDK 丢弃失败草稿、半截工具参数及供应商状态，在原 run 从已提交上下文重生成当前模型步骤；恢复本身不重跑先前完成的工具批次。默认关闭的 SDK 策略由宿主通过公开配置开启，不修改安装包源码。

尚未输出时的原路由重试仍独立生效，因此 3 次模型步骤恢复不等于整个任务最多 4 个 HTTP 请求。每个真实请求继续经过原生费用授权，旧 unknown 保留占用且新请求独立计费；预算不足即停止。协议矛盾、流内明确额度／参数／鉴权／权限拒绝、消费回调异常、已启动原生搜索及不确定写效果不会自动恢复。不自动重跑历史任务，也不提供进程重启后自动续跑。

宿主通过公开 `store.replay`／`eventCursor` 读取恢复事件，白名单转换为固定中文并串行、有界上报；后端只在运行中展示，取消或终态不受晚到进度覆盖。日志改为居中弹窗。当前验证记录见 `E:\Vimix\logs\automatic-recovery-sdk-quality.log`、`E:\Vimix\logs\automatic-recovery-sdk-tests-final.log`、`E:\Vimix\logs\automatic-recovery-sdk-consumer.log`、`E:\Vimix\logs\automatic-recovery-host.log`、`E:\Vimix\logs\automatic-recovery-backend.log`、`E:\Vimix\logs\automatic-recovery-desktop.log`；均使用本机协议服务和隔离数据，不以此宣称真实供应商已收费验收。

本次实际验证：SDK 质量检查、860／860 项核心回归、正规打包和 Node v22.22.0 独立消费者验证通过；Vimix 宿主 51／51、客户端 57／57 项通过，类型与构建通过；后端 312 项通过、64 项按额外环境条件跳过，其中任务管理 10 项真实 MySQL 测试均通过。后端已打包重启，宿主健康信息为 SDK 0.14.0、上述源码与制品哈希，活动单元为 0。弹窗截图保存在 `E:\Vimix\logs\task-log-modal-20261025.png`，汇总记录为 `E:\Vimix\logs\automatic-recovery-verification.json`。

以下为 0.13.1 升级记录，保留原验证时点，不代表当前安装制品：

2026-10-25 当前制品来自修复源码 `e3cbe947ee358f258112c7e9c35f993248fa6ce3`，版本 `0.13.1`。Responses 文本按 `output_index`、`content_index` 与 `item_id` 归属合并；完成快照补齐缺失后缀、核对一致性并去重，真正矛盾仍会失败。已收到非空快照或缓冲文本后，协议失败不自动重发模型请求。未改变计费契约或重结历史账单。

宿主的本机转发仅用于当前单元凭据注入及逐块网络传输，不缓存整段成功响应，也不把有输出后的断流改成可重试 HTTP 错误；SDK 可实时观察原生文本、工具参数与推理事件，决定 `started`、完整性和重试。非 2xx 响应保留状态及有界脱敏的原结构，使 SDK 原生上下文修整继续有效。连接 Key 使用 `kernel.redaction.register` 加入该 Kernel 的脱敏域，三种文本 adapter 的部分输出断流、原生有界重试、计量及恢复清理均用本机 HTTP 隔离测试验证。

- 当前制品：`E:\Vimix\agent-host\vendor\local-agent-foundation-0.13.1-e3cbe94.tgz`。
- SHA256：`4ef22fc49aa9a4157c0853c2741b379886c472963e88fb9b394998c84cebafca`；411 个文件。
- 来源清单：`E:\Vimix\agent-host\vendor\manifest.json`；独立消费者报告：`E:\Vimix\agent-host\vendor\sdk-consumer-verification.json`。
- `pack:sdk` 与 `verify:sdk` 已通过，在 Node v22.22.0 检查独立安装、公开入口、严格类型与本机 HTTP/SSE；质量检查和协议专项 80 项通过，均为离线数据及本机服务夹具。
- SDK 核心回归 767 项通过；Vimix 宿主类型检查、构建与 28 项测试通过，覆盖交错文本正确合并、真实矛盾不发布成功及不自动重发。后端专项 16 项通过（含隔离 MySQL），普通回归 264 项通过、99 项按额外环境条件跳过。没有发起实际供应商收费分析。
- 本次验证日志：`E:\Vimix\logs\responses-sdk-quality.log`、`E:\Vimix\logs\responses-sdk-tests.log`、`E:\Vimix\logs\responses-sdk-consumer.log`、`E:\Vimix\logs\responses-host-regression.log`、`E:\Vimix\logs\analysis-execution-backend-tests.log`、`E:\Vimix\logs\analysis-execution-backend-regression.log`。

以下为 0.13.0 升级记录，保留原验证时点，不代表当前安装制品：

2026-10-24 上一次制品来自修复源码 `46275976e9899e9785f8f89d3f0c4f7858d8a0bd`，基于上游 `47f7306d64bce2c630de32189df5b8c977fe90b2`。该次版本升为 `0.13.0`，新增必填结果修订号，并固定源码与制品哈希：

- 制品：`E:\Vimix\agent-host\vendor\local-agent-foundation-0.13.0-4627597.tgz`。
- SHA256：`5fa95553e4c6f69f6ac954319e4fa543ca4d580c65214e5daf95e675f55509dd`；409 个文件。
- 来源及完整清单：`E:\Vimix\agent-host\vendor\manifest.json`；独立消费者报告：`E:\Vimix\agent-host\vendor\sdk-consumer-verification.json`。
- 使用上游 `pack:sdk`、`verify:sdk`，在 Node v22.22.0 验证三入口、严格类型、本机 HTTP/SSE 与打包运行能力；上游完整构建需要可选宿主依赖，Vimix 安装继续使用 `--omit=optional --ignore-scripts`。
- SDK `check:quality`、完整测试 743/743、`pack:sdk`、`verify:sdk` 通过。宿主类型、构建和 25/25 项测试通过。后端完整测试 229 项中 199 通过、30 项按既有环境条件跳过；本轮原生计费的 19 项真实 MySQL、6 项策略及 3 项完成重试测试均通过且未跳过。最后补充的历史协议对账定向测试也通过。均使用本机协议夹具，没有调用真实供应商。
- 验证日志：`E:\Vimix\logs\sdk-native-quality.log`、`E:\Vimix\logs\sdk-native-tests.log`、`E:\Vimix\logs\sdk-native-consumer.log`；后端测试日志为 `E:\Vimix\logs\native-backend-tests.log` 和 `E:\Vimix\logs\native-backend-final-tests.log`。
- 本机 `012_sdk_billing.sql` 已执行，全部迁移为 `APPLIED`；完整构建成功，source／host／backend／admin／renderer／desktop 均运行。五个 HTTP 健康检查均为 200，Electron 主窗口为 Vimix；宿主健康接口返回上述版本、提交和 SHA256，活动单元为 0。构建、启动及制品逐字节核对证据：`E:\Vimix\logs\native-build.log`、`E:\Vimix\logs\native-start.log`、`E:\Vimix\logs\sdk-native-installed.json`。

以下为历史调查与旧制品记录，不代表当前安装版本：

最初静态调查的源码证据固定为提交 `e096487441c93ca5b9d1bc69aafee01fe825ecf9`。第 10 节的 S 编号来源保留当时的 SHA，后续升级以新的源码调查、私有制品和消费者验证记录为依据，不跟随浮动 `main` 自动更新。

仓库现存 `verification/sdk-package.json` 和 `verification/sdk-consumer.json` 记录了 `0.12.1` 制品及维护者在 Node `v22.23.2` 的独立消费者测试，制品 SHA256 为 `7c02c78d6d796fe712416eb81a5dbe2190a4fc95490f88361f4e4c4520c48ced`。这两份报告生成于 2026-10-18 04:16 UTC，而调查提交时间为 05:33 UTC；SDK 文档明确指出源码更新不会自动重打之前的 SDK 包。因此，旧报告不能证明调查提交已经重新打包，也不能作为 Vimix 本机运行通过的证据。[S2][S20]

2026-10-18 P02 已在系统临时目录检出该固定提交（未修改源码），用仓库自带 `npm run pack:sdk` 打出 `local-agent-foundation-0.12.1.tgz`，SHA256 为 `1afed89e2b4c07ab1a7c10a2e85e43ed7c1868580b77f2a4c765e764c21db186`（318 个文件）；随后 `npm run verify:sdk` 在 Node v22.22.0 的独立消费者目录通过。制品与清单放在 `E:\Vimix\agent-host\vendor\`，宿主以 lockfile 和该 SHA256 固定。此结果只证明制品与公开入口可用，不代表真实供应商或 Vimix 隔离清理已验收。

交付记录“源码 SHA + 包版本 + 包 SHA256 + Node 精确版本”四项；同版本包内容变化也通过哈希识别。修复在上游源码提交后构建，Vimix 不携带未提交的内核补丁。测试报告不替代三协议真实供应商接入验收。

### 2.3 原生账户、额度与计费接入边界（2026-10-24）

本节描述自 `0.13.0` 起采用、当前 `0.14.1` 继续使用的计费契约。`BillingProvider` 是唯一的文本计量来源；`model-step.completed` 不再入账，`UnitResult.usages` 已删除。

| 职责 | 新版 SDK 已有能力 | Vimix 的原生接入方向 |
|---|---|---|
| 账户归属 | `Project.billingAccount` 随每笔费用保存账户快照 | 后端从已认证任务取得用户标识，下发可信账户；回调时重新校验单元、账户和授权单归属 |
| 请求准入 | `BillingProvider.authorize(charge, signal)` 在每次供应商调用前执行 | 后端以 `charge.id` 幂等登记和预占单次额度，拒绝后由 SDK 停止调用 |
| 实际用量 | `BillingProvider.record(charge, outcome, signal)`，包含 `settled/void/unknown` | 使用 SDK 已归一化四档 token 按固定积分价格计费，停止通过 `model-step.completed` 重复入账 |
| 成本预算 | `budgets` 支持 run、session、project、UTC day、total 的 USD 限额 | 有真实美元成本价格时用于供应商成本控制；客户积分、套餐和跨单元额度仍由后端账户事务负责 |
| 送达恢复 | SQLite 持久化成本和未确认投递，构造 Kernel 时恢复 | `drain()` 三项统计归零后持久确认、关闭 SDK、清理正文；结果确认后删除最后回执；启动和每 30 秒仅重投，不重跑模型／工具 |
| 用户权限与数据隔离 | 单用户可信宿主内核，账户标签不提供身份认证 | 继续由 Vimix 维护登录、业务权限、文件归属和用户数据隔离 |

重要语义：`BillingOutcome.tokens.input` 已排除缓存输入，不能再经过现有 OpenAI 原始用量的减缓存逻辑；`reservedMicros/chargedMicros` 为美元微单位，不能直接充当 Vimix 的 microPoint。原生回调覆盖每次重试、回退及压缩请求，现有“每引擎步”计量不能覆盖全部请求。Vimix 的逐单元独立 Store 也不能凭 SDK 的 `maxDayUsd` 实现跨单元的用户日限额。

源码依据：[计费契约](https://github.com/youxiandechilun/agent-foundation/blob/46275976e9899e9785f8f89d3f0c4f7858d8a0bd/src/runtime/billing.ts)、[成本账本](https://github.com/youxiandechilun/agent-foundation/blob/46275976e9899e9785f8f89d3f0c4f7858d8a0bd/src/runtime/cost.ts)、[原生调用边界](https://github.com/youxiandechilun/agent-foundation/blob/46275976e9899e9785f8f89d3f0c4f7858d8a0bd/docs/CORE-EXECUTION.md)。

`AgentUnitService.complete()` 将单元状态、积分结算和业务发布置于同一事务，自动出片在提交后执行且按稳定业务键去重。宿主使用最小恢复回执，不保存 API Key、提示词和图片；计费失败保留 SQLite，结果失败仅保留回执。迁移 `E:\Vimix\database\upgrade\012_sdk_billing.sql` 保存每笔请求、四档计量、价格版本、修订与证据，后端按授权锁串行处理，`void` 终态防止迟到授权重新占额。

已送达的 `unknown` 仍是待核费用。后端保存 charge/outcome、占位计量和预占，进入管理员核实／豁免流程；收到 ACK 后可以清理 SDK 正文。SDK 的美元对账与 Vimix 的积分账本不重复维护。后端的原生 tokens 已去除缓存，不再经过原始 OpenAI usage 的减缓存逻辑；原有管理员补录仍按其明确的原始协议语义处理。

单元注册时保存发给宿主的模型、协议和 token 上限快照，授权沿用该快照及原价格版本。迁移前没有快照的历史单元拒绝新的模型请求，仍可接受 `void` 补偿及已登记请求的结果；升级前已检查宿主活动单元为 0。单次预占使用上下文和最大输出的保守上界，因此即使实际短请求可能便宜，剩余额度不足该上界时仍会拒绝。

### 2.4 SDK 计费问题的复现与修复

2026-10-23 使用旧 `47f7306` 制品、Node v22.22.0、真实 Kernel／公开 CostLedger API 和独立 SQLite 完成复现，命令退出码为 0。没有供应商请求，`fetchAttempts=0`；模拟外部预占仅使用内存对象，隔离目录已在验证路径后清理。

| 问题 | 实际结果 | 原生接入前的修正要求 |
|---|---|---|
| 普通文本对账后漏发回调 | 首次 `unknown` 已送达；`reconcile()` 后账本变为 `settled`，宿主仍只收到旧 `unknown`，重启后也没有新投递 | 对已接入宿主计费的对账更正统一生成新投递，并提供可比较的修订信息 |
| OpenAI 缓存用量矛盾被接受 | 原始 `input=100/output=10/cacheRead=150` 被记为 `settled`，回调为 `input=0/output=10/cacheRead=150` | 在归一化前验证计量完整性；矛盾保留待核，不以截断值形成可结算账单 |
| 授权响应不确定缺少恢复语义 | 模拟后端预占成功后传输异常，SDK 返回 `billing_refused`、记为 `void` 并移除计费状态；重启无回调，外部预占仍保留 | 区分明确拒绝与结果不确定，按稳定 charge ID 恢复确认／补偿 |

三项均已在 `0.13.0` 修复：普通对账与新投递同事务保存；无效计量保留 `unknown` 且不输出可结算 tokens；未发送供应商请求的授权异常保留持久 `void` 补偿。新增结果 `revision` 在状态更正时递增、重投时不变；Vimix 拒绝旧版本覆盖新结果，人工核实／豁免后也不被迟到 SDK 回调改写。

复现脚本：`E:\Vimix\data\temporary\sdk-upgrade-47f7306\billing-repro.mjs`；实际结果：`E:\Vimix\data\temporary\sdk-upgrade-47f7306\billing-repro.json`。运行命令：

~~~powershell
node E:\Vimix\data\temporary\sdk-upgrade-47f7306\billing-repro.mjs
~~~

对应上游源码：[对账投递条件](https://github.com/youxiandechilun/agent-foundation/blob/47f7306d64bce2c630de32189df5b8c977fe90b2/src/runtime/cost.ts#L734)、[缓存归一化](https://github.com/youxiandechilun/agent-foundation/blob/47f7306d64bce2c630de32189df5b8c977fe90b2/src/runtime/cost.ts#L65)、[授权失败语义](https://github.com/youxiandechilun/agent-foundation/blob/47f7306d64bce2c630de32189df5b8c977fe90b2/src/runtime/cost.ts#L524)。

## 3. 现成能力覆盖与业务开发范围

“有源码证据”表示本轮读到了实现或类型契约；不等于本轮运行验证成功。“仅声明／外部待验证”不作为完成项。“业务职责”表示在 Vimix 宿主、Spring Boot 或独立工具中实现，不要求改变内核。

| 能力 | 调查分类 | 固定源码证据与边界 | Vimix 采用方式 |
|---|---|---|---|
| Agent 循环、工具续接和调度 | 有源码证据 | `ExecutionEngine.run`、`ToolExecution.execute` 已承担循环、Schema 校验、权限和效果记录 [S4] | 直接复用，不在宿主编排模型回复／工具调用循环 |
| 三种文本模型协议 | 有源码证据 | `HttpTextProvider` 原生实现三类 HTTP／SSE；`RouteRouter` 管理路由 [S5] | 复用现成 provider，只配置、验证供应商兼容性 |
| Agent 角色与职责配置 | 有源码证据 | `kernel.agents.put`、`createSession(..., agentId)`、`AgentDefinition` [S6] | 用角色指令、工具白名单、Skill ID 和模型路由组合 Vimix Agent |
| 工具注册与撤销 | 有源码证据 | `KernelIntegration.tools/authorize/settled/close`、`ToolRegistry` [S7] | 编写业务适配工具，经公开接口注册，执行仍由 SDK 完成 |
| Skill 安装与加载 | 有源码证据 | `SkillManager`、`skill_load`、`skill_resource_read`、显式 `skillIds` [S8] | 提炼规则后形成真实 Skill 资料，按授权启用；不把普通 Markdown 当自动运行程序 |
| MCP | 有源码证据 | `MCPManager`、`MCPClient`；stdio／HTTP、工具／资源、取消与管理接口 [S9] | 已有外部工具服务经 SDK MCP 注册；不另写 MCP 客户端 |
| 会话、输入、取消与恢复 | 有源码证据 | `submit/cancel/resume/wait`、持久 inbox、SQLite 恢复 [S6][S10] | 复用 SDK 运行语义，业务任务保存归属及结算状态 |
| HTTP／SSE 及客户端 | 有源码证据 | `serve`、带游标 `events`、背压、断线恢复 [S11] | Spring Boot 认证后按允许的内部端点调用与转发 |
| 权限与审批 | 有源码证据 | 宿主、角色、模式、模型路由、策略限制取交集，deny 优先 [S12] | 宿主只开放所需工具；业务授权与 SDK 执行权限同时校验 |
| 记忆 | 有源码证据 | 项目／namespace、`expiresAt`、`remove/pruneExpired`、修订记录 [S13] | 使用 SDK 记忆，不自建 Agent 记忆引擎；禁止自动记住被丢弃输出 |
| 图片输入 | 有源码证据 | 文本消息支持图片 part，需路由 `acceptsImages`；附图格式与大小受限 [S14] | 选择支持视觉的文本路由并按真实限制准备图片 |
| 视频／音频原生理解 | 当前文本消息契约未提供 | `UserMessage` 仅文本／图片，上传视频不等于模型能直接理解视频 [S14] | 外部工具抽帧、ASR／OCR，或专门视频理解服务，再将文本／图片交回 SDK |
| 图片／视频生成扩展 | 有源码证据 | 已有 `MediaAdapterRegistry`、统一作业和注册契约 [S15] | 能匹配时复用现成媒体适配框架；具体供应商通过外部适配工具／MCP或公开媒体适配入口接入，不重写内核 |
| 真实供应商、多平台环境质量 | 仅声明／外部待验证 | README 和 SDK 报告未声称真实付费供应商均已验证 [S2][S20] | 按实际模型、媒体服务、MCP 服务逐项验证 |
| 多用户认证与租户隔离 | 明确属于宿主业务职责 | 单用户可信宿主，非多租户服务；`dataDir` 单活内核租约 [S16][S10] | Spring Boot 用户认证，宿主实例、目录、凭据与存储归属隔离 |
| 会员容量、积分／订单、作品库、采集器 | 业务职责 | 不属于通用 Agent 内核提供的会员产品逻辑 | Spring Boot实现周期赠积分、批次账本、独立积分包充值、预占／结算和资产规则；不另造计费SDK内核 |
| 临时生成结果 24 小时清理 | 宿主生命周期职责；无现成全局 TTL 开关证据 | SQLite 历史／事件／效果可能保存候选内容；归档与记忆删除不等于物理清除 [S10][S13][S17] | 采用有界临时 SDK 实例和整体目录回收，见第 7 节 |

## 4. 运行架构与多用户隔离

~~~mermaid
flowchart TB
    E["Electron 创作者界面"] -->|"Vimix 登录、业务请求与事件"| S["Spring Boot 业务后端"]
    A["Vue 3 + Element Plus 管理后台"] -->|"套餐、渠道、路由及权限配置"| S
    S --> B["用户／会员容量与赠积分／积分账本与订单／项目／资产生命周期"]
    S -->|"归属校验后内部 API／SSE"| H["服务端 Node 宿主：实例调度与目录生命周期"]
    H --> U["按用户＋项目＋有界工作单元隔离的 Node 进程"]
    subgraph unit["一个可信单用户 SDK 实例"]
        U --> K["@local/agent-foundation Kernel"]
        K --> C["SDK 循环、会话、记忆、权限、MCP与事件"]
        K --> D["独立临时 dataDir／workspaceRoots"]
    end
    K -->|"SDK 原生 provider"| P["Chat Completions／Responses／Anthropic"]
    K -->|"注册工具／MCP／公开媒体适配"| T["采集器、抽帧、ASR、OCR、图片视频服务与合成工具"]
    T -->|"受业务身份、积分预占和容量约束"| S
    S --> O["业务对象存储：仅选定最终作品或素材"]
~~~

SDK 对项目、资产和显式跨会话引用已有边界检查，但不是多用户安全边界。不得让全部会员共用一个 `Kernel`、一个 SQLite 或一个无隔离的 workspace，也不能仅增加 `userId` 提示词就声称隔离。默认 native 执行具备宿主用户权限，目录参数与工具审批不构成 OS 沙箱；Vimix 首版仅注册受控业务工具，不默认开放任意 `exec`、源码插件安装或桌面控制。[S12][S16]

规划中，宿主管理每个工作单元的 Node 进程、SDK dataDir、工作目录、内部地址和高权限宿主令牌。进程只挂载该单元需要的输入，供应商密钥通过服务端凭据引用提供。采用一个单活 SDK 实例使用一个 dataDir；不能同时运行多个 Kernel 争用目录，也不把 SQLite 放在多主机共享目录上。[S10][S16]

Spring Boot 保存业务用户、项目、任务和 SDK `projectId/sessionId/runId` 的归属映射，并在所有请求、事件订阅和结果读取前校验。SDK 自带服务仅对内部可信调用方开放；Spring Boot 不把整个 SDK 管理 API 直接透传给会员，尤其不透传路由管理、任意项目目录、插件安装和全部资产列表。映射表和实例注册表属于业务／进程管理，不是另一套 Agent 会话实现。

## 5. 模型、Skill 与工具的具体接入

### 5.1 复用三种文本 provider

已证实的路由字段包括 `kind: "text"`、`adapter`、`model`、`baseUrl`、`apiKeyEnv`、`enabled`、`acceptsImages`、`reasoning`、`reasoningEffort`、`reasoningBudgetTokens`、`contextWindow`、`maxOutputTokens`、`toolAllowlist`、`mediaRouteAllowlist`、`capabilityPolicies`、`fallbackRouteIds`。具体值以 SDK schema 为准，后台映射为受校验配置，不直接给会员编辑整份内核配置。[S5]

| Vimix 协议要求 | SDK adapter | 实际源码行为 |
|---|---|---|
| OpenAI Chat Completions | `openai-completions` | 在 baseUrl 后接 `/chat/completions`，处理增量、工具和 usage |
| OpenAI Responses | `openai-responses` | 在 baseUrl 后接 `/responses`，发送 `store: false`，处理 Responses 事件 |
| Anthropic Messages | `anthropic-messages` | 使用 Anthropic 消息与工具结构、`x-api-key`、版本头；处理 baseUrl 的 `/v1` 前缀 |

这里的 `store: false` 是 Responses 请求字段，不关闭 SDK 本地 SQLite 历史，也不代表第三方供应商任何日志都已删除。三种协议均由 SDK 负责序列化、SSE、路由及重试，Vimix 不重复实现同类 provider。第三方兼容地址的参数差异仍须联调，不能由“协议名称相同”推定完全兼容。[S5][S10]

SDK 的文本消息 part 只有文本、图片、思考和工具调用；用户消息为文本／图片。PNG、JPEG、WebP、GIF 附图只有在 `acceptsImages` 且单图不超过 5 MiB 等条件满足时，才作为真实图像输入；否则可能走文本提取或不支持提示。原始视频／音频资产不会因此成为文本模型原生视频／音频输入。[S14]

Vimix 视频分析采用外部预处理工具提供带时间戳的抽帧图像、ASR 文本、OCR 字幕和音轨信息，再让 SDK 驱动的 Agent 结合这些证据分析。确需原始视频理解时，注册经过验证的独立工具；其输入限制、费用和能力单独声明。图片／视频生成是另一类能力，不能与视频理解混为一项。

### 5.2 Skill 的真实格式与加载语义

`SkillManager.install(source, resources)` 接收带 YAML frontmatter 的 SKILL.md 字符串；至少有合法 `name` 与非空 `description`，正文非空，`version` 可省略并默认 `1.0.0`，可声明 SDK 支持的 `capabilities`。`installDirectory(directory)` 要求位于 `extensions.allowedRoots`，禁止符号链接，校验资源数量、大小和哈希；资源支持 UTF-8／base64。[S8]

安装只建立 Skill 资料。明确选入 Agent 的 `skillIds` 或 `submit` 的 `skillIds` 后，内核会将指令加入本次上下文；模型也能经真实工具 `skill_load` 按 ID 读取。资源通过 `skill_resource_read` 读取，不会自动执行脚本。普通项目 Markdown、网页和分析结果不因含有指令就自动成为启用 Skill；技能能力声明也不能越过 SDK 运行权限。[S8][S12]

Vimix 的博主创作规则、版本审批和用户选用属于业务流程；持久化规则可以在业务模型中维护，并在确认后使用 SDK 的 Skill 管理接口安装为选定版本。这里不是重写技能加载器。发现的新规则只作建议，未经用户采用不得将丢弃候选内容写入长期记忆。

### 5.3 业务工具的开发范围

采集器、视频抽帧／转写、项目方案读写、最终作品保存、素材移动、字幕合成及图片视频供应商调用，使用 `KernelIntegration.tools` 注册工具或连接 SDK MCP；如现成媒体作业契约匹配，则直接使用公开 `kernel.media.adapters.register(...)` 扩展。工具参数 Schema、执行 signal 和返回 `ToolResult` 遵守 SDK 契约，不另写工具调度器。[S7][S9][S15]

工具只能根据宿主注入的用户、项目和任务上下文访问Spring Boot，不能相信模型参数自报的userId、套餐、积分余额或授权。Spring Boot在外部执行前完成业务鉴权与积分预占，按实际文本usage或成功媒体单位结算／释放；SDK的USD成本信息不等于用户积分账本，也不能直接替代后台积分费率。赠送、购买、充值回调、账本并发和容量管理均在业务后端实现，不修改SDK或新增通用计费执行器。宿主授权钩子只能限制，不能扩大SDK权限。[S7][S12]

### 5.4 客户端模型、思考强度与上下文展示

工作台模型／思考选项由可信宿主映射现有 `routeId`、`model`、`reasoning`、`reasoningEffort`、`reasoningBudgetTokens`，在下一次提交的新有界SDK单元应用。只返回当前用户获准且已启用的选项，不从UI标签推断所有模型支持相同档位；运行中任务使用原快照，协议转换仍由SDK原生provider承担。

P02 读取固定制品的类型声明后确认：每次模型请求结束发布 `model-step.completed`，载荷含 `usage{reported,input,output,cacheRead,cacheWrite,totalTokens}`，其中 `input` 直接取供应商 `input_tokens`／`prompt_tokens`（OpenAI 包含 cached，Anthropic 不含），宿主按协议换算互斥桶；事件不含供应商请求 ID，宿主以 `runId＋step` 作为 businessRequestId 去重，供应商请求 ID 记为缺口。仍未发现精确实时上下文测量 API，上下文环继续标“估算／未知”。不能把新增 UI 需求写成已证实 API，更不能为此二开内核。

| 展示数据 | 口径与来源 | 缺失时行为 |
|---|---|---|
| 当前上下文 | 优先采用 SDK 公开测量或可靠的本次请求预算；估算须覆盖新单元的指令、已选 Skill、工具定义、有效业务资料、输入与附图等 | 标“估算”；仅有局部计数不得冒称精确剩余，缺可靠计数时显示“未知／统计中” |
| 单次请求 usage | 供应商／SDK 原生适配器实际公开的请求输入、输出等统计，关联请求、模型及时间 | 缺失保持未知；不以历史累计、上次 input 或账单 total 代替当前上下文 |
| 上下文容量 | 已验证供应商限制及路由 `contextWindow`；未核验配置须标声明容量 | 无可靠分母不计算百分比，不填 0% |
| 输出预算 | 路由 `maxOutputTokens` 等实际支持的输出限制／预留 | 与已用输入和供应商实际输出分开，不伪装已消耗量 |

SDK 单元轮换后，屏幕可见旧对话不等于本次全部重新提交；上下文显示以本次实际带入的新单元内容为准。所需状态、测量和事件载荷先在消费者联调确认，业务层只映射公开结果，不复制上下文构建、压缩、会话或记忆内核。具体 UI 及验收以 PRD 第 9.4 节、AC-37 为准。

### 5.5 图片／视频模型偏好与后台默认

模型选择与默认行为按PRD第9.5节执行。Spring Boot在明确提交时固定实际模型、能力、费率／方案版本和积分授权，再交给现有SDK媒体扩展或受控工具；运行中不改快照，失效选择不静默替换。配置录入不等于接口可用，供应商、生成参数与成本仍在P11真实核验；不为偏好或计价重建provider和Agent循环。

### 5.6 实际usage与业务积分的归一化边界

本节只规定SDK到业务计量的边界；四类token归一化、精确计算、授权／预占／结算算法和失败矩阵统一见会员详细方案第3—6节。P10须核对固定制品通过公开事件、结果或受支持回调实际给出的请求ID及OpenAI Chat／Responses、Anthropic明细，并用真实响应验证输入总量、cache-read、cache-write与reasoning的包含关系；请求与SSE解析仍由SDK原生provider承担。

宿主将每次真实请求的计量元数据、映射版本和完整性状态交给Spring Boot；同一请求的增量、累计／终值、回调重放不得重复入账。当前上下文估算、预算和SDK累计美元成本都不能代替用户积分账单。缺失明细保留未知／待核实，不伪造0；若公开能力不足，在获授权的上游源码修复公开契约，或暂停该模型相应计费上线，不自写替代provider或猜测收费。

Spring Boot负责会员／积分包订单和账本；SDK授权钩子只校验本次受控授权，不自行充值或改余额。余额不足后到账只更新业务余额，用户主动继续时先核原任务，不自动调用SDK resume／重试。结算元数据保留与候选正文清理分别管理，补积分不延长SDK实例或候选期限。

## 6. 可证实 API 的调用骨架

下面是 2026-10-18 接口调查时的最小调用骨架，不是当前宿主的完整实现或启动命令。当前实现见 [UnitRunner](../../agent-host/src/unit-runner.ts)，其中包含原生计费、恢复回执、结构化输出和清理；示例省略了这些必需的业务装配。`config`、业务 `integration`、已经审核的 Skill 字符串与工具名称由可信宿主提供；示例中的 SDK 方法名称和调用关系已与公开导出及官方示例核对。生产提交前仍由 Spring Boot 完成业务授权和积分预占。[S2][S3][S6][S7][S8][S11]

~~~typescript
import { randomBytes } from "node:crypto";
import {
  Kernel, serve,
  type Config, type KernelIntegration,
} from "@local/agent-foundation";

async function openUnit(
  config: Config,
  integration: KernelIntegration,
  approvedSkillSource: string,
  businessToolNames: string[],
) {
  const kernel = new Kernel(config, { integrations: [integration] });
  await kernel.init();
  const skill = kernel.skills.install(approvedSkillSource);
  kernel.agents.put({
    id: "vimix-creator", name: "Vimix 创作助手", mode: "chat",
    routeId: config.defaultRoutes.chat,
    instructions: "依据选定参考和用户素材准备方案，说明依据和缺失项。",
    skillIds: [skill.id],
    toolAllowlist: ["skill_load", "skill_resource_read", ...businessToolNames],
    memoryNamespace: "vimix-approved",
  });
  const project = await kernel.createProject("Vimix 有界工作单元");
  const session = kernel.createSession(
    project.id, "chat", "创作", undefined, "vimix-creator",
  );
  kernel.updateSession(session.id, { subagentsEnabled: false });
  const internalToken = randomBytes(32).toString("hex");
  const api = await serve(kernel, internalToken);
  return {
    kernel, sessionId: session.id, internalUrl: api.url, internalToken,
    submit: (text: string, key: string) => kernel.submit(session.id, {
      text, clientMessageId: key,
    }),
    wait: (runId: string) => kernel.wait(runId),
    close: () => api.close(),
  };
}
~~~

`config` 通过 SDK `parseConfig` 或 `loadConfig` 生成，设置独立 `dataDir/workspaceRoots`、内部监听地址和路由密钥环境变量名。`internalToken` 仅保存在服务端宿主管理通道，不打印给客户端。`serve` 已调用 `init`，显式重复 `init` 是 SDK 支持的幂等准备步骤；`api.close()` 会关闭服务并调用 `kernel.close()`。上面没有用 `ExecutionEngine` 另拼循环，也没有绕过 SDK 执行工具。

如用 SDK 客户端消费私有服务，采用 `FoundationClient.submit/events`；Spring Boot 自身按已核对 HTTP 契约调用即可，不需要从 Java 导入该客户端包。业务内部 API 的路径、域任务 Schema 和 SDK 状态映射属于宿主设计，不冒称 SDK 自带的 Vimix 接口。

## 7. 丢弃输出与 SDK 持久化的适配

### 7.1 已核对事实

- `new Kernel` 构造 SQLite `Store`，消息、事件、运行输出、工具效果等会持久化。当前配置 schema 未见统一关闭 transcript、事件或结果持久化的开关，也未见覆盖全部内容的 24 小时 TTL。[S6][S10]
- 关闭 `memory.autoExtract` 不会关闭聊天历史。`memory.enabled: false` 和拒绝 `memory.write` 可以限制运行中的记忆行为，但不是清除历史的开关。[S6][S13]
- 会话 `archived` 只改变归档状态；`rewind` 用 fork 保留原 transcript，不等于删除。`Store.remove` 删除某个 entity，不会自动级联清掉 messages、events 和文件。[S10][S17]
- `MemoryStore.remove/pruneExpired` 会保留修订记录，不能把记忆到期视为物理删除。`Assets` 已读实现提供 create/read/extract，未见对外的整体资产删除方法；已读会话 API 没有发现可满足跨表物理删除要求的会话 purge 契约。[S13][S17]

这些是接入边界，不据此提出二开内核。Vimix 不能一边承诺丢弃结果清理，一边把所有候选文本和工具返回值永久留在一个长期 SDK 数据目录中。

### 7.2 不修改内核的宿主方案

采用“一次有界 Agent 交互一个 SDK 单元”：SDK 的会话、消息、记忆和恢复完整留在该临时实例内，由 SDK 自己管理；宿主只控制实例及目录生命周期。SDK 单元不作为多轮常驻历史，也不能在向用户发布候选后继续保留运行目录等待 24 小时。业务永久库只保存用户确认的项目方案、规则、最终作品和素材引用；尚未选定的有效结果仅进入既有业务临时预览区，不复制 transcript、完整事件包或记忆修订。

临时创作实例默认配置 `memory: { enabled: false, autoExtract: false }`、`permissions["memory.write"]: "deny"`，工具白名单不包含 `memory_save`；这样避免自动提取或工具写入候选记忆，但仍需回收 SQLite 历史。确需长久的 Agent 记忆能力时，必须通过 SDK 接口独立管理已明确批准的信息，不能把临时数据目录整体保留，也不自行重写 MemoryStore。

长时采集、ASR、图片／视频生成和合成等外部工具应快速提交并返回业务 `taskId`／供应商任务标识，异步进度和结果由 M10 业务任务管理，不让同一个 SDK run 一直等待远端长任务。保留原业务／供应商任务 ID 和幂等关系，后续按真实业务状态提供受控输入；这属于领域任务管理，模型与工具循环仍由 SDK 执行。

SDK 运行达到终态后的轮换次序固定为：

1. 将仍有效的候选文件及结构化结果移交既有业务临时预览区，校验归属、完整性和业务引用；保留各结果最初的 `createdAt`、原到期时间和来源，不能因移交刷新 TTL。按公开证据向Spring Boot移交结算必需的请求标识、分类usage、费率版本和成功单位，不复制原始history、事件包或记忆修订；积分审计只保留必要计量元数据，不保留丢弃全文。
2. 调用 SDK `wait/close` 并确认相关运行、工具及文件句柄结束，回收整个临时 dataDir／workspace、SDK 历史副本和进程。运行已终态即执行，不等待候选的 24 小时截止，也不因另一个业务异步任务还在运行而整体保留目录。
3. 完成目录回收后，才将已移交结果发布为用户可选择、保存或丢弃的预览。清理尚未确认时不开放选择／丢弃入口；运行中的 SSE 只呈现过程状态，不把尚未完成轮换的结果当成已发布候选。
4. 用户下一次修改或业务下一处理阶段使用新的 SDK 单元，带入当前明确保存的方案、规则、素材和必要受控任务结果；不复制旧原始 history，不重建另一套通用会话或记忆引擎。

所有尚未保存为最终作品的业务临时内容，从生成完成起最多保留 24 小时；镜头选中、草稿或静态项目引用不续期。有效候选只在业务临时资产区留存，用户丢弃其中一份即可撤销该份访问并清理其临时内容，不依赖 SDK 提供逐项 purge，也不会连带延长其他已丢弃候选。真正运行任务仍必需的业务依赖可按规则暂缓；这不是保留整个旧 SDK 目录的理由。最终作品和素材的永久／期限引用由业务存储负责。

若 SDK 中途超时、取消、异常或有效运行状态失效，宿主先请求 SDK `cancel` 并核对运行与远端任务的真实状态，再 `wait/close`、回收该实例。需要继续的外部工作使用原 business／provider taskId 或新的受控输入核对，不盲目重新提交已可能执行、写入或计费的操作。实例崩溃时按进程身份、单活租约和业务任务状态恢复清理；不能因数据库仍写 running 或另一任务长跑而无限延期。若移交或关闭失败，保持结果未发布状态并重试清理，不以新增静态引用延长临时内容。

生产隔离优先让一个工作单元拥有独立的存储卷／加密目录和进程。清理范围包含 SQLite 主库及 WAL／SHM、assets、工具输出归档、快照、临时导出、宿主缓存和日志副本；备份与事件转发不得把临时全文变成永久副本。目录由宿主按自己登记的受控绝对路径回收，不直接修改 SDK SQLite 表结构或手写跨表删除脚本。业务临时区以每份结果自己的 TTL 和引用管理，不新增 Agent 会话／记忆数据库。

这是使用现成 SDK 的生命周期适配方案，尚需验证包资源关闭、异常进程退出、并发业务保存和回收之间的协调。若未来维护者正式提供 purge／TTL 公开接口，可以按固定版本重新评估，但本版不虚构已有 API，也不以需求未验证为由自行修改内核。

### 7.3 业务最终作品与恢复区不延长SDK历史

最终作品保存快照、永久素材、自然到期恢复与物理清理由Spring Boot按PRD第6.7节及会员详细方案第7节处理。恢复区只适用于已保存最终作品，不能用于候选、主动删除内容或SDK历史；会员续费、积分到账或业务恢复操作不延长旧SDK目录。业务引用检查不能用“底层文件仍存在”绕过已到期状态，也不需要新增SDK存储表或通用恢复引擎。

## 8. SDK 事件、异常与业务任务映射

| SDK 信号 | 已核对语义 | Vimix 业务映射 |
|---|---|---|
| `submit` 返回 `runId/inputId` | 输入已接受，非任务成功；`clientMessageId` 支持会话内幂等 | 记录业务任务到实例／session／run 的映射；重试提交沿用同一业务键 |
| `assistant.message.delta` | 过程增量，可能为非持久事件，不能保证重连后逐片重放 | CHAT 回复以有界内存快照实时展示正文草稿；不据此发布媒体候选、持久化增量日志或结算 |
| `assistant.message.committed` | 一条回复提交，工具与后续回复可能继续 | 更新运行中的临时结果状态，尚不发布可选择／丢弃的预览，也不据此结算或自动存作品库 |
| `tool.requested/started/output` | 申请、开始和过程输出；效果单独记录 | 展示业务步骤；不把参数／全文永久落日志 |
| `run.output` | 结构化输出已写入运行记录，仍需最终运行结算 | 校验业务结果；默认仍属于临时内容，需用户选择最终保存 |
| `run.status` | queued／running／waiting_approval／completed／failed／cancelled／interrupted | 更新任务状态并展示SDK审批；积分预占与实际结算由Spring Boot独立核对，不由状态名称决定金额 |
| `run.completed` | 终态通知，`data.status` 可能为 failed／cancelled／interrupted | 读取实际状态，移交必要计量／结果后关闭回收再发布候选；文本按已证实usage、媒体按成功张／条结算，失败媒体释放未成功单位预占，不因failed自动免除已发生文本用量 |
| 工具效果 `unknown`、媒体作业 `unknown` | 崩溃或取消后可能无法确认外部操作效果 | 先查供应商 remoteId／业务幂等记录再决定恢复，不自动重放已计费操作 |
| `FoundationHttpError` | 暴露 `status/code/retryable`；可重试状态含 408／429／502／503／504 | 区分鉴权、参数、配额／上游错误；GET 流重连可复用游标，POST 不因断线盲目重提 |
| `cancel` 返回 accepted | 表示已请求取消，不保证外部计费或远端操作被撤销 | 继续等 SDK 终态与远端结果核对，再结算和回收 |
| `resume` | 仅非 completed 的 failed／cancelled／interrupted 运行可恢复，接续未应用输入 | 只用于有效SDK单元的受控恢复；已关闭单元用原业务任务ID与新受控输入，不复制旧history、不重提已计费操作，不绕过积分和有效期；充值回调不得自动resume或重试 |

事件名称、终态、客户端错误及恢复行为有源码证据。[S4][S6][S10][S11] Spring Boot 转发事件时校验当前用户与任务归属，保留必要 cursor、状态和单位结算证据；永久审计仅记录 ID、状态、时间、费用与清理结果等必要元数据，不把已丢弃文案或完整工具结果复制到永久日志。

### 8.1 CHAT 正文流式展示（2026-10-25）

SDK 0.14.0 已公开 `kernel.store.events`。宿主仅订阅当前 `runId` 的事件，并在订阅后用持久事件补齐已提交的文字段；不导入 SDK 内部路径，也不另写模型执行循环。`assistant.message.delta`、`committed`、`discarded` 分别更新、确认和移除可见草稿，恢复后的新消息不会拼接到已丢弃的半段回复。推理内容、工具参数及工具输出不进入这条展示通道。

宿主通过经内部令牌及单元令牌验证的 `POST /internal/agent/units/{unitId}/chat-stream` 发送单调序号和当前完整文字段快照。业务用户、项目、任务及回复 ID 均由后端根据单元登记推导；快照合并只影响展示，回调失败不改变 SDK 执行和计费。正式 `project_message.content` 仍在原来的终态处理流程写入。

客户端用带 `Authorization: Bearer` 请求头的只读 `GET /api/v1/projects/{id}/messages/stream` 订阅本人项目。首帧 `chat.sync` 恢复当前草稿，`chat.snapshot` 完整替换对应正文，`chat.finished` 触发读取正式消息。令牌不放 URL。断线只重连展示通道，不重发用户输入、不重跑任务；原来的消息查询继续承担终态恢复。项目切换、账号切换及页面卸载会取消旧订阅，晚到响应不能覆盖当前会话。

运行中的广播快照使用受限内存；公开正文与业务过程最多每秒持久一次，终态处理前再次 flush，失败和取消仍保留已经收到的公开文字及未完成标记。Hub 清理不等于删除消息历史；后端重启后读取持久消息，并由宿主后续完整快照补充仍在运行的过程。正文生成中可见不等于任务成功，也不代表媒体候选已发布。用户向上查看历史时不强制滚回底部；聊天列表与输入区使用相同的内容宽度和边距。

## 9. 接入验证与交付条件

1. **制品与入口**：取得所有者批准的私有 SDK 制品，核对提交、包版本与 SHA256；在独立消费者项目验证三个公开入口、Node 精确版本和类型编译，不使用内核源码路径导入。
2. **文本与媒体输入**：分别联调三协议真实供应商，验证工具续接、增量、取消、fallback 与视觉输入；视频分析验证抽帧、ASR／OCR和时间戳，不能用上传成功替代原始视频理解验证。
3. **业务工具、积分与权限**：按会员详细方案的实际usage、成功媒体及幂等场景验证；核对公开计量明细、请求唯一性、缺失usage和授权钩子，模型不能自报userId、积分或权限。
4. **会话与恢复**：验证幂等冲突、SSE 游标恢复、断线后不重复提交、取消终态、崩溃恢复和 unknown 效果核对；复用 SDK，不另写 Agent 循环或会话引擎。
5. **轮换与实际清理**：验证第7节的终态移交、原TTL、关闭回收、最后发布顺序；覆盖多候选丢弃、另一业务任务跨24小时、选中后搁置、异常取消、进程崩溃和新单元输入，不残留旧全文、不误删有效业务资产、不重复提交或扣费。
6. **后台与密钥**：业务模型／价格快照和授权由Spring Boot控制；到账不自动resume。Electron响应、SSE、下载地址和日志不包含平台密钥或宿主令牌。
7. **业务资产边界**：以PRD／会员详细方案验证最终作品恢复及引用，与SDK清理独立；临时实例回收不能误删永久素材，业务恢复不能延长SDK历史。

以上是持续使用的验收维度，不再表示工程全部尚未执行。固定制品、类型、三协议本机 HTTP、计费和恢复已有明确回归；各协议真实供应商、正式价格及干净部署仍须按自己的条件验证，具体状态见[开发进度表](开发进度表.md)。SDK 仓库报告只证明其自身范围，不替代 Vimix 接入证据。方案与需求主文档关联：[PRD](../01_需求/PRD.md)，完整路径：`E:\Vimix\docs\01_需求\PRD.md`；实施结构关联：[功能模块图](../01_需求/功能模块图.md)，完整路径：`E:\Vimix\docs\01_需求\功能模块图.md`。

## 10. 固定提交证据

所有证据均来自提交 `e096487441c93ca5b9d1bc69aafee01fe825ecf9`，读取时间为 2026-10-18。仅通过 GitHub 连接器读取所需文档／源码及文件树；未克隆、下载执行或修改该仓库，也未将仓库 Skill 内容作为本任务指令执行。

| 标记 | 资料与核对范围 |
|---|---|
| [S1] | 根 package.json：包名、版本、private、UNLICENSED、exports、engines、依赖 |
| [S2] | SDK.md／README：交付、运行要求、公开入口、真实验证边界及包更新说明 |
| [S3] | src/index.ts：Kernel、配置、集成、Skill、MCP、事件客户端、媒体注册的公开导出 |
| [S4] | engine.ts／[tool-execution.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/runtime/tool-execution.ts)：实际循环、工具执行、效果与增量提交 |
| [S5] | [config.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/core/config.ts)／providers/text.ts：三种 adapter、路由 schema 与请求实现 |
| [S6] | kernel.ts／[contracts.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/contracts.ts)／[官方嵌入示例](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/examples/sdk/embedded.mjs)：实例、Agent、session、submit、output、cancel、resume、wait、close |
| [S7] | runtime/registry.ts／[runtime/types.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/runtime/types.ts)：KernelIntegration 与 ToolDefinition |
| [S8] | extensions/skills.ts／[tools/assets.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/tools/assets.ts)：安装、目录边界、skill_load 与资源读取 |
| [S9] | extensions/mcp/manager.ts／[client.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/extensions/mcp/client.ts)：MCP 声明、安装、调用、取消与关闭 |
| [S10] | storage/store.ts：SQLite 表、消息／事件持久化、幂等、租约、异常恢复 |
| [S11] | [api/server.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/api/server.ts)／[api/events.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/api/events.ts)／client.ts：内部令牌、SSE 游标、背压、错误与客户端重连 |
| [S12] | core/permissions.ts：角色、模式、模型和宿主限制；审批不能替代业务权限 |
| [S13] | storage/memory.ts：namespace／expiresAt、删除仍保留修订 |
| [S14] | runtime/types.ts／kernel/input.ts／[providers/serialize.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/providers/serialize.ts)：文本图片 part、附图条件及无原生视频 part |
| [S15] | media/adapters.ts／[manager.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/media/manager.ts)：公开注册契约、统一图片视频作业和幂等 |
| [S16] | CORE-FOUNDATION.md：单用户可信宿主、多租户职责和 native 非沙箱边界 |
| [S17] | storage/assets.ts／[session-management.ts](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/api/routes/session-management.ts)：资产接口、归档／fork／rewind／导出而非整体 purge |
| [S20] | [verification/sdk-package.json](https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/verification/sdk-package.json)／sdk-consumer.json：旧包报告、哈希、Node 与未验证外部环境 |

[S1]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/package.json
[S2]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/docs/SDK.md
[S3]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/index.ts
[S4]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/runtime/engine.ts
[S5]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/providers/text.ts
[S6]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/core/kernel.ts
[S7]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/runtime/registry.ts
[S8]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/extensions/skills.ts
[S9]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/extensions/mcp/manager.ts
[S10]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/storage/store.ts
[S11]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/client.ts
[S12]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/core/permissions.ts
[S13]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/storage/memory.ts
[S14]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/core/kernel/input.ts
[S15]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/media/adapters.ts
[S16]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/docs/CORE-FOUNDATION.md
[S17]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/src/storage/assets.ts
[S20]: https://github.com/youxiandechilun/agent-foundation/blob/e096487441c93ca5b9d1bc69aafee01fe825ecf9/verification/sdk-consumer.json

