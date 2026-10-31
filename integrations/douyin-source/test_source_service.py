"""Exercise the internal HTTP boundary without F2 requests or external services."""

import http.client
from http.server import ThreadingHTTPServer
import json
from pathlib import Path
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import AsyncMock, patch

import source_service


class SourceRequestTest(unittest.TestCase):
    def setUp(self):
        self.parse = AsyncMock(return_value={"id": "fixture"})
        adapter = SimpleNamespace(**{
            name: self.parse for name in ("parse", "creator_profile", "creator_posts", "video_detail",
                                         "comments", "replies", "session_check")
        })

        class Handler(source_service.SourceHandler):
            def log_message(self, *args):
                pass

        Handler.adapter = adapter
        Handler.config = source_service.ServiceConfig("127.0.0.1", 0, "fixture", Path("unused"))
        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, kwargs={"poll_interval": .01})
        self.thread.start()
        self.addCleanup(self.close)

    def close(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def request(self, body=b"{}", headers=()):
        connection = http.client.HTTPConnection("127.0.0.1", self.server.server_port, timeout=2)
        self.addCleanup(connection.close)
        connection.putrequest("POST", "/parse")
        connection.putheader("X-Internal-Token", "fixture")
        for key, value in headers:
            connection.putheader(key, value)
        connection.endheaders(body)
        response = connection.getresponse()
        return response.status, json.loads(response.read())

    def test_valid_request_reaches_adapter(self):
        status, value = self.request(b'{"url":"fixture"}', [("Content-Length", "17")])
        self.assertEqual(200, status)
        self.assertEqual({"id": "fixture"}, value["data"])
        self.parse.assert_awaited_once_with({"url": "fixture"})

    def test_invalid_lengths_are_rejected_without_calling_adapter(self):
        for value in ("-1", "invalid", "+2"):
            with self.subTest(value=value):
                status, _ = self.request(headers=[("Content-Length", value)])
                self.assertEqual(400, status)
        self.parse.assert_not_called()

    def test_oversized_request_is_rejected_before_reading_body(self):
        status, _ = self.request(body=b"", headers=[("Content-Length", str(source_service.MAX_REQUEST_BYTES + 1))])
        self.assertEqual(413, status)
        self.parse.assert_not_called()

    def test_ambiguous_or_chunked_framing_is_rejected(self):
        for headers in ([("Content-Length", "2"), ("Content-Length", "2")],
                        [("Transfer-Encoding", "chunked")]):
            with self.subTest(headers=headers):
                self.assertEqual(400, self.request(headers=headers)[0])
        self.parse.assert_not_called()

    def test_stalled_body_has_a_finite_deadline(self):
        with patch.object(source_service, "REQUEST_TIMEOUT_SECONDS", .05):
            status, _ = self.request(body=b"{", headers=[("Content-Length", "2")])
        self.assertEqual(408, status)
        self.parse.assert_not_called()

    def test_json_array_is_not_a_valid_request(self):
        self.assertEqual(400, self.request(body=b"[]", headers=[("Content-Length", "2")])[0])
        self.parse.assert_not_called()

    def test_excessively_nested_json_is_rejected(self):
        body = b'{"nested":' + b'[' * 20000 + b'0' + b']' * 20000 + b'}'
        self.assertEqual(400, self.request(body=body, headers=[("Content-Length", str(len(body)))])[0])
        self.parse.assert_not_called()


if __name__ == "__main__":
    unittest.main()
