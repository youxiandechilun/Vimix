# 客户端真实验收脚本

本目录用于经明确授权后，针对本机真实 Vimix API 挂载客户端 SFC 或组合式函数验收。它们不会操作系统鼠标键盘，也不属于 `pnpm test` 或 `manage.py check desktop` 的默认回归。默认回归说明见 [测试 README](../tests/README.md)。

所有脚本均支持 `--help`，帮助模式不发业务请求。运行时需先启动本机后端及该场景所需服务，并通过 `VIMIX_EXISTING_SESSION_TOKEN` 提供当前有权限的已有会话。可用 `VIMIX_EXPECTED_USER_ID` 固定预期账号；项目、任务、方案 ID 必须显式指定，不再默认使用开发者本机数据，也不通过 SQL 或开发种子自动取得会话。会话只进入进程内存，不把实际 token、密钥或完整命令行写入文档和仓库。

从 `frontend/apps/desktop` 运行下表命令。`<...>` 为必填参数，`[...]` 为可选参数。先查看帮助，再按实际授权范围执行。

| 脚本与参数 | 前置条件与允许的行为 |
|---|---|
| `node scripts/real-import-history-read.mjs <projectId> [projectId ...]` | 项目具有导入来源；只读正常 API 和历史组件，不提供执行控件。 |
| `node scripts/real-draft-recovery-read.mjs <projectId> <absoluteDraftDirectory>` | 已有对应本机草稿；读取原生草稿并重复重开，核对原文件字节不变，不写业务或本机草稿。 |
| `node scripts/real-studio-cover-read.mjs <projectId>` | 项目已有设定图；只读原图、签名及真实组件，验证重开后的封面。可用 `VIMIX_COVER_READ_OUTPUT` 指定汇总文件。 |
| `node scripts/real-repair-card-read.mjs <sourceTaskId>` | 服务端已投影修复链的原任务；只读任务卡、修复链和用户主动打开的日志，不提交修复。 |
| `node scripts/real-studio-applied-task-restore.mjs <projectId> <oldTaskId> <appliedTaskId> [ownerId]` | 同一剧本有旧失败分镜任务及更晚、已应用的新成功任务；只读真实记录，在隔离内存构造旧流程和惰性收据，不重复应用。`ownerId` 省略时须提供 `VIMIX_EXPECTED_USER_ID`。 |
| `node scripts/real-studio-asset-queue-reopen.mjs <projectId> [ownerId] [--journal <absolutePath>] [--flow-journal <absolutePath>]` | 专项复现已完成六项设定与旧“5 完成＋1 请求中”队列。须显式提供下文的方案／目标参数；只读真实项目、任务和冻结提示词，在内存重放旧队列。不会改桌面存储或业务记录。 |
| `node scripts/real-studio-video-controls.mjs <projectId> [--compose --execute]` | 已有当前分镜的真实视频及正片；默认读取视频、播放器和组件。仅同时指定 `--compose --execute` 才通过现有 API 重新本机合成，不允许模型生成。 |
| `node scripts/real-studio-result-recovery.mjs <projectId> <taskId> --execute` | 同一项目原任务有可找回结果；只放行原结果找回和本机合成，会产生恢复／合成的业务写入，不重新生成媒体或另建模型请求。 |
| `node scripts/real-studio-task-retry.mjs <projectId> <failedTaskId> --journal <absolutePath> --execute` | 原文字任务已明确失败且可重试；挂载正常工坊页，打开指定原任务，只点击一次“按当前草稿重试”。使用新授权，可能产生真实文字模型费用；记录受理收据后退出，不自动再试或取消后台任务。 |
| `node scripts/real-studio-task-retry.mjs <projectId> <succeededTaskId> --journal <absolutePath> --verify-only` | 只读重开指定已成功任务，确认页面内原结果可见。所有业务写入均被拒绝，不点击重试、应用或生成；与 `--execute` 互斥，使用新的独立验收 journal。 |
| `node scripts/real-studio-missing-setting-retry.mjs <projectId> --execute` | 项目只有一项缺少设定图，其余已交付；使用当前模型及原描述，通过正常客户端补齐这一项，可能产生真实模型费用和结果保存。 |
| `node scripts/real-studio-storyboard-project-switch.mjs <projectId> <otherProjectId> [ownerId] --execute` | 已识别并保存设定的目标项目和另一个可访问项目；仅放行一次正常分镜任务及目标项目结果保存，验证切换后恢复。可能产生真实文字费用；不生成图片／视频或自动重复任务。`ownerId` 省略时须提供 `VIMIX_EXPECTED_USER_ID`。 |
| `node scripts/real-studio-flow.mjs --execute [--resume] [--through setup|storyboard|video]` | 从输入剧本走真实工坊流程，创建项目、保存结果并可能生成文字、图片、视频；会产生真实费用。沿用客户端当前已选、可用的真实模型，脚本不修改模型偏好。默认只到设定阶段，`--through` 的拼写错误会在执行前拒绝。 |

旧队列专项还要求提供 `VIMIX_ORIGINAL_ASSET_PLAN_ID`、`VIMIX_RETRY_ASSET_PLAN_ID` 和 `VIMIX_PENDING_ASSET_KEY`，分别对应真实六项方案、单项重试方案和旧队列未完成目标。仍会严格验证方案归属、冻结提示词、原文、签名及“5＋1”场景；不符合前提应更换明确的验收数据，不能放宽断言冒充通过。传入 journal／flow-journal 时路径必须为绝对路径，文件仅被读取并装入隔离内存。

完整流程可显式传入 `--script-file <UTF8文件>`、`--journal <文件>`、`--segment-seconds <1..30>`、`--expected-shots <数量>`、`--max-assets <数量>`、`--first-frame` 和 `--save-final`。自定义 journal 使用同名 `.storage.json` 隔离客户端收据，已有文件须明确 `--resume`；新运行不会覆盖它。剧本数量、镜头时长或设定数量超出约束时，在进入对应媒体付费步骤前拒绝继续。未传参数时保留原有默认行为。

`--first-frame --through video` 使用正常客户端“补齐缺少的镜头图片”，核验每镜原 run 的方案、后端镜头、候选、受控素材和内容签名，再使用首帧模式生成视频。图片和视频仍走正常准备、报价、确认及冻结来源，不直接调用供应商。最终仅认可同一来源及同一合成任务的精确候选；`--save-final` 再通过正常保存入口存入作品。日志记录完整媒体提示词、其摘要、参考素材、原请求键和任务元数据，用于核对静态构图及动态描述实际传递；不包含会话 token。

`real-studio-flow --resume` 默认读取仓库忽略的 `logs/real-script-client-flow.json` 与 `data/temporary/real-script-client-storage.json`，使用自定义 journal 时须重复同一路径，沿原项目阶段继续。仍需 `--execute`，并核对当前账号；原付费队列收据缺失时拒绝重新提交。保存阶段超过本次 `--through` 时拒绝恢复，须显式选择该阶段，避免默认设定验收意外继续视频费用。其余脚本的汇总也写入 `logs/`，目录会按需创建；这些数据、原件、签名链接、用户正文和验收日志均不应提交。

旧 `real-studio-asset-status-read.mjs` 只断言某个历史项目恰好五张成品和一个固定场景 ID，项目补齐后已不能复跑，因此移除。其行为边界继续由 `tests/studio-generation.test.mjs`、`tests/studio-asset-pipeline.test.mjs` 和 `tests/studio-task-progress.test.mjs` 的离线回归覆盖。历史验收记录仍表示当时的数据状态，不代表所有项目都应满足旧快照。

`real-acceptance.mjs` 集中参数、显式会话、账号期望、输出目录、精确候选归属断言和 `--help` 规则，不直接连接 API。离线输入／帮助回归和语法检查不会运行真实模型或商业支付；真实验收需独立取得该次执行的明确授权。
