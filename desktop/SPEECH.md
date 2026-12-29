# Offline dictation

- On Android, open **Offline dictation**, tap a model and allow microphone access through **Test microphone**. Hold Space in a normal text field to dictate. Release to finish. Slide sideways before the hold delay to move the cursor. The system service remains available. Its own timing and supported languages depend on Android.
- On DC, open **Offline dictation** to download a model or change the hold shortcut. MyWM handles **Super+W** and consumes repeats through W release. Release the shortcut to insert the transcript in a supported text field or copy it to clipboard when no field is active. It never sends Enter. Each new hold starts capture immediately. Up to eight recordings can wait for the same decoder in order. Moving focus cancels capture. The desktop app also has a microphone button.
- To free space, open **Offline dictation**. On Android, choose **Remove speech model** and pick a download. On DC, select the model and click **Remove**. Confirm to delete its files from that device. Removing the active model selects Android offline recognition on the phone or leaves DC without a selected model. Shared runtimes stay installed.
- Model downloads and selections are independent. Streaming models process audio while you speak. Parakeet TDT v2 and Whisper return the text after the utterance. The bundled Android runtime uses ARM. ONNX models require no separate Android speech service. DC uses PipeWire, uv and Python 3.13. The optional NVIDIA backend downloads CUDA libraries on first install.
- Dictation audio stays in memory. The model files come from pinned revisions with SHA-256 checks. The Android app stores them in its private no-backup directory. DC stores the runtime and models in the project's .tmp/asr directory.
- On Android one utterance lasts up to 25 seconds. On DC, Super+W has no fixed time limit. Offline models decode sections near quiet points during long holds. Text stays buffered until release.

## Android feedback

The waveform follows microphone volume. The moving line means the model is finishing the transcript. Android retains one recognizer in RAM between holds for the life of the process. Each utterance uses a new stream. Android can reclaim the process.

Dictation inserts the model output without word substitutions. On Android, FastConformer decodes after release.

## Published model results

Lower word error rate is better. Results from different datasets are not comparable.

- NVIDIA reports 2.03% on LibriSpeech test-clean and 4.07% on test-other for [FastConformer Hybrid Large](https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_large_pc). The [mobile transducer export](https://huggingface.co/woodlg/sherpa-onnx-nemo-fast-conformer-transducer-en-24500-int8) uses INT8 weights. Its error rate can differ.

- [Svarah](https://arxiv.org/abs/2305.15760) reports 14.6% WER for NVIDIA Conformer Large CTC. The [INT8 ONNX export](https://huggingface.co/csukuangfj/sherpa-onnx-nemo-ctc-en-conformer-large) may differ.
- [Indian English Zipformer](https://huggingface.co/Akshatkasera007/STT-streaming-zipformer-indian-en) reports 27.96% on [Svarah](https://huggingface.co/datasets/ai4bharat/Svarah) using INT8 sherpa-onnx greedy decoding. Its author reports 41.03% for the base model. The 20.73% result is for icefall.
- On the eight English test sets in NVIDIA's model cards, [Parakeet v2](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v2) reports 6.05%, [v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) 6.34%, and [Nemotron English](https://huggingface.co/nvidia/nemotron-speech-streaming-en-0.6b) 6.93% at its best listed chunk size. These scores do not predict individual microphone accuracy or guarantee the same results with exported weights.
