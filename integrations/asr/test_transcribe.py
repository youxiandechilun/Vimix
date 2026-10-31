"""Offline checks for the worker contract; real CUDA validation is a separate smoke test."""
import contextlib
import importlib.util
import io
import json
from pathlib import Path
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import wave
import weakref


spec = importlib.util.spec_from_file_location("transcribe", Path(__file__).with_name("transcribe.py"))
transcribe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(transcribe)


class Console(io.StringIO):
    def reconfigure(self, **kwargs):
        pass


class TranscribeTest(unittest.TestCase):
    def invoke(self, extra, factory, directory):
        audio = directory / "sample.wav"
        audio.touch()
        output = Console()
        modules = {
            "faster_whisper": SimpleNamespace(WhisperModel=factory),
            "opencc": SimpleNamespace(OpenCC=lambda _: SimpleNamespace(convert=lambda text: text)),
        }
        with patch.dict("sys.modules", modules), patch.dict("os.environ", {}, clear=True), \
                patch.object(transcribe, "configure_cuda_dlls"), \
                patch.object(transcribe, "gpu_guard", return_value=contextlib.nullcontext()), \
                contextlib.redirect_stdout(output), contextlib.redirect_stderr(io.StringIO()):
            code = transcribe.main(["--audio", str(audio), "--models-dir", str(directory / "models"), *extra])
        return code, json.loads(output.getvalue())

    def model(self):
        segment = SimpleNamespace(text=" 本机中文转写。 ", start=0, end=2, no_speech_prob=0.01, avg_logprob=-0.2)
        return SimpleNamespace(transcribe=lambda *args, **kwargs: ([segment], SimpleNamespace(language="zh", duration=2)))

    def test_default_is_cuda_float16_large_v3_and_errors_never_retry_smaller_model(self):
        factory = Mock(side_effect=RuntimeError("CUDA unavailable"))
        with tempfile.TemporaryDirectory() as folder:
            code, result = self.invoke([], factory, Path(folder))
        self.assertEqual(3, code)
        factory.assert_called_once()
        self.assertEqual("large-v3", factory.call_args.args[0])
        self.assertEqual("cuda", factory.call_args.kwargs["device"])
        self.assertEqual("float16", factory.call_args.kwargs["compute_type"])
        self.assertEqual("CUDA unavailable", result["error"])

    def test_verified_local_model_is_used_offline_and_keeps_public_model_name(self):
        factory = Mock(return_value=self.model())
        with tempfile.TemporaryDirectory() as folder:
            directory = Path(folder)
            local = directory / "models/large-v3"
            local.mkdir(parents=True)
            (local / "verified-model.json").write_text("{}", encoding="utf-8")
            code, result = self.invoke(["--offline"], factory, directory)
            self.assertEqual(str(local), factory.call_args.args[0])
        self.assertEqual(0, code)
        self.assertTrue(factory.call_args.kwargs["local_files_only"])
        self.assertEqual("large-v3", result["model"])
        self.assertEqual("本机中文转写。", result["segments"][0]["text"])

    def test_explicit_cpu_compatibility_uses_int8(self):
        factory = Mock(return_value=self.model())
        with tempfile.TemporaryDirectory() as folder:
            code, result = self.invoke(["--device", "cpu", "--model", "small"], factory, Path(folder))
        self.assertEqual(0, code)
        self.assertEqual("cpu", factory.call_args.kwargs["device"])
        self.assertEqual("int8", factory.call_args.kwargs["compute_type"])
        self.assertEqual("small", result["model"])

    def test_long_transcription_releases_processed_decoder_segments(self):
        references = []

        class Segment:
            text = " 测试。 "
            start, end, no_speech_prob, avg_logprob = 0, 1, .01, -.2

        def segments():
            for index in range(20):
                if index >= 3:
                    self.assertIsNone(references[index - 3](), "processed decoder segments must be released")
                segment = Segment()
                references.append(weakref.ref(segment))
                yield segment

        model = SimpleNamespace(transcribe=lambda *args, **kwargs:
                                (segments(), SimpleNamespace(language="zh", duration=20)))
        with tempfile.TemporaryDirectory() as folder:
            code, result = self.invoke(["--device", "cpu"], Mock(return_value=model), Path(folder))
        self.assertEqual(0, code)
        self.assertEqual(20, len(result["segments"]))

    def test_installed_decoder_accepts_audio_with_supported_pyav_api(self):
        try:
            from faster_whisper.audio import decode_audio
        except ModuleNotFoundError:
            self.skipTest("Install integrations/asr/requirements.txt for the decoder regression")
        with tempfile.TemporaryDirectory() as folder:
            audio = Path(folder) / "decode.wav"
            with wave.open(str(audio), "wb") as stream:
                stream.setnchannels(1)
                stream.setsampwidth(2)
                stream.setframerate(16000)
                stream.writeframes(b"\x00\x00" * 4000)
            self.assertEqual(4000, len(decode_audio(str(audio))))


if __name__ == "__main__":
    unittest.main()
