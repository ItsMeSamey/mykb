# Offline dictation

- On Android, open **Offline dictation**, tap a model and allow microphone access through **Test microphone**. Hold Space in a normal text field to dictate. Release to finish. Slide sideways before the hold delay to move the cursor. The system service remains available. Its own timing and supported languages depend on Android.
- On DC, open **Offline dictation** to download a model or change the hold shortcut. Hold **Super+W** in a supported MyWM text field. Release to insert the transcript. It never sends Enter. Moving focus cancels capture. The desktop app also has a microphone button.
- Model downloads and selections are independent. The two Zipformers provide partial text while speaking. Parakeet TDT v2 and Whisper return the text after the utterance. The bundled Android runtime uses ARM. ONNX models require no separate Android speech service. DC uses PipeWire, uv and Python 3.13. The optional NVIDIA backend downloads CUDA libraries on first install.
- Dictation audio stays in memory. The model files come from pinned revisions with SHA-256 checks. The Android app stores them in its private no-backup directory. DC stores the runtime and models in the project's .tmp/asr directory.
- On Android one utterance lasts up to 25 seconds. On DC the hold shortcut allows 25 seconds for Parakeet and Whisper Base and up to two minutes for the streaming models and Whisper Small.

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

## English dictation on CM and DC

**Zipformer 65M for live dictation.** It streams text as you speak. Parakeet TDT v2 had the fewest word errors and adds punctuation, but processes the full recording after release.

Both devices decoded the same first 22 [LibriSpeech clean sample](https://huggingface.co/datasets/hf-internal-testing/librispeech_asr_dummy) clips, 196.38 s and 477 words. CM was the physical 24115RA8EI using Android ARM64. DC used the i5-12450H, plus its RTX 3050 Laptop for Whisper Small. The test used 16 kHz mono audio, sherpa-onnx 1.12.31 with two inference threads and INT8 weights, or faster-whisper FP16 on CUDA. No microphone was used.

### CM

| Model | Word error | RTF | Load | Median final decode |
|---|---:|---:|---:|---:|
| Zipformer 65M | 3.35% | 0.165 | 2.94 s | 100 ms |
| [Parakeet TDT v2](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v2-int8) | 2.52% | 0.196 | 15.08 s | 1,261 ms |
| [Moonshine Base](https://huggingface.co/csukuangfj/sherpa-onnx-moonshine-base-en-int8) | 6.92% | 0.146 | 3.66 s | 870 ms |
| Whisper Base | 8.81% | 0.318 | 2.01 s | 2,266 ms |
| Zipformer 20M | 17.40% | 0.073 | 0.95 s | 44 ms |
| Nemotron 0.6B | 23.90% | 0.489 | 7.62 s | 207 ms |

### DC

| Model | Word error | RTF | Load | Median final decode |
|---|---:|---:|---:|---:|
| Zipformer 65M | 3.35% | 0.042 | 0.65 s | 24 ms |
| Parakeet TDT v2 | 2.31% | 0.057 | 2.51 s | 395 ms |
| Whisper Small GPU | 5.24% | 0.046 | 0.85 s | 332 ms |
| Moonshine Base | 6.92% | 0.039 | 0.85 s | 224 ms |
| [OmniASR 300M](https://huggingface.co/csukuangfj/sherpa-onnx-omnilingual-asr-1600-languages-300M-ctc-int8-2025-11-12) | 7.97% | 0.114 | 0.86 s | 718 ms |
| Whisper Base | 9.43% | 0.120 | 0.56 s | 894 ms |
| Zipformer 20M | 17.61% | 0.022 | 0.22 s | 12 ms |
| Nemotron 0.6B | 24.32% | 0.104 | 1.56 s | unmeasured |

On the full 73 clips on DC, Parakeet had 32 errors in 1,150 words (2.78%) and Zipformer 65M had 57 (4.96%). In a separate paced test, starting a fresh DC recognizer for each 2.25 s and 5.86 s recording, Zipformer finished 108 and 104 ms after the audio ended. Parakeet took 754 and 436 ms.

### Reading the numbers

- RTF divides total inference time by audio length. Below 1 means faster than speech. Load is one observed model initialization per run. Android captures while loading and keeps streaming weights for 60 seconds after use.
- Final decode measures work remaining once all samples have been fed. For batch models this includes the entire decode. It excludes the keyboard, OS scheduling before capture, cold-start backlog and inserting text. A short cold hold can take longer.
- Word error counts substitutions, deletions and insertions. Scoring lowercases English words, preserves apostrophes, normalizes Mr. to mister and ignores punctuation.
- [Nemotron](https://huggingface.co/csukuangfj/sherpa-onnx-nemotron-speech-streaming-en-0.6b-int8-2026-01-14) dropped speech in this runtime. Treat that score as a result for this integration. The [560 ms export](https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-speech-streaming-en-0.6b-560ms-int8-2026-04-25) also struggled on DC (28.93%).
- This small clean read-speech sample cannot establish the best model for a particular accent, spontaneous speech or background noise. Only English was scored.
