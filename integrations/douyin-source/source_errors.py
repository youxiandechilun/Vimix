"""数据源适配与下载共用的受控错误，不包含原始请求地址或凭据。"""

from dataclasses import dataclass


@dataclass
class SourceError(Exception):
    code: str
    message: str
    retryable: bool = False
    verification_url: str | None = None
