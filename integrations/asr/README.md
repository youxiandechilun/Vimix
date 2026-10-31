# 本机语音转写

`transcribe.py` 使用 faster-whisper / CTranslate2，输出带时间戳的 JSON。默认 large-v3、CUDA、float16；不因 GPU 或模型失败偷偷切换 CPU/小模型。显卡与本机配音通过 `data/run/local-audio-gpu.lock` 串行占用，短进程退出后释放模型显存。

从仓库根目录执行，Windows 的 `python` 应是 `.venv\Scripts\python.exe`，其他平台使用自己的已安装依赖解释器：

```powershell
python -m pip install -r integrations/asr/requirements.txt
python integrations/asr/download_model.py --help
python integrations/asr/download_model.py
python -I integrations/asr/transcribe.py --help
python -I integrations/asr/transcribe.py --audio <本机音频.wav> --models-dir data/models/whisper --offline
python scripts/manage.py check integrations
```

下载命令明确联网，使用脚本内固定的官方版本、文件长度与 SHA-256 验证，并保留可校验的断点。模型写入忽略的 `data/models/whisper/large-v3`，不提交到 Git。下载模型与业务转写是两个阶段；`--offline` 强制只使用本机文件，避免首次转写才启动大模型下载。

`--model`、`--device`、`--compute-type`、`--models-dir` 的实际支持值以 `--help` 为准。显式 CPU 示例为 `--model small --device cpu --compute-type int8`，需要相应本机模型，不能把这个示例写成业务默认回退。音频始终在本机处理；自动回归用替身验证加载、锁和 JSON 边界，不证明 GPU 或特定硬件性能已经验收。
