"""指定物理网卡的标准库HTTP传输。密钥只经stdin传入；保持TLS校验，不重试POST。"""
from __future__ import annotations
import http.client
import io
import json
import os
from pathlib import Path
import socket
import ssl
import sys
import time
import urllib.parse


class PreRequestConnectionError(OSError):
    """两次连接/握手均失败；HTTP请求头及正文从未发送。"""


class _Prefix(io.RawIOBase):
    def __init__(self, prefix, stream): self.prefix=io.BytesIO(prefix);self.stream=stream
    def readable(self): return True
    def readinto(self, buffer):
        data=self.prefix.read(len(buffer)) or self.stream.read1(len(buffer))
        buffer[:len(data)]=data;return len(data)
    def close(self): self.stream.close();super().close()


def exchange(spec):
    started=time.monotonic();deadline=started+float(spec.get('timeoutSec',180));sent=received=0
    target=urllib.parse.urlsplit(spec['url']);host=target.hostname
    if target.scheme not in ('http','https') or not host or target.username:raise OSError('直连地址无效')
    port=target.port or (443 if target.scheme=='https' else 80)
    address=spec['resolve'].rsplit(':',1)[1]
    if address.startswith(('198.18.','198.19.')):raise OSError('拒绝虚拟DNS地址')
    body=Path(spec['bodyFile']) if spec.get('bodyFile') else None
    size=body.stat().st_size if body else 0
    def remaining(limit=600):
        left=deadline-time.monotonic()
        if left<=0:raise TimeoutError('物理网卡请求达到整体时限')
        return min(limit,left)
    sock=None;response=None;output=None
    try:
        # 仅连接/握手可重试。循环之后才发送第一个HTTP字节，禁止以此重发POST。
        for attempt in range(2):
            try:
                sock=socket.socket(socket.AF_INET,socket.SOCK_STREAM)
                if os.name=='nt':
                    index=int(spec.get('interfaceIndex',0))
                    if index<=0:raise OSError('Windows直连缺少明确网卡编号')
                    sock.setsockopt(socket.IPPROTO_IP,31,socket.htonl(index))  # IP_UNICAST_IF
                sock.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
                sock.setsockopt(socket.SOL_SOCKET,socket.SO_SNDBUF,16384)
                sock.bind((spec['bind'],0));sock.settimeout(remaining(float(spec.get('connectTimeoutSec',15))));sock.connect((address,port))
                if target.scheme=='https':
                    context=ssl.create_default_context()
                    if spec.get('tlsMax')=='TLSv1.2' or attempt:
                        context.minimum_version=context.maximum_version=ssl.TLSVersion.TLSv1_2
                    sock=context.wrap_socket(sock,server_hostname=host)
                break
            except OSError as error:
                if sock:sock.close()
                sock=None
                if attempt:raise PreRequestConnectionError(type(error).__name__) from None
        headers={k:v for k,vs in spec.get('requestHeaders',{}).items() for v in vs if k.lower() not in ('host','connection','content-length','expect')}
        headers.update(Host=host+((':'+str(port)) if port not in (80,443) else ''),Connection='close')
        if size:headers.update({'Content-Length':str(size),'Expect':'100-continue'})
        elif spec.get('method','GET')=='POST':headers['Content-Length']='0'
        if any('\r' in str(v) or '\n' in str(v) or '\r' in k or '\n' in k for k,v in headers.items()):raise OSError('请求头无效')
        path=target.path or '/'
        if target.query:path+='?'+target.query
        request=(spec.get('method','GET')+' '+path+' HTTP/1.1\r\n'+''.join(k+': '+str(v)+'\r\n' for k,v in headers.items())+'\r\n').encode('iso-8859-1')
        sock.settimeout(remaining());sock.sendall(request);prefix=b'';early=False
        if size:
            sock.settimeout(remaining(3))
            try:
                while not prefix.endswith(b'\r\n\r\n'):
                    bit=sock.recv(1)
                    if not bit:raise OSError('上游在上传前关闭连接')
                    prefix+=bit
                    if len(prefix)>65536:raise OSError('响应头过长')
            except TimeoutError:
                if prefix:raise
            if prefix:
                status=int(prefix.split(b' ',2)[1]);early=status>=200
                if not early:prefix=b''
            if not early:
                with body.open('rb') as stream:
                    while data:=stream.read(8192):
                        sock.settimeout(remaining());sock.sendall(data);sent+=len(data);time.sleep(.02)
        if early:
            class Replay:
                def makefile(self,*_):return io.BufferedReader(_Prefix(prefix,sock.makefile('rb')))
            response=http.client.HTTPResponse(Replay())
        else:response=http.client.HTTPResponse(sock)
        sock.settimeout(remaining());response.begin()
        raw='HTTP/1.1 '+str(response.status)+' '+response.reason+'\r\n'+''.join(k+': '+v+'\r\n' for k,v in response.getheaders() if k.lower() not in ('transfer-encoding','connection'))+'\r\n'
        if spec.get('stream'):
            output=sys.stdout.buffer;output.write(raw.encode('iso-8859-1'));output.flush()
        else:
            Path(spec['headers']).write_text(raw,encoding='iso-8859-1');output=Path(spec['output']).open('wb')
        while True:
            sock.settimeout(remaining());data=response.read1(8192)
            if not data:break
            received+=len(data)
            if received>1024*1024*1024:raise OSError('响应超过大小上限')
            output.write(data)
            if spec.get('stream'):output.flush()
        if response.length not in (None,0):raise OSError('HTTP响应正文不完整')
        return dict(http=response.status,bytes=received,uploaded=sent,bind=spec['bind'],interfaceIndex=spec.get('interfaceIndex'),elapsedSec=round(time.monotonic()-started,3))
    finally:
        if output and not spec.get('stream'):output.close()
        if response:response.close()
        if sock:sock.close()


if __name__=='__main__':
    try:
        spec=json.loads(sys.stdin.buffer.read().decode('utf-8'));result=exchange(spec)
        if not spec.get('stream'):print(json.dumps(result),flush=True)
    except Exception as error:
        print('native request failed '+type(error).__name__,file=sys.stderr)
        raise SystemExit(72 if isinstance(error,PreRequestConnectionError) else 1)
