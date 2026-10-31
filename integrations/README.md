# 外部与本机集成

这里保留数据源、媒体传输和本机语音边界。自动回归统一从仓库根目录运行：

```powershell
python scripts/manage.py check integrations
```

该入口运行各目录的 `test_*.py` 和运行脚本回归，不启动数据源同步、不下载模型、不调用真实供应商、不进行 GPU 推理，也不改变正在运行的服务。模型下载、配置登记和真实验收需单独显式执行，详见[脚本说明](../scripts/README.md)。

| 目录 | 职责 | 运行/部署 |
|---|---|---|
| `douyin-source` | 抖音来源适配、访客会话、媒体获取；真实同步会联网 | `python scripts/manage.py start source`；进程选项用 `python integrations/douyin-source/source_service.py --help` 查看 |
| [media](media/README.md) | 指定物理出口、受控 HTTP、下载断点和诊断 | 由 backend/host 调用标准输入协议，不直接提交新生成任务 |
| [asr](asr/README.md) | faster-whisper 转写，短生命周期进程 | 下载是独立联网步骤；业务使用已验证本机模型和离线参数 |
| [speech](speech/README.md) | Qwen3-TTS 配音回环服务 | 独立环境、固定模型部署证明、显式配置登记 |
| `audio_gpu_lock.py` | 本机转写与配音共享显卡文件锁 | 两类进程按同一锁串行占用 GPU，结束后释放显存 |

依赖安装使用各目录的 `requirements.txt`，执行 Python 解释器与模型路径由环境/参数决定，不依赖项目原开发机器的盘符。媒体下载成功、供应商受理、内容验收和计费确认各有独立状态；连接失败时保留原任务、原 receipt 和未知用量，不能删除它们换请求重试。
