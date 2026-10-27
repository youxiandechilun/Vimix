# 桌面回归测试

从`frontend`目录使用项目声明的pnpm 8.15.4安装锁定依赖。完整检查由仓库根目录的`python scripts/manage.py check desktop`运行，包含Node组件测试、Renderer/Electron类型检查及构建。Windows将Node测试并发限制为2，避免大量esbuild子进程争用。

测试使用无界面的真实Vue组件宿主，不会操作桌面鼠标键盘。生成服务使用mock或本地HTTP stub，不需要真实生成供应商密钥。

## 原发行对照的可选输入

随仓库提交的pure切片、manifest、golden案例及Vimix的实际桥、组件、持久化与恢复回归可以直接运行。部分额外VM差分需要用户自行提供老马0.1.219的原发行文件；仓库不包含完整安装包。

通过环境变量`LAOMA_ORIGINAL_ROOT`指定解包后的`renderer-dist`目录，内含原`main.js`、`chunk-EHNCYQAV.js`及manifest要求的其它chunk。测试先校验固定SHA，再只执行白名单纯声明，不运行原程序初始化、UI、网络或桌面入口。

没有这些外部文件时，相应VM差分会明确跳过，不妨碍生产构建或其余回归。部分早期测试保留原研究机器的默认路径作为本机便利；其它机器应显式设置环境变量。验收文档中“0跳过”表示当时本机已提供匹配原件，不表示全新机器自动拥有原发行物。

原件字节偏移和哈希保存在`src/creation/*.manifest.json`及`electron/jianyingDraft.manifest.json`。旧的研究期提取脚本位于忽略的本机研究目录，不是构建步骤或运行依赖；不要将运行时数据、密钥、完整客户端安装包或生成日志加入源码提交。
