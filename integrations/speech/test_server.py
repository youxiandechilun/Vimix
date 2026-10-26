from pathlib import Path
import importlib.util
import unittest
from unittest.mock import Mock, patch
import os
import subprocess

spec = importlib.util.spec_from_file_location("local_speech_server", Path(__file__).with_name("server.py"))
server = importlib.util.module_from_spec(spec)
spec.loader.exec_module(server)
worker_spec = importlib.util.spec_from_file_location("speech_worker", Path(__file__).with_name("worker.py"))
worker = importlib.util.module_from_spec(worker_spec)
worker_spec.loader.exec_module(worker)


class SpeechRequestTest(unittest.TestCase):
    def request(self, **changes):
        return {"model": server.MODEL, "input": "你好，这是本机中文口播测试。", "voice": "alloy", "speed": 1,
                "response_format": "mp3", **changes}

    def test_existing_client_default_is_a_real_chinese_speaker(self):
        value = server.validate(self.request())
        self.assertEqual(value["speaker"], "Serena")
        self.assertEqual(value["format"], "mp3")
        self.assertEqual(value["input"], "你好，这是本机中文口播测试。")

    def test_explicit_male_voice_and_speed_are_preserved(self):
        value = server.validate(self.request(voice="Uncle_Fu", speed=1.25))
        self.assertEqual(value["speaker"], "Uncle_Fu")
        self.assertEqual(value["speed"], 1.25)

    def test_invalid_inputs_are_rejected_before_cuda_launch(self):
        for changes in ({"model": "remote-model"}, {"input": " "}, {"input": "字" * 4097}, {"voice": "does-not-exist"},
                        {"speed": True}, {"speed": float("nan")}, {"speed": 0}, {"response_format": "json"}):
            with self.subTest(changes=list(changes)):
                with self.assertRaises(ValueError):
                    server.validate(self.request(**changes))

    def test_long_narration_chunks_preserve_all_characters_and_order(self):
        text = ("这是逐段口播的内容，需要保留每个字。数字16:9也不能丢失！" * 35) + "结尾。"
        parts = worker.text_chunks(text)
        self.assertEqual("".join(parts), text)
        self.assertTrue(all(0 < len(part) <= 100 for part in parts))

    def test_another_request_is_rejected_without_starting_a_late_worker(self):
        engine = server.SpeechEngine(Path("unused-model"), "bf16", "unused-ffmpeg")
        engine.lock.acquire()
        try:
            with patch.object(server.subprocess, "Popen") as launch:
                with self.assertRaises(server.BusyError):
                    engine.generate(server.validate(self.request()), "busy-test")
                launch.assert_not_called()
        finally:
            engine.lock.release()

    @unittest.skipUnless(os.name == "nt", "Windows process-tree cleanup")
    def test_taskkill_timeout_still_kills_and_waits_for_worker(self):
        process = Mock(pid=123, **{"poll.return_value": None})
        with patch.object(server.subprocess, "run", side_effect=subprocess.TimeoutExpired("taskkill", 6)):
            with self.assertRaises(subprocess.TimeoutExpired):
                server.stop_worker(process)
        process.kill.assert_called_once()
        process.wait.assert_called_once_with(timeout=3)


if __name__ == "__main__":
    unittest.main()
