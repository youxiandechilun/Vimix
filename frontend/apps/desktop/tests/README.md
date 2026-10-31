# 桌面回归测试

从 `frontend` 目录使用项目声明的 pnpm 8.15.4 安装锁定依赖，建议通过 Corepack 调用，避免 PATH 中另一版本的 pnpm 误读锁文件：

```powershell
corepack pnpm install --frozen-lockfile
corepack pnpm --filter @vimix/desktop test
```

单文件或一组定向回归可直接追加测试路径，路径相对于 `frontend/apps/desktop`：

```powershell
corepack pnpm --filter @vimix/desktop test tests/studio-ai.test.mjs tests/task-recovery-action.test.mjs
```

`corepack pnpm test` 从 `frontend` 依次运行后台和客户端回归，避免两套各有 2 个 worker 的测试同时争用 esbuild 与内存。两端 `test` 都固定使用 `node --test --test-concurrency=2`，与仓库统一检查一致。

完整检查由仓库根目录的 `python scripts/manage.py check desktop` 运行，包含 Node 回归、Renderer/Electron 类型检查和构建。只运行 `test` 不代表类型检查、安装包或真实供应商验收已通过。

默认测试使用无界面的真实 Vue 组件宿主、纯函数或本机 HTTP stub，不操作桌面鼠标键盘，不需要数据库、已登录账号、真实供应商密钥或付费模型。Electron 文件回归使用测试临时目录，并验证清理范围。

`helpers/component-host.mjs` 编译真实 SFC 并提供轻量渲染宿主，负责卸载与恢复全局对象，插件安装或挂载失败也执行清理。`helpers/composable-host.mjs` 为组合式函数提供生命周期及 KeepAlive 激活／停用；两者用途不同，业务测试中的 `mount` 包装只负责各自的 fixture。Vite server 应在文件级 `after` 中关闭，组件／scope 应在测试结束后释放；新增异步测试须验证取消、迟到响应及账号／项目隔离。

`scripts/real-*.mjs` 是显式运行的真实数据验收，不属于默认 `test`。其中部分操作会保存草稿、恢复原结果、合成或消耗真实模型费用；前置条件和逐项写入范围见 [真实验收脚本说明](../scripts/README.md)。不要把这些脚本当成离线回归自动运行。

## 原发行对照的可选输入

随仓库提交的pure切片、manifest、golden案例及Vimix的实际桥、组件、持久化与恢复回归可以直接运行。部分额外VM差分需要用户自行提供老马0.1.219的原发行文件；仓库不包含完整安装包。

通过环境变量`LAOMA_ORIGINAL_ROOT`指定解包后的`renderer-dist`目录，内含原`main.js`、`chunk-EHNCYQAV.js`及manifest要求的其它chunk。测试先校验固定SHA，再只执行白名单纯声明，不运行原程序初始化、UI、网络或桌面入口。

没有配置该变量或缺少外部文件时，相应VM差分会明确跳过，不妨碍生产构建或其余回归。所有机器均须显式设置环境变量，不读取研究人员的个人目录。验收文档中“0跳过”表示当时本机已提供匹配原件，不表示全新机器自动拥有原发行物。

原件字节偏移和哈希保存在`src/creation/*.manifest.json`及`electron/jianyingDraft.manifest.json`。旧的研究期提取脚本位于忽略的本机研究目录，不是构建步骤或运行依赖；不要将运行时数据、密钥、完整客户端安装包或生成日志加入源码提交。
