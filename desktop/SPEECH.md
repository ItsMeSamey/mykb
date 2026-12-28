# Offline dictation

- On Android, open **Offline dictation**, tap a model and allow microphone access through **Test microphone**. Hold Space in a normal text field to dictate. Release to finish. Slide sideways before the hold delay to move the cursor. The system service remains available. Its own timing and supported languages depend on Android.
- On DC, open **Offline dictation** to download a model or change the hold shortcut. Hold **Super+W** in a supported MyWM text field. Release to insert the transcript. It never sends Enter. Moving focus cancels capture. The desktop app also has a microphone button.
- Model downloads and selections are independent. The two Zipformers provide partial text while speaking. Whisper returns the text after the utterance. The bundled Android runtime uses ARM. ONNX models require no separate Android speech service. DC uses PipeWire, uv and Python 3.13. The optional NVIDIA backend downloads CUDA libraries on first install.
- Dictation audio stays in memory. The model files come from pinned revisions with SHA-256 checks. The Android app stores them in its private no-backup directory. DC stores the runtime and models in the project's .tmp/asr directory.
- On Android one utterance lasts up to 25 seconds. On DC the hold shortcut allows 25 seconds for Whisper Base and up to two minutes for the streaming models and Whisper Small.

## Model selection

Tested on DC with an i5-12450H and a 4 GB RTX 3050 Laptop. The [LibriSpeech sample](https://huggingface.co/datasets/hf-internal-testing/librispeech_asr_dummy) has 73 clean English utterances, 481.035 seconds and 1,150 reference words. The ONNX and GPU runs used greedy decoding. Vosk used its default decoder. The CPU models used two configured inference threads. Times exclude model loading. RTF is decode wall time divided by audio duration. CPU time sums time across threads. Peak RAM includes Python and the runtime.

| Model | Download | Seconds | RTF | CPU seconds | Memory | Word error |
|---|---:|---:|---:|---:|---:|---:|
| [Vosk US, previous default](https://alphacephei.com/vosk/models) | 40 MB | 56.6 | 0.118 | 56.1 | 239 MiB RAM | 15.3% |
| [Zipformer 20M](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17) | 44 MB | 11.1 | 0.023 | 44.1 | 158 MiB RAM | 25.3% |
| [Zipformer](https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26) | 73 MB | 21.2 | 0.044 | 84.2 | 231 MiB RAM | 5.0% |
| [Whisper Base](https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base) | 161 MB | 74.7 | 0.155 | 190.9 | 653 MiB RAM | 11.7% |
| [Whisper Small](https://huggingface.co/Systran/faster-whisper-small) | 486 MB | 26.2 | 0.054 | GPU | 664 MiB VRAM sampled | 7.7% |

Use the 73 MB model for live English. Its measured time to construct the recognizer was 0.73 s. Capture begins independently so initial words can queue during loading. Try Whisper for multilingual input. [FUTO](https://github.com/futo-org/voice-input) also supports Whisper. The bundled runtimes are [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v1.12.31) and optionally [faster-whisper](https://github.com/SYSTRAN/faster-whisper) on DC.

The benchmark used uppercase English words and retained apostrophes. The speech clips are short and clean. Microphone latency, phone throughput, accents, code-switching and noisy rooms require separate testing. No performance claim for CM follows from these DC results.
