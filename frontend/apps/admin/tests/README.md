# 管理后台回归测试

从 `frontend` 目录使用项目锁定的 pnpm 8.15.4：

```powershell
corepack pnpm install --frozen-lockfile
corepack pnpm --filter @vimix/admin test
corepack pnpm --filter @vimix/admin test tests/auth-http.test.mjs tests/resource.test.mjs
```

`test` 使用 Node 内置测试运行器，并发固定为 2，与 `python scripts/manage.py check admin` 中的回归步骤一致。测试参数中的路径相对于 `frontend/apps/admin`。`corepack pnpm test` 从 `frontend` 依次运行后台和客户端，避免重复开启过多 esbuild worker。

回归通过 Vite 加载真实 TypeScript 模块，覆盖 HTTP／鉴权、输入与响应契约、分页、模型和通道配置、状态竞态及资源清理；少量组件使用轻量 Vue renderer 验证交互。网络请求使用 mock 或本地 fixture，不需要数据库、真实管理员账号、供应商密钥或支付通道，也不应修改实际业务数据。

文件级 Vite server 用 `after` 关闭，Vue effect scope 和全局 mock 在测试结束后释放。涉及账号、筛选或目标切换的异步操作应验证迟到响应无法覆盖新状态。不同文件的 server 配置可能需要真实 Vite 配置、别名或独立的契约加载上下文，不把这些差异合并成隐含全局状态。

完整检查从仓库根目录运行：

```powershell
python scripts/manage.py check admin
```

这会运行回归、类型检查和生产构建。回归使用模拟响应，不代表真实通道、商业支付、生产部署或人工页面验收已经通过。
