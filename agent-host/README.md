# Agent 宿主开发与验证

宿主通过 `@local/agent-foundation` 的公开入口运行一次有界工作单元，向后端回传业务工具、结果和原生计量。SDK 内核修复在[独立源码仓库](https://github.com/youxiandechilun/agent-foundation)维护；Vimix 只安装经过校验的固定制品。

## 安装与检查

使用 Node 22.19 及以上的受支持版本，当前独立消费者验证为 Node 22.23.2。在本目录执行：

```powershell
npm ci --omit=optional --ignore-scripts
npm run check
npm run build
npm test
```

从仓库根目录执行 `python scripts/manage.py check host` 可完成同一组检查。测试使用临时目录和本机 HTTP 夹具，不需要供应商密钥，不调用真实付费模型；生成的 SDK 数据在测试结束后清理。修改测试后可先执行 `npm run build`，再用 `node --test dist/test/<测试文件>.test.js` 运行相关回归。

`npm start` 会启动真实宿主服务，不属于离线测试。编译到 `dist` 前应先停止本机宿主，避免运行中服务读到正在替换的模块。统一启动入口、端口和完整环境要求见[项目 README](../README.md)。

## SDK 来源核验

当前依赖由 [package.json](package.json)、[package-lock.json](package-lock.json) 固定。制品来源、文件清单和校验值分别见 [manifest](vendor/manifest.json)、[SHA256SUMS](vendor/SHA256SUMS.txt) 和[独立消费者报告](vendor/sdk-consumer-verification.json)。旧制品仅用于历史溯源，当前使用项以依赖与 manifest 为准。

从仓库根目录运行：

```powershell
python scripts/check_repository.py
```

检查器核对制品 SHA256、lockfile 完整性、消费者验证以及健康接口声明的源码提交；它不导入 SDK、不启动服务，也不访问网络。SDK 版本与恢复行为的完整记录见[集成方案](../docs/02_开发/Agent内核SDK集成方案.md)。

## 本机配置与恢复边界

配置来自进程环境和本机忽略目录中的 `data/secrets/host.env`，文件只补充尚未设置的环境变量。`VIMIX_INTERNAL_TOKEN` 必须与后端一致；非本机环境不能使用默认令牌。模型密钥由受控连接注入，不写入业务请求日志或恢复回执。

模型步骤恢复保留已提交上下文和完成工具，每次真实请求仍独立授权；未知用量继续待核。提交应答丢失时核实原请求，不换键重提。回执恢复只重投原结果与账单，不重新执行模型。显式结束失联等待会保留费用记录和停止屏障；有活动执行或有效回执时不能结束等待。

恢复请求被计费授权拒绝时，保留最终授权原因，不能用上一轮网络错误覆盖。明确的 `TEXT_BUDGET_EXHAUSTED` 由后端授权决定产生并经宿主类型化传递；未知错误码不提升为公开合同。原未知费用继续待核，被拒绝且未发送的请求不产生新模型用量。

运行数据位于忽略的 `data` 和 `logs` 目录，不加入提交。日志只保留标识、状态、计数和耗时，不能增加提示词、工具正文、凭据或签名 URL。
