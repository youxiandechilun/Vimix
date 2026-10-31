import importlib.util
from http.server import BaseHTTPRequestHandler,ThreadingHTTPServer
from pathlib import Path
import tempfile
import threading
import unittest

loader=importlib.util.spec_from_file_location('native_expect_request',Path(__file__).with_name('direct_request.py'))
transport=importlib.util.module_from_spec(loader);loader.loader.exec_module(transport)


class ExpectCompatibilityTest(unittest.TestCase):
    def setUp(self):
        self.directory=tempfile.TemporaryDirectory();self.root=Path(self.directory.name)
        self.bodies=[];self.expectations=[];current=self
        class Handler(BaseHTTPRequestHandler):
            protocol_version='HTTP/1.1'
            def log_message(self,*_):pass
            def handle_expect_100(self):
                if self.path=='/small-json':
                    self.close_connection=True;return False
                if self.path=='/reject-large':
                    self.send_response(413);self.send_header('Content-Length','0');self.end_headers();return False
                return super().handle_expect_100()
            def do_POST(self):
                current.expectations.append(self.headers.get('Expect'))
                current.bodies.append(self.rfile.read(int(self.headers['Content-Length'])))
                self.send_response(200);self.send_header('Content-Length','2');self.end_headers();self.wfile.write(b'{}')
        self.server=ThreadingHTTPServer(('127.0.0.1',0),Handler)
        self.worker=threading.Thread(target=self.server.serve_forever,daemon=True);self.worker.start()
    def tearDown(self):
        self.server.shutdown();self.server.server_close();self.worker.join();self.directory.cleanup()
    def submit(self,path,body):
        source=self.root/'body';source.write_bytes(body);port=self.server.server_port
        return transport.exchange(dict(url=f'http://native.test:{port}{path}',resolve=f'native.test:{port}:127.0.0.1',
            bind='127.0.0.1',interfaceIndex=1,method='POST',bodyFile=str(source),timeoutSec=10,
            requestHeaders={'Content-Type':['application/json']},output=str(self.root/'response'),headers=str(self.root/'headers')))
    def test_small_json_works_with_gateway_that_closes_expect_handshake(self):
        body=b'{"prompt":"'+b'A'*3369+b'"}'
        result=self.submit('/small-json',body)
        self.assertEqual(200,result['http']);self.assertEqual(len(body),result['uploaded'])
        self.assertEqual([body],self.bodies);self.assertEqual([None],self.expectations)
    def test_large_upload_keeps_continue_and_sends_body_exactly_once(self):
        body=b'A'*(transport.EXPECT_CONTINUE_MIN_BYTES+1)
        result=self.submit('/large',body)
        self.assertEqual(200,result['http']);self.assertEqual([body],self.bodies)
        self.assertEqual(['100-continue'],self.expectations)
    def test_large_early_rejection_does_not_upload_or_replay(self):
        result=self.submit('/reject-large',b'A'*(transport.EXPECT_CONTINUE_MIN_BYTES+1))
        self.assertEqual(413,result['http']);self.assertEqual(0,result['uploaded']);self.assertEqual([],self.bodies)


if __name__=='__main__':unittest.main()
