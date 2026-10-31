# 本机 GPU 口播服务

使用 Qwen 官方 `Qwen3-TTS-12Hz-1.7B-CustomVoice`，通过本机回环 HTTP 接口接入 Vimix 的 `openai-speech` 协议。Whisper 使用另一个短生命周期进程，两者通过 `data/run/local-audio-gpu.lock` 串行使用显卡；一次请求完成后进程退出，释放模型显存。

## 已验证的部署方式

- Python 3.12 独立环境：仓库内 `data/runtime/speech-venv`（Windows 使用 `Scripts/python.exe`，其他平台使用 `bin/python`）。
- 一套已验证的 GPU 运行库为官方 PyTorch 2.8.0／torchaudio 2.8.0、CUDA 12.8、RTX 5060。其他硬件应按自身驱动和 PyTorch 支持重新验证，不能把这台开发机器的组合当成通用硬件要求。
- 配音模型：`data/models/speech/Qwen3-TTS-12Hz-1.7B-CustomVoice`，官方版本 `0c0e3051f131929182e2c023b9537f8b1c68adfe`。
- Whisper：`data/models/whisper/large-v3`，CUDA／float16，独立 `.venv`，不自动降级到 CPU 或小模型。
- 服务地址：`http://127.0.0.1:18091/v1`，只监听本机回环地址。
- 凭据：`data/secrets/local-speech-token.txt`，只在本机使用，禁止提交到 Git。

## 启停

从当前仓库根目录执行；下面是 Windows 命令：

```powershell
.venv\Scripts\python.exe scripts\manage.py start speech
.venv\Scripts\python.exe scripts\manage.py status
.venv\Scripts\python.exe scripts\manage.py stop speech
```

模型完整下载后，统一的 `manage.py start`、`start backend` 或 `start desktop` 也会启动 speech。Whisper 由后端在收到转写任务时按需启动，不需要常驻端口。这里没有添加 Windows 开机任务。

子进程沿用启动服务所用的 Python 解释器。FFmpeg 使用 `--ffmpeg`、`VIMIX_FFMPEG` 或 PATH 配置，不依赖特定机器的工具目录。

## 使用

Vimix 设置 → 生成模型：

1. 语音转写选择“本机 Whisper”。
2. 口播配音选择“本机 Qwen3-TTS 1.7B · GPU中文口播”。
3. 进入项目画布的声音编排，点击“生成口播配音”，填写文案，确认零积分报价后生成并试听。

`alloy` 对应中文 `Serena` 女声，`onyx` 对应 `Uncle_Fu` 男声；可直接输入 `Vivian`、`Serena`、`Uncle_Fu`、`Dylan`、`Eric` 等音色名。语速支持 0.25—4；服务将自然语速生成的音频通过 FFmpeg 调整速度并输出 MP3，音高不随速度直接升降。

长文按自然标点分成最多 100 字的小段后顺序生成并连接，不丢弃后续文案。请求有总时间限制，文案过长或 GPU 正忙时会明确失败并提示分段生成，不把未完成音频作为成功结果。

本机配音使用独立零积分价格，保留任务和零金额授权记录，不写预占或扣费流水。免费例外仅适用于 `SPEECH/openai-speech` 的明确回环地址，其他媒体与云端价格规则保留。生成前的用户确认仍然适用。

## 部署与校验

```powershell
.venv\Scripts\python.exe -m venv data\runtime\speech-venv
data\runtime\speech-venv\Scripts\python.exe -m pip install torch==2.8.0 torchaudio==2.8.0 --index-url https://download.pytorch.org/whl/cu128
data\runtime\speech-venv\Scripts\python.exe -m pip install -r integrations\speech\requirements.txt
.venv\Scripts\python.exe integrations\speech\download_model.py
```

下载脚本从官方 Qwen 的 Hugging Face 固定版本取得 LFS 大小和 SHA256；默认从 Qwen 的 ModelScope 镜像下载相同文件，逐片检查长度／范围并最终核对完整 SHA256。`--source huggingface` 可改回原站。部署记录保存在模型目录的 `deployment-manifest.json`；模型与环境都不入 Git。

服务生成时强制离线加载，不发送口播文案到云端。首次模型文件下载需要联网，模型下载和本机生成是不同阶段。

实际 CUDA 生成验证成功后，可通过 `configure_vimix.py` 登记到 Vimix。`--local-bootstrap` 使用仓库已有本机数据库部署配置，仅允许 local 环境与回环数据库，只登记固定的本机供应商、配音模型及零价格，记录 `LOCAL_SPEECH_DEPLOY` 审计；不改变管理员、用户、登录会话或其他模型。Web 管理接口模式则使用 `VIMIX_ADMIN_USERNAME`／`VIMIX_ADMIN_PASSWORD`，必须显式提供密码，脚本不再内置管理员密码。

登记会修改本机配置，必须显式添加 `--run`。`--select-demo` 还会改变验收账号的语音偏好，未指定时保留原偏好。账号从验收环境变量或本机开发 seed 读取，不在脚本复制密码。

```powershell
.venv\Scripts\python.exe integrations\speech\configure_vimix.py --help
.venv\Scripts\python.exe integrations\speech\configure_vimix.py --run --local-bootstrap
.venv\Scripts\python.exe scripts\manage.py check integrations
```

自动 `check integrations` 只运行离线替身测试，不下载模型、不生成配音、不执行上述登记，也不证明 CUDA 已可用。下载、实际生成验证、登记配置与自动回归应分别记录结果。

## 日志与诊断

- 常驻服务日志：`logs/speech-console.log`。
- 最近失败的模型进程日志：`data/temporary/local-speech/last-worker-error.log`。
- 实际 CUDA 生成证明：`data/temporary/local-speech-gpu-proof.json`。
- `GET /health` 只检查服务和模型部署配置，不触发 GPU 推理；实际可用性以成功生成的音频及 CUDA 证明为准。
- 本机 GPU 显存不足时明确报错，不自动退回 CPU。`--precision nf4` 是可选的显存压缩方式，需要 bitsandbytes；只有经过实际验证后才应切换。

## 来源与许可

- [Qwen3-TTS 官方仓库](https://github.com/QwenLM/Qwen3-TTS) 与[模型卡](https://huggingface.co/Qwen/Qwen3-TTS-12Hz-1.7B-CustomVoice)，Apache-2.0。
- [PyTorch 官方历史版本安装命令](https://pytorch.org/get-started/previous-versions/)。
- [faster-whisper 官方安装说明](https://github.com/SYSTRAN/faster-whisper)，MIT。
