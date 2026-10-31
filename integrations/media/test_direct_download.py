"""本地真实 HTTP 验证；不连接上游，不调用任何生成接口。"""
import importlib.util
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import re
import tempfile
import threading
import unittest

module_spec = importlib.util.spec_from_file_location('direct_download', Path(__file__).with_name('direct_download.py'))
module = importlib.util.module_from_spec(module_spec)
module_spec.loader.exec_module(module)
CONTENT = bytes(range(256)) * 1050


class DirectDownloadTest(unittest.TestCase):
    def test_failed_download_does_not_queue_every_range_of_a_large_file(self):
        calls = []
        stopped = threading.Event()

        def segment(index):
            calls.append(index)
            return False

        with self.assertRaises(OSError):
            module._download_segments(segment, module.MAX_DOWNLOAD_BYTES // module.CHUNK_BYTES, stopped)
        self.assertLessEqual(len(calls), module.MAX_DOWNLOAD_WORKERS)
        self.assertTrue(stopped.is_set())

    def test_segment_failure_signals_active_workers_and_preserves_original_error(self):
        stopped = threading.Event()
        active = threading.Event()

        def segment(index):
            if index == 0:
                if not active.wait(2):
                    raise AssertionError('second worker did not start')
                raise ValueError('invalid range')
            active.set()
            return stopped.wait(2)

        with self.assertRaisesRegex(ValueError, 'invalid range'):
            module._download_segments(segment, 2, stopped)

    def test_successful_scheduler_downloads_each_range_once(self):
        calls = []
        stopped = threading.Event()

        def segment(index):
            calls.append(index)
            return True

        module._download_segments(segment, 101, stopped)
        self.assertEqual(list(range(101)), sorted(calls))

    def test_native_get_retries_same_range_with_tls12_after_network_failure(self):
        with tempfile.TemporaryDirectory() as folder:
            root=Path(folder); native=root/'native.py'; calls=root/'calls.jsonl'
            native.write_text('''import json,re,threading
from pathlib import Path
lock=threading.Lock()
def exchange(spec):
    with lock:
        with Path(spec['trace']).open('a') as stream:stream.write(json.dumps({'method':spec['method'],'range':spec['requestHeaders']['Range'][0],'tls':spec.get('tlsMax',''),'auth':spec['requestHeaders'].get('Authorization')})+'\\n')
    if spec.get('tlsMax')!='TLSv1.2':raise TimeoutError('response stalled')
    start,end=map(int,re.fullmatch(r'bytes=(\\d+)-(\\d+)',spec['requestHeaders']['Range'][0]).groups())
    data=b'abc'[start:end+1]
    Path(spec['output']).write_bytes(data)
    Path(spec['headers']).write_text(f'HTTP/1.1 206 Partial Content\\r\\nContent-Range: bytes {start}-{end}/3\\r\\nContent-Length: {len(data)}\\r\\nETag: "fixture"\\r\\n\\r\\n')
''',encoding='utf-8')
            spec=dict(url='https://download.test/original-result',requestHeaders={'Authorization':['Bearer fixture']},
                      bind='127.0.0.1',resolve='download.test:443:127.0.0.1',output=str(root/'out'),headers=str(root/'headers'),
                      cache=str(root/'cache'),timeoutSec=10,nativeScript=str(native),trace=str(calls),interfaceIndex=1)
            module.retrieve(spec)
            self.assertEqual(b'abc',(root/'out').read_bytes())
            requests=[json.loads(line) for line in calls.read_text().splitlines()]
            self.assertEqual(['','TLSv1.2'],[item['tls'] for item in requests[:2]])
            self.assertEqual(requests[0]['range'],requests[1]['range'])
            self.assertTrue(all(item['method']=='GET' and item['auth']==['Bearer fixture'] for item in requests))
            self.assertTrue(all(item['tls']=='TLSv1.2' for item in requests[2:]))

    def perform(self, mode, native=False):
        requests = []
        interrupted = set()
        class Handler(BaseHTTPRequestHandler):
            protocol_version = 'HTTP/1.1'
            def log_message(self, *args): pass
            def do_GET(self):
                requests.append((self.command, self.headers.get('Range'), self.headers.get('Authorization')))
                if mode == 'error':
                    body = b'{"error":"upstream"}'
                    self.send_response(502); self.send_header('Content-Length', str(len(body))); self.end_headers(); self.wfile.write(body); return
                begin, end = map(int, re.fullmatch(r'bytes=(\d+)-(\d+)', self.headers['Range']).groups())
                body = CONTENT[begin:end + 1]
                self.send_response(206)
                self.send_header('Content-Range', f'bytes {begin + (1 if mode == "bad-range" else 0)}-{end}/{len(CONTENT)}')
                self.send_header('Content-Length', str(len(body))); self.send_header('ETag', '"v1"'); self.end_headers()
                if mode == 'interrupt' and end > begin and begin not in interrupted:
                    interrupted.add(begin); self.wfile.write(body[:10000]); self.wfile.flush(); self.close_connection = True
                else: self.wfile.write(body)
        server = ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        thread = threading.Thread(target=server.serve_forever, daemon=True); thread.start()
        try:
            with tempfile.TemporaryDirectory() as folder:
                root = Path(folder); port = server.server_port
                spec = dict(url=f'http://download.test:{port}/original-video', requestHeaders={'Authorization': ['Bearer private-test']},
                            bind='127.0.0.1', resolve=f'download.test:{port}:127.0.0.1', output=str(root/'out'),
                            headers=str(root/'headers'), cache=str(root/'cache'), timeoutSec=10)
                if native:spec.update(nativeScript=str(Path(__file__).with_name('direct_request.py')),interfaceIndex=1)
                if mode == 'bad-range':
                    with self.assertRaises(OSError): module.retrieve(spec)
                    self.assertFalse((root/'out').exists())
                else:
                    module.retrieve(spec)
                    self.assertEqual(b'{"error":"upstream"}' if mode == 'error' else CONTENT, (root/'out').read_bytes())
                    self.assertIn('502' if mode == 'error' else '200', (root/'headers').read_text())
                    if mode == 'interrupt':
                        self.assertTrue(any(value[1].startswith('bytes=10000-') for value in requests))
                    if mode == 'normal':
                        previous = len(requests); module.retrieve(spec)
                        self.assertEqual(1, len(requests)-previous, '完成缓存仅查询一次元数据，不重新下载')
                self.assertTrue(all(method=='GET' and auth=='Bearer private-test' for method, _, auth in requests))
        finally:
            server.shutdown(); server.server_close(); thread.join()

    def test_parallel_assembly_and_cache(self): self.perform('normal')
    def test_interrupted_chunks_resume_verified_prefix(self): self.perform('interrupt')
    def test_bad_content_range_is_rejected(self): self.perform('bad-range')
    def test_upstream_error_is_preserved_without_regeneration(self): self.perform('error')
    def test_native_interface_transport_assembles_ranges(self):self.perform('normal',True)
    def test_native_interface_transport_resumes_partial_ranges(self):self.perform('interrupt',True)


if __name__ == '__main__': unittest.main()
