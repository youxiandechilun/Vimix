import importlib.util
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest.mock import patch

SCRIPT=Path(__file__).with_name('direct_request.py')
loader=importlib.util.spec_from_file_location('direct_request',SCRIPT)
transport=importlib.util.module_from_spec(loader);loader.loader.exec_module(transport)


class NativeRequestTest(unittest.TestCase):
    def setUp(self):
        self.folder=tempfile.TemporaryDirectory();self.root=Path(self.folder.name);self.release=threading.Event();self.request=None;self.post_requests=[]
        current=self
        class Handler(BaseHTTPRequestHandler):
            protocol_version='HTTP/1.1'
            def log_message(self,*_):pass
            def do_POST(self):
                current.request=self.rfile.read(int(self.headers.get('Content-Length','0')))
                current.post_requests.append(current.request)
                if self.path=='/close-after-upload':self.close_connection=True;return
                if self.path=='/slow-model':time.sleep(21)
                body='{"结果":"已收到"}'.encode();self.send_response(200);self.send_header('Content-Length',str(len(body)));self.end_headers();self.wfile.write(body)
            def do_GET(self):
                self.send_response(200)
                if self.path=='/truncated':
                    self.send_header('Content-Length','100');self.end_headers();self.wfile.write(b'short');self.wfile.flush();self.close_connection=True;return
                self.send_header('Content-Type','text/event-stream');self.end_headers();self.wfile.write(b'data: first\n\n');self.wfile.flush()
                current.release.wait(5);self.wfile.write(b'data: last\n\n');self.wfile.flush();self.close_connection=True
        self.server=ThreadingHTTPServer(('127.0.0.1',0),Handler);self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
    def tearDown(self):
        self.release.set();self.server.shutdown();self.server.server_close();self.thread.join();self.folder.cleanup()
    def spec(self,path='/'):
        port=self.server.server_port
        return dict(url=f'http://native.test:{port}{path}',resolve=f'native.test:{port}:127.0.0.1',bind='127.0.0.1',interfaceIndex=1,
                    requestHeaders={},timeoutSec=10,output=str(self.root/'response'),headers=str(self.root/'headers'))
    def test_upload_is_exact_and_uses_selected_local_interface(self):
        body=('原文'*24000).encode();file=self.root/'request';file.write_bytes(body);spec=self.spec();spec.update(method='POST',bodyFile=str(file))
        result=transport.exchange(spec)
        self.assertEqual(body,self.request);self.assertEqual(len(body),result['uploaded']);self.assertEqual(200,result['http'])
        self.assertEqual('{"结果":"已收到"}',(self.root/'response').read_text(encoding='utf-8'))
    def test_large_image_sized_body_can_finish_within_the_existing_request_deadline(self):
        # A base64 image can make a chat request several MiB. TCP controls upload
        # pressure; the transport must not spend the request deadline pacing it.
        body=(b'{"image":"'+b'A'*(6*1024*1024)+b'"}')
        file=self.root/'large-request';file.write_bytes(body)
        spec=self.spec();spec.update(method='POST',bodyFile=str(file),timeoutSec=10)
        result=transport.exchange(spec)
        self.assertEqual(body,self.request)
        self.assertEqual(len(body),result['uploaded'])
        self.assertEqual(200,result['http'])
    def test_stream_arrives_before_response_finishes(self):
        spec=self.spec();spec['stream']=True
        process=subprocess.Popen([sys.executable,'-I',str(SCRIPT)],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.PIPE)
        process.stdin.write(json.dumps(spec).encode());process.stdin.close()
        try:
            while process.stdout.readline()!=b'\r\n':pass
            self.assertEqual(b'data: first\n',process.stdout.readline());self.release.set()
            self.assertIn(b'data: last',process.stdout.read());self.assertEqual(0,process.wait(10))
        finally:
            self.release.set()
            if process.poll() is None:process.kill();process.wait()
            process.stdout.close();process.stderr.close()
    def test_truncated_response_is_not_reported_as_success(self):
        with self.assertRaises(OSError):transport.exchange(self.spec('/truncated'))
    def test_model_may_wait_longer_than_twenty_seconds(self):
        file=self.root/'request';file.write_bytes(b'{}');spec=self.spec('/slow-model');spec.update(method='POST',bodyFile=str(file),timeoutSec=26)
        result=transport.exchange(spec);self.assertEqual(200,result['http']);self.assertGreaterEqual(result['elapsedSec'],21)
    def test_connection_retry_never_sends_http_bytes(self):
        class Unreachable:
            def setsockopt(self,*_):pass
            def bind(self,*_):pass
            def settimeout(self,*_):pass
            def connect(self,*_):raise ConnectionResetError()
            def close(self):pass
            def sendall(self,*_):raise AssertionError('HTTP must not be sent after a failed connection')
        with patch.object(transport.socket,'socket',side_effect=lambda *_:Unreachable()) as factory:
            with self.assertRaises(transport.PreRequestConnectionError):transport.exchange(self.spec())
            self.assertEqual(2,factory.call_count)
    def test_second_connection_attempt_then_remote_close_still_sends_only_one_post(self):
        # attempts=2 counts pre-HTTP connection setup, not two billable POSTs.
        # The second connection uploads successfully, then loses the response.
        original_socket=transport.socket.socket
        client_attempts=[]
        class FailedConnect:
            def setsockopt(self,*_):pass
            def bind(self,*_):pass
            def settimeout(self,*_):pass
            def connect(self,*_):raise ConnectionResetError()
            def close(self):pass
            def sendall(self,*_):raise AssertionError('First failed connect must not send HTTP')
        def create(*args,**kwargs):
            # Accepted server-side sockets use fileno; count outgoing clients only.
            if 'fileno' not in kwargs:
                client_attempts.append(1)
                if len(client_attempts)==1:return FailedConnect()
            return original_socket(*args,**kwargs)
        body=b'{"prompt":"uploaded-exactly-once"}'
        file=self.root/'request';file.write_bytes(body)
        spec=self.spec('/close-after-upload');spec.update(method='POST',bodyFile=str(file))
        with patch.object(transport.socket,'socket',side_effect=create):
            with self.assertRaises(transport.http.client.RemoteDisconnected) as caught:transport.exchange(spec)
        diagnostic=transport.failure_diagnostic(caught.exception)
        self.assertEqual(2,len(client_attempts))
        self.assertEqual([body],self.post_requests)
        self.assertEqual('response-headers',diagnostic['phase'])
        self.assertEqual('remote-closed',diagnostic['kind'])
        self.assertEqual(2,diagnostic['attempts'])
        self.assertEqual(len(body),diagnostic['uploadedBytes'])
        self.assertEqual(0,diagnostic['receivedBytes'])
    def test_no_request_exit_code_is_distinct_from_unknown_result(self):
        spec=self.spec();spec.update(url='http://127.0.0.1:1/',resolve='127.0.0.1:1:127.0.0.1',connectTimeoutSec=1)
        result=subprocess.run([sys.executable,'-I',str(SCRIPT)],input=json.dumps(spec).encode(),capture_output=True)
        self.assertEqual(72,result.returncode);self.assertEqual(b'',result.stdout)


if __name__=='__main__':unittest.main()
