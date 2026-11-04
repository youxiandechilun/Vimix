import importlib.util
import json
from pathlib import Path
import ssl
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPT=Path(__file__).with_name('direct_request.py')
loader=importlib.util.spec_from_file_location('direct_request_diagnostics',SCRIPT)
transport=importlib.util.module_from_spec(loader);loader.loader.exec_module(transport)


class FakeSocket:
    def __init__(self,connect_error=None,send_error=None,fail_on=2):
        self.connect_error=connect_error;self.send_error=send_error;self.sends=0;self.prefix=bytearray(b'HTTP/1.1 100 Continue\r\n\r\n')
        self.fail_on=fail_on
    def setsockopt(self,*_):pass
    def bind(self,*_):pass
    def settimeout(self,*_):pass
    def connect(self,*_):
        if self.connect_error:raise self.connect_error
    def sendall(self,*_):
        self.sends+=1
        if self.send_error and self.sends==self.fail_on:raise self.send_error
    def recv(self,*_):
        if self.prefix:return bytes((self.prefix.pop(0),))
        return b''
    def close(self):pass


class NativeDiagnosticTest(unittest.TestCase):
    def spec(self):
        return dict(url='https://private-host.example/private-path?token=private-token',
                    resolve='private-host.example:443:127.0.0.1',bind='127.0.0.1',interfaceIndex=1,
                    requestHeaders={'authorization':['Bearer private-key']},timeoutSec=5)

    def assert_safe(self,error,phase,kind,attempts):
        value=transport.failure_diagnostic(error)
        self.assertEqual(phase,value['phase']);self.assertEqual(kind,value['kind']);self.assertEqual(attempts,value['attempts'])
        self.assertEqual({'phase','kind','attempts','elapsedMs','uploadedBytes','offeredBytes','requestBodyBytes','receivedBytes'},set(value))
        self.assertTrue(all(type(value[k]) is int and value[k]>=0 for k in ('attempts','elapsedMs','uploadedBytes','receivedBytes')))
        text=json.dumps(value)
        for secret in ('private','127.0.0.1','https:','Bearer'):
            self.assertNotIn(secret,text)
        return value

    def test_failed_connect_keeps_fixed_reason_and_two_attempts_without_http(self):
        sockets=[]
        def create(*_):
            value=FakeSocket(connect_error=TimeoutError('private-url and private-key'));sockets.append(value);return value
        with patch.object(transport.socket,'socket',side_effect=create):
            with self.assertRaises(transport.PreRequestConnectionError) as caught:transport.exchange(self.spec())
        value=self.assert_safe(caught.exception,'connect','timeout',2)
        self.assertEqual(0,value['uploadedBytes']);self.assertEqual(0,value['receivedBytes'])
        self.assertEqual(2,len(sockets));self.assertTrue(all(s.sends==0 for s in sockets))

    def test_tls_certificate_error_is_not_lost_in_prerequest_wrapper(self):
        class Context:
            def wrap_socket(self,*_,**__):raise ssl.SSLCertVerificationError('private-host private-key')
        sockets=[]
        def create(*_):
            value=FakeSocket();sockets.append(value);return value
        with patch.object(transport.socket,'socket',side_effect=create),patch.object(transport.ssl,'create_default_context',return_value=Context()):
            with self.assertRaises(transport.PreRequestConnectionError) as caught:transport.exchange(self.spec())
        self.assert_safe(caught.exception,'tls','tls-certificate',2)
        self.assertTrue(all(s.sends==0 for s in sockets))

    def test_response_header_disconnect_never_retries_post(self):
        sock=FakeSocket()
        class Response:
            def __init__(self,*_):pass
            def begin(self):raise transport.http.client.RemoteDisconnected('private-host private-key')
            def close(self):pass
        spec=self.spec();spec['url']='http://private-host.example/private-path';spec['method']='POST'
        with patch.object(transport.socket,'socket',return_value=sock) as factory,patch.object(transport.http.client,'HTTPResponse',Response):
            with self.assertRaises(transport.http.client.RemoteDisconnected) as caught:transport.exchange(spec)
        self.assert_safe(caught.exception,'response-headers','remote-closed',1)
        self.assertEqual(1,factory.call_count);self.assertEqual(1,sock.sends)

    def test_body_send_failure_never_retries_post(self):
        sock=FakeSocket(send_error=BrokenPipeError('private-host private-body'))
        with tempfile.TemporaryDirectory() as folder:
            body=Path(folder)/'request';body.write_bytes(b'private-body')
            spec=self.spec();spec.update(url='http://private-host.example/private-path',method='POST',bodyFile=str(body))
            with patch.object(transport.socket,'socket',return_value=sock) as factory:
                with self.assertRaises(BrokenPipeError) as caught:transport.exchange(spec)
        self.assert_safe(caught.exception,'send-body','broken-pipe',1)
        self.assertEqual(1,factory.call_count);self.assertEqual(2,sock.sends)

    def test_edit_upload_rejects_only_when_required_prompt_could_not_have_been_sent(self):
        # Header + two successful 8 KiB chunks, then reset in the third chunk.
        # A sendall error does not establish how much of the third chunk left the socket.
        with tempfile.TemporaryDirectory() as folder:
            body=Path(folder)/'request';body.write_bytes(b'x'*32768)
            for prompt_start,declared_size,expected in (
                (24576,32768,transport.RequiredImagePromptNotSent),
                (24575,32768,ConnectionResetError),
                (24576,32767,ConnectionResetError),
            ):
                with self.subTest(prompt_start=prompt_start,declared_size=declared_size):
                    sock=FakeSocket(send_error=ConnectionResetError('private-body'),fail_on=4)
                    spec=self.spec();spec.update(url='http://private-host.example/private-path',method='POST',
                        bodyFile=str(body),requiredImagePromptStart=prompt_start,requestBodyBytes=declared_size)
                    with patch.object(transport.socket,'socket',return_value=sock) as factory:
                        with self.assertRaises(expected) as caught:transport.exchange(spec)
                    value=self.assert_safe(caught.exception,'send-body','connection-reset',1)
                    self.assertEqual(16384,value['uploadedBytes'])
                    self.assertEqual(24576,value['offeredBytes'])
                    self.assertEqual(32768,value['requestBodyBytes'])
                    self.assertEqual(1,factory.call_count);self.assertEqual(4,sock.sends)

    def test_cli_invalid_setup_only_emits_safe_json_and_keeps_exit_one(self):
        spec=self.spec();spec['url']='private-scheme://private-host/private-path?private-token'
        result=subprocess.run([sys.executable,'-I',str(SCRIPT)],input=json.dumps(spec).encode(),capture_output=True)
        self.assertEqual(1,result.returncode);self.assertEqual(b'',result.stdout)
        line=result.stderr.decode().strip();self.assertTrue(line.startswith('VIMIX_NATIVE_FAILURE '))
        value=json.loads(line.removeprefix('VIMIX_NATIVE_FAILURE '))
        self.assertEqual('setup',value['phase']);self.assertEqual('socket',value['kind']);self.assertEqual(0,value['attempts'])
        self.assertNotIn('private',line)

    def test_unknown_metadata_cannot_escape_whitelist_or_numeric_bounds(self):
        error=ValueError('private-token')
        error._vimix_transport_diagnostic=dict(phase='private-url',kind='private-key',attempts=True,elapsedMs=-2,
                                               uploadedBytes=2**60,receivedBytes='private-body')
        value=transport.failure_diagnostic(error)
        self.assertEqual(dict(phase='setup',kind='unknown',attempts=0,elapsedMs=0,uploadedBytes=0,
                              offeredBytes=0,requestBodyBytes=0,receivedBytes=0),value)


if __name__=='__main__':unittest.main()
