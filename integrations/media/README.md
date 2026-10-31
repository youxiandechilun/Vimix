# 媒体直连与下载

启用物理出口时，后端图片/视频请求与 agent-host 的模型请求都绑定指定网卡，绕过代理变量及系统虚拟 DNS。仅清除 `HTTPS_PROXY` 不足以绕过 Windows TUN。

`scripts/manage.py` 可读取本机忽略目录下的 `data/runtime/media-direct.json`，仅向 backend、host 注入配置：

```json
{
  "bindAddress": "本机物理网卡IPv4",
  "hostsFile": "真实域名到IPv4映射JSON的绝对路径",
  "dnsServer": "物理网络DNS的IPv4",
  "tlsMaxVersion": "TLSv1.2"
}
```

`hostsFile` 形式为 `{"api.example.com":"真实IPv4","cdn.example.com":"真实IPv4"}`，必须包含 API 和结果 CDN。地址变化时更新本机映射。agent-host 缺少映射会明确失败；后端可使用指定 DNS 查询，拒绝 TUN 的 `198.18/15` 虚拟地址。不设置直连文件时保留既有网络行为。网卡地址改变后需要更新本机配置并重启两个服务。

对应环境变量为 `VIMIX_MEDIA_DIRECT_BIND`、`VIMIX_MEDIA_DIRECT_HOSTS_FILE`、`VIMIX_MEDIA_DIRECT_DNS`、`VIMIX_MEDIA_DIRECT_TLS_MAX`。TLS 1.2 兼容选项不关闭证书校验，也不修改系统设置。Windows 启动 backend、host 时，脚本通过 `Get-NetIPAddress` 按 `bindAddress` 查询当前网卡编号，注入 `VIMIX_MEDIA_NATIVE_SCRIPT` 和 `VIMIX_MEDIA_DIRECT_INTERFACE_INDEX`；系统重启或网络配置变化造成旧 `interfaceIndex` 失效时无需手改示例编号，也不会改写本机配置文件。绑定 IP 不存在、对应多个网卡或查询失败时明确中止该服务启动，不回退到代理出口；仅启动前端等无关服务时不执行网卡查询。非 Windows 保留读取配置编号的行为。Windows 使用 `IP_UNICAST_IF` 同时指定网卡编号和源地址，Java、Node 与分段下载统一使用只依赖 Python 标准库的传输。未启用原生传输时保留 curl 路径。

URL 和鉴权头经标准输入传入，生成正文仅存短期临时文件，不出现在进程命令行。原生上传先处理 HTTP 100 Continue，再分块写入完整正文；由 TCP sendall 提供背压，不再每8 KiB固定暂停20毫秒，避免大图每 MiB额外等待约2.56秒。原始流式响应保持顺序透传，截断响应会失败。agent-host 透传真实响应流、错误和 usage，不拼造流式回复。没有 POST 自动重试。

连接和 TLS 握手失败时，在尚未发送任何 HTTP 字节的阶段允许一次备用协商（默认 TLS 失败后使用 TLS 1.2）。两次握手均失败会明确标记 `REQUEST_NOT_SENT`，不当作已经提交的未知生成；请求头一旦开始发送，就不走这个重试或免除判定。模型生成等待使用调用方的整体时限，不能把连接时限套到生成等待上。

原生失败诊断的 `attempts` 是发送 HTTP 之前的连接/握手次数，不是 POST 发送次数。`attempts=2` 且 `uploadedBytes>0` 表示第一条连接未发 HTTP、第二条连接开始上传；随后 `response-headers/remote-closed` 仍只有一次 POST，结果与费用须按未知处理。是否重新发起模型请求由 SDK 有界策略决定，每次真实 HTTP 请求独立授权计量，传输层不隐藏重放。

大于 1 MiB 的不透明 PNG 参考图在传输副本中编码为 JPEG；视频 JSON 的 base64 输入阈值为 256 KiB。编码保持原始像素尺寸、内容和比例，保留原素材，透明图不转换。生成分辨率仍由协议指定，编码压缩不改变成片规格。

`direct_download.py` 只负责 GET 文件下载。先验证 `Content-Range`，支持 Range 的文件按 64 KiB 字节段并发下载，检查每段位置及总长度。中断后保留经过校验的断点；成功后按序装配。普通响应、错误和重定向交回原下载层处理。上层继续执行大小、期限、协议和跨域鉴权限制。它不提交图片/视频生成请求，也不会用重新生成解决下载失败。

GET 范围请求未取得响应字节时，在原出口和证书校验下可用 TLS 1.2 重试同一范围，仍受整体下载时限约束。YuanAI 原任务已完成且提供独立结果地址时，鉴权 `/content` 入口失败可按受控条件回退到该结果地址；跨域不携带模型密钥。状态投影区分上游生成与本机文件取回，核实期限结束后可从原任务免费找回结果，不能通过再次生成替代下载。

后端配置 `VIMIX_MEDIA_RANGE_SCRIPT`、`VIMIX_PYTHON` 和 `VIMIX_MEDIA_DOWNLOAD_CACHE` 启用断点下载；本机启动脚本会设置这些路径。文件已找回并不等于内容合格：续跑会为未完成或不确定的内容验收建立新授权，不重复收取已交付视频的生成费；已通过的片段不重复验收。明确判定需返工的片段仍暂停，不能用文件复用跳过验收。

本地无外部费用的完整 Python 回归（从仓库根目录执行）：

```powershell
.venv/Scripts/python.exe scripts/manage.py check integrations
# 仅媒体目录：
.venv/Scripts/python.exe -m unittest discover -s integrations/media -p "test_*.py"
# backend: MediaDirectNetworkTest、MediaUploadImageTest、GenerationResumeMysqlTest、GenerationLateRecoveryMysqlTest
# agent-host: npm run check、npm run build、npm test
```

MySQL 测试使用随机命名的独立测试库，不清理业务数据库。诊断时区分生成受理、任务完成、文件下载、内容验收四个状态：只有原任务的实际文件到达并通过验收，才推进后续镜头。
