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

# Small JSON requests do not need an interim-response handshake. Keep it for
# substantial uploads so a server can reject them before any body is sent.
EXPECT_CONTINUE_MIN_BYTES=1024*1024


class PreRequestConnectionError(OSError):
    """两次连接/握手均失败；HTTP请求头及正文从未发送。"""


class RequiredImagePromptNotSent(OSError):
    """The possible upload prefix does not contain any byte of the required edit prompt."""


FAILURE_PHASES=frozenset(('setup','socket','bind','connect','tls','send-headers','expect-continue',
                         'send-body','response-headers','response-body','output'))
FAILURE_KINDS=frozenset(('timeout','connection-reset','connection-refused','broken-pipe','tls-certificate',
                        'tls','remote-closed','http-protocol','socket','unknown'))


def _failure_kind(error):
    # Never include the exception message: it may contain a host, URL or other request details.
    if isinstance(error,TimeoutError):return 'timeout'
    if isinstance(error,http.client.RemoteDisconnected):return 'remote-closed'
    if isinstance(error,ConnectionResetError):return 'connection-reset'
    if isinstance(error,ConnectionRefusedError):return 'connection-refused'
    if isinstance(error,BrokenPipeError):return 'broken-pipe'
    if isinstance(error,ssl.SSLCertVerificationError):return 'tls-certificate'
    if isinstance(error,ssl.SSLError):return 'tls'
    if isinstance(error,http.client.HTTPException):return 'http-protocol'
    if isinstance(error,OSError):return 'socket'
    return 'unknown'


def failure_diagnostic(error):
    """Only fixed categories and bounded numeric facts cross stderr, never exception messages."""
    saved=getattr(error,'_vimix_transport_diagnostic',{})
    phase=saved.get('phase','setup');kind=saved.get('kind',_failure_kind(error))
    result=dict(phase=phase if phase in FAILURE_PHASES else 'setup',
                kind=kind if kind in FAILURE_KINDS else 'unknown')
    for key in ('attempts','elapsedMs','uploadedBytes','offeredBytes','requestBodyBytes','receivedBytes'):
        value=saved.get(key,0)
        result[key]=value if type(value) is int and 0<=value<=2**53-1 else 0
    return result


def exchange(spec):
    started=time.monotonic()
    state=dict(phase='setup',attempts=0,uploadedBytes=0,receivedBytes=0)
    try:return _exchange(spec,state)
    except Exception as error:
        state['kind']=getattr(error,'_vimix_transport_kind',_failure_kind(error))
        state['elapsedMs']=max(0,round((time.monotonic()-started)*1000))
        error._vimix_transport_diagnostic=state
        raise


class _Prefix(io.RawIOBase):
    def __init__(self, prefix, stream): self.prefix=io.BytesIO(prefix);self.stream=stream
    def readable(self): return True
    def readinto(self, buffer):
        data=self.prefix.read(len(buffer)) or self.stream.read1(len(buffer))
        buffer[:len(data)]=data;return len(data)
    def close(self): self.stream.close();super().close()


def _exchange(spec,state):
    started=time.monotonic();deadline=started+float(spec.get('timeoutSec',180));sent=received=0
    target=urllib.parse.urlsplit(spec['url']);host=target.hostname
    if target.scheme not in ('http','https') or not host or target.username:raise OSError('直连地址无效')
    port=target.port or (443 if target.scheme=='https' else 80)
    address=spec['resolve'].rsplit(':',1)[1]
    if address.startswith(('198.18.','198.19.')):raise OSError('拒绝虚拟DNS地址')
    body=Path(spec['bodyFile']) if spec.get('bodyFile') else None
    size=body.stat().st_size if body else 0
    state['requestBodyBytes']=size
    prompt_start=spec.get('requiredImagePromptStart')
    prompt_not_sent_proof=(spec.get('method')=='POST' and not spec.get('stream')
                           and spec.get('requestBodyBytes')==size
                           and type(prompt_start) is int and 0<prompt_start<size)
    def remaining(limit=600):
        left=deadline-time.monotonic()
        if left<=0:raise TimeoutError('物理网卡请求达到整体时限')
        return min(limit,left)
    sock=None;response=None;output=None
    try:
        # 仅连接/握手可重试。循环之后才发送第一个HTTP字节，禁止以此重发POST。
        for attempt in range(2):
            try:
                state.update(phase='socket',attempts=attempt+1)
                sock=socket.socket(socket.AF_INET,socket.SOCK_STREAM)
                if os.name=='nt':
                    index=int(spec.get('interfaceIndex',0))
                    if index<=0:raise OSError('Windows直连缺少明确网卡编号')
                    sock.setsockopt(socket.IPPROTO_IP,31,socket.htonl(index))  # IP_UNICAST_IF
                sock.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
                sock.setsockopt(socket.SOL_SOCKET,socket.SO_SNDBUF,16384)
                state['phase']='bind';sock.bind((spec['bind'],0))
                state['phase']='connect';sock.settimeout(remaining(float(spec.get('connectTimeoutSec',15))));sock.connect((address,port))
                if target.scheme=='https':
                    state['phase']='tls'
                    context=ssl.create_default_context()
                    if spec.get('tlsMax')=='TLSv1.2' or attempt:
                        context.minimum_version=context.maximum_version=ssl.TLSVersion.TLSv1_2
                    sock=context.wrap_socket(sock,server_hostname=host)
                break
            except OSError as error:
                if sock:sock.close()
                sock=None
                if attempt:
                    failure=PreRequestConnectionError(type(error).__name__)
                    failure._vimix_transport_kind=_failure_kind(error)
                    raise failure from None
        headers={k:v for k,vs in spec.get('requestHeaders',{}).items() for v in vs if k.lower() not in ('host','connection','content-length','expect')}
        headers.update(Host=host+((':'+str(port)) if port not in (80,443) else ''),Connection='close')
        expect_continue=size>=EXPECT_CONTINUE_MIN_BYTES
        if size:
            headers['Content-Length']=str(size)
            if expect_continue:headers['Expect']='100-continue'
        elif spec.get('method','GET')=='POST':headers['Content-Length']='0'
        if any('\r' in str(v) or '\n' in str(v) or '\r' in k or '\n' in k for k,v in headers.items()):raise OSError('请求头无效')
        path=target.path or '/'
        if target.query:path+='?'+target.query
        request=(spec.get('method','GET')+' '+path+' HTTP/1.1\r\n'+''.join(k+': '+str(v)+'\r\n' for k,v in headers.items())+'\r\n').encode('iso-8859-1')
        state['phase']='send-headers';sock.settimeout(remaining());sock.sendall(request);prefix=b'';early=False
        if expect_continue:
            state['phase']='expect-continue'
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
        if size and not early:
            state['phase']='send-body'
            with body.open('rb') as stream:
                while data:=stream.read(8192):
                    # sendall already applies TCP backpressure. Sleeping for every 8 KiB
                    # imposed an extra ~2.56 seconds per MiB on every model/image upload.
                    sock.settimeout(remaining())
                    # sendall may fail after part or all of this chunk entered the socket.
                    # Only the upper bound can prove a mandatory field was never offered.
                    state['offeredBytes']=sent+len(data)
                    try:
                        sock.sendall(data)
                    except (ConnectionResetError,BrokenPipeError,TimeoutError) as error:
                        if prompt_not_sent_proof and state['offeredBytes']<=prompt_start:
                            failure=RequiredImagePromptNotSent()
                            failure._vimix_transport_kind=_failure_kind(error)
                            raise failure from None
                        raise
                    sent+=len(data)
                    state['uploadedBytes']=sent
        state['phase']='response-headers'
        if early:
            class Replay:
                def makefile(self,*_):return io.BufferedReader(_Prefix(prefix,sock.makefile('rb')))
            response=http.client.HTTPResponse(Replay())
        else:response=http.client.HTTPResponse(sock)
        sock.settimeout(remaining());response.begin()
        raw='HTTP/1.1 '+str(response.status)+' '+response.reason+'\r\n'+''.join(k+': '+v+'\r\n' for k,v in response.getheaders() if k.lower() not in ('transfer-encoding','connection'))+'\r\n'
        state['phase']='output'
        if spec.get('stream'):
            output=sys.stdout.buffer;output.write(raw.encode('iso-8859-1'));output.flush()
        else:
            Path(spec['headers']).write_text(raw,encoding='iso-8859-1');output=Path(spec['output']).open('wb')
        while True:
            state['phase']='response-body'
            sock.settimeout(remaining());data=response.read1(8192)
            if not data:break
            received+=len(data)
            state['receivedBytes']=received
            if received>1024*1024*1024:raise OSError('响应超过大小上限')
            state['phase']='output';output.write(data)
            if spec.get('stream'):output.flush()
        state['phase']='response-body'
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
        print('VIMIX_NATIVE_FAILURE '+json.dumps(failure_diagnostic(error),separators=(',',':')),file=sys.stderr,flush=True)
        raise SystemExit(72 if isinstance(error,PreRequestConnectionError)
                         else 73 if isinstance(error,RequiredImagePromptNotSent) else 1)
