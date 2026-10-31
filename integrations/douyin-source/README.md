# 抖音数据源 sidecar

`source_service.py` 将现有 F2 的解析、分页和媒体下载能力映射为 Vimix 内部接口。当前适配版本记录为 `Johnserf-Seed/f2@f6be8c0ffba9a127075bbeafe4838716650b6325`，不在业务后端重写签名或采集请求。Python 环境应已安装这一版本及其依赖；升级上游时先回归适配和响应边界，不把健康端点成功当成真实采集成功。

从仓库根目录执行，Windows 的 `python` 指 `.venv\Scripts\python.exe`，其他平台使用已安装 F2 依赖的解释器：

```powershell
python integrations/douyin-source/source_service.py --help
python scripts/manage.py start source
python scripts/manage.py status
python scripts/manage.py check source
python scripts/manage.py stop source
```

默认监听 `127.0.0.1:18095`。命令参数支持 `--host`、`--port`、`--data-dir`、`--log-file`；环境变量支持 `VIMIX_SOURCE_PORT`、`VIMIX_DATA_DIR`、`VIMIX_INTERNAL_TOKEN`。保持回环监听，内部令牌与 backend 使用相同配置，避免把采集接口暴露到局域网。临时下载位于 `data/temporary/source-downloads`，运行日志为 `logs/source.log` 与 `logs/source-console.log`。

包括 `/health` 在内的内部请求均需 `X-Internal-Token`。`/parse`、博主资料/作品、视频详情/评论/回复、会话检查和媒体下载由后端调用；启动服务或查询健康状态不会主动同步博主、下载视频或启动模型。会话 Cookie 按连接归属由后端传入，不复制到文档、日志或验收报告。

`check source` 运行本目录 `test_*.py`，使用替身和本机 HTTP 夹具验证解析映射、错误分类、分页、请求长度/帧格式及媒体下载，不访问真实抖音账号，也不创建业务任务。真实同步会联网并受账号、登录状态、限流和平台返回约束，需通过应用正常入口或显式[验收脚本](../../scripts/README.md)执行。

下载失败、来源鉴权失败和模型执行失败是不同状态。诊断只保留受控错误码、类型和必要元数据；保留原业务任务与已收到内容，不通过删除日志收据、伪造 Cookie 或重新提交付费模型来掩盖来源失败。
