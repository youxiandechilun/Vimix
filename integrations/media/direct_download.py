"""物理网卡直连的有界断点下载。仅GET；逐段验证Content-Range，失败保留断点，不调用生成接口。"""
from __future__ import annotations
import concurrent.futures
import importlib.util
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import threading
import time


MAX_DOWNLOAD_BYTES = 1024 * 1024 * 1024
CHUNK_BYTES = 64 * 1024
MAX_DOWNLOAD_WORKERS = 32


def _download_segments(segment, count: int, stopped: threading.Event) -> None:
    """Keep only the active window queued; a failed range stops scheduling more work."""
    indexes = iter(range(count))
    workers = min(MAX_DOWNLOAD_WORKERS, count)
    with concurrent.futures.ThreadPoolExecutor(max_workers=workers) as pool:
        pending = {pool.submit(segment, next(indexes)) for _ in range(workers)}
        try:
            while pending:
                done, pending = concurrent.futures.wait(pending, return_when=concurrent.futures.FIRST_COMPLETED)
                for future in done:
                    if not future.result():
                        raise OSError('直连下载尚未完成，已保留校验过的字节段')
                for _ in done:
                    index = next(indexes, None)
                    if index is not None:
                        pending.add(pool.submit(segment, index))
        finally:
            stopped.set()
            for future in pending:
                future.cancel()


def retrieve(spec: dict) -> None:
    started=time.monotonic();deadline=started+max(1,float(spec['timeoutSec']))
    result=Path(spec['output']);headers=Path(spec['headers']);cache=Path(spec['cache'])
    curl=spec.get('curl','curl.exe' if os.name=='nt' else 'curl')
    # 令牌与签名URL只经stdin传入curl，不放到进程参数或诊断输出。
    def quoted(value):return '"'+str(value).replace('\\','\\\\').replace('"','\\"').replace('\r','').replace('\n','')+'"'
    config='url = '+quoted(spec['url'])+'\n'+''.join('header = '+quoted(k+': '+v)+'\n' for k,vs in spec['requestHeaders'].items() if k.lower()!='range' for v in vs)
    base=[curl,'--config','-','--noproxy','*','--interface',spec['bind'],'--resolve',spec['resolve'],'--http1.1','--connect-timeout','5','--max-filesize',str(MAX_DOWNLOAD_BYTES),'--silent','--show-error']
    if spec.get('tlsMax')=='TLSv1.2':base+=['--tlsv1.2','--tls-max','1.2']
    native=None
    if spec.get('nativeScript'):
        module=importlib.util.spec_from_file_location('vimix_direct_request',spec['nativeScript'])
        native=importlib.util.module_from_spec(module);module.loader.exec_module(native)
    compatible_tls=threading.Event()
    def transfer(begin,end,target,head,seconds,etag=None):
        if native:
            values={k:vs for k,vs in spec['requestHeaders'].items() if k.lower() not in ('range','if-range')}
            values['Range']=[f'bytes={begin}-{end}']
            if etag:values['If-Range']=[etag]
            # 只对同一范围的GET进行TLS兼容重试；不改出口、不关闭证书校验，也不重交生成。
            transfer_deadline=min(deadline,time.monotonic()+seconds)
            tls12=spec.get('tlsMax')=='TLSv1.2' or compatible_tls.is_set()
            target.unlink(missing_ok=True);head.unlink(missing_ok=True)
            request=dict(spec,method='GET',bodyFile=None,requestHeaders=values,output=str(target),headers=str(head),
                         tlsMax='TLSv1.2' if tls12 else spec.get('tlsMax',''),
                         timeoutSec=max(.1,min(transfer_deadline-time.monotonic(),8 if not tls12 else seconds)),connectTimeoutSec=5,stream=False)
            try:native.exchange(request);code=0
            except (OSError,TimeoutError):
                code=28
                # 有有效响应字节时交给下方Content-Range校验，保留已取得的分段；无字节时尝试TLS1.2。
                if not tls12 and (not target.exists() or target.stat().st_size==0) and transfer_deadline>time.monotonic():
                    compatible_tls.set();target.unlink(missing_ok=True);head.unlink(missing_ok=True)
                    request.update(tlsMax='TLSv1.2',timeoutSec=max(.1,transfer_deadline-time.monotonic()))
                    try:native.exchange(request);code=0
                    except (OSError,TimeoutError):code=28
        else:
            command=base+['--max-time',str(max(1,min(seconds,deadline-time.monotonic()))),'--range',f'{begin}-{end}','--dump-header',str(head),'--output',str(target)]
            if etag:command+=['--header','If-Range: '+etag]
            p=subprocess.run(command,input=config,text=True,encoding='utf-8',capture_output=True);code=p.returncode
        raw=head.read_text(encoding='iso-8859-1') if head.exists() else ''
        blocks=re.split(r'(?m)(?=^HTTP/)',raw);last=next((b for b in reversed(blocks) if b.startswith('HTTP/')),'')
        match=re.match(r'HTTP/\S+\s+(\d+)',last);status=int(match[1]) if match else 0
        fields={k.lower():v.strip() for k,v in re.findall(r'(?m)^([^:\r\n]+):\s*([^\r\n]*)',last)}
        return code,status,fields,last
    probe=result.with_suffix('.probe');probe_header=headers.with_suffix('.probe')
    response=None
    for _ in range(4):
        response=transfer(0,0,probe,probe_header,15)
        if response[1]:break
        if time.monotonic()>=deadline:raise OSError('直连下载连接尚未完成')
    code,status,fields,raw=response
    match=re.fullmatch(r'bytes 0-0/(\d+)',fields.get('content-range',''))
    if not (status==206 and match):
        if code==0 and status and status!=206:
            os.replace(probe,result);headers.write_text(raw,encoding='iso-8859-1');return
        raise OSError('直连下载未取得完整响应')
    total=int(match[1]);etag=fields.get('etag','')
    if not 0<total<=MAX_DOWNLOAD_BYTES:raise OSError('下载大小超出限制')
    digest=hashlib.sha256((spec['url']+'\n'+etag+'\n'+str(total)).encode()).hexdigest()
    folder=cache/digest;folder.mkdir(parents=True,exist_ok=True)
    block=CHUNK_BYTES;count=(total+block-1)//block
    stopped=threading.Event()
    def segment(i):
        begin=i*block;end=min(total,begin+block)-1;wanted=end-begin+1;file=folder/f'{i:06d}.part'
        if file.exists() and file.stat().st_size>wanted:raise OSError('断点大小不合法')
        while not stopped.is_set() and time.monotonic()<deadline:
            have=file.stat().st_size if file.exists() else 0
            if have==wanted:return True
            at=begin+have;temporary=folder/f'{i:06d}.new';head=folder/f'{i:06d}.headers'
            code,status,values,_=transfer(at,end,temporary,head,18,etag)
            received=temporary.stat().st_size if temporary.exists() else 0
            expected=f'bytes {at}-{end}/{total}'
            if status==206 and values.get('content-range')==expected and 0<received<=wanted-have:
                with temporary.open('rb') as source, file.open('ab') as stream:
                    shutil.copyfileobj(source,stream,CHUNK_BYTES)
            temporary.unlink(missing_ok=True)
            if status in (401,403,404,416):return False
            if status==200:raise OSError('下载期间原文件或Range支持发生变化，停止拼接')
            if not received or status!=206:
                stopped.wait(max(0,min(1 if status==429 else .2,deadline-time.monotonic())))
        return False
    _download_segments(segment,count,stopped)
    with result.open('wb') as stream:
        for i in range(count):
            file=folder/f'{i:06d}.part';expected=min(block,total-i*block)
            if file.stat().st_size!=expected:raise OSError('字节段不完整')
            with file.open('rb') as source:
                shutil.copyfileobj(source,stream,CHUNK_BYTES)
    keep={k:v for k,v in fields.items() if k not in ('content-range','content-length','transfer-encoding')}
    keep['content-length']=str(total)
    headers.write_text('HTTP/1.1 200 OK\r\n'+''.join(k+': '+v+'\r\n' for k,v in keep.items())+'\r\n',encoding='iso-8859-1')
    print(json.dumps({'http':200,'bytes':total,'rangeChunks':count,'bind':spec['bind'],'elapsedSec':round(time.monotonic()-started,2)}),flush=True)


if __name__=='__main__':
    try:retrieve(json.load(sys.stdin))
    except Exception as error:
        print(type(error).__name__+': '+str(error)[:150],file=sys.stderr);raise SystemExit(1)
