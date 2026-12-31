# Mixed keyboard training

Run from the mykb checkout. The trainer loads the shipped weights and writes a **new candidate directory**. It does not install a model or overwrite app assets.

## Inputs

- Python 3.12, NumPy and PyTorch 2.8. CPU and CUDA use the same network dimensions.
- Put the [Tatoeba English sentences export](https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2) in `.tmp/lm/eng.bz2`. Keep the license and attribution in the app notices up to date when changing the corpus.
- Download `train.jsonl`, `dev.jsonl` and optionally `swipe-2/swipe2.jsonl` through `swipe-5/swipe5.jsonl` from [FUTO](https://huggingface.co/datasets/futo-org/swipe.futo.org/tree/d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566). Place them directly in `.tmp/lm`. Reserve `test.jsonl` for the final comparison.
- Use the sibling PicoAgent checkout for private replay. The adapter uses `picoagent.adaptive_memory.AdaptiveMemory` from revision `542388e4`. The base training command below only needs the public data.

```sh
python train_joint.py --sentences .tmp/lm/eng.bz2 \
  --train .tmp/lm/train.jsonl --dev .tmp/lm/dev.jsonl \
  --output .tmp/lm/joint-1
```

For a personal candidate, run on DC. The archive may contain private vocabulary and swipe paths. Keep it and all derived weights on your own devices.

```sh
PYTHONPATH=../picoagent/src python train_joint.py --sentences .tmp/lm/eng.bz2 \
  --train .tmp/lm/train.jsonl .tmp/lm/swipe{2,3,4,5}.jsonl \
  --dev .tmp/lm/dev.jsonl --archive "${XDG_DATA_HOME:-$HOME/.local/share}/mykb/training.sqlite" \
  --output .tmp/lm/personal-1
PYTHONPATH=../picoagent/src python -m unittest test_joint
```

## What changes

Each optimizer step averages four losses. The same spelling encoder supplies word vectors for prefix completion, correction and swipe recognition. The language model also scores typed candidates with a matching preceding context. Synthetic paths vary key centers, speed and drift. After warmup, real traces fill three quarters of the swipe batch. Public spelling examples and random single edits train correction. Repeated words share one target index. Rejected swipe candidates serve as negatives.

The DC reader decompresses Qt records in order and keeps a bounded random sample. `--limit` sets the sample size, independently of the archive storage limit. Personal words train spelling and traces even if absent from the language model. PicoAgent's lexical and suffix memory supplies additional next-word training targets inside the existing language vocabulary. Learned words remain available through the keyboard's online dictionary. Private training is opt-in via `--archive`.

## Evaluation

`metrics.json` records baseline and candidate results on the same examples. Lower next-word negative log likelihood is better. The other values are top-one rates. Tatoeba uses the original sentence hash split. Prefix and typo inputs are synthetic, and the swipe score uses the real dev split. Retrieval scores measure the neural heads with the frequency prior, before the runtime path comparison and confidence thresholds. These are fine-tuning checks, not an independent test of the original pretraining.

Do not ship a candidate based on loss alone. Check all heads, compare the native engine on reserved inputs, recalibrate correction confidence and publish the five files and NOTICE together using the independent model catalog contract in README. A changed encoder receives a new full digest model ID; existing 64-dimensional feature batches and projections remain parked in their original namespace and are never applied to the replacement encoder.

## Native public test replay

Build a probe per engine revision. Use the same V1 reference vocabulary, public
inputs and fixture hash across candidates. Download [FUTO test.jsonl](https://huggingface.co/datasets/futo-org/swipe.futo.org/resolve/d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566/test.jsonl)
to .tmp/test.jsonl and use the Tatoeba export above. Record both input hashes
since the export changes.

```sh
sha256sum .tmp/test.jsonl .tmp/lm/eng.bz2
c++ -O3 -std=c++17 engine/probe.cpp -o .tmp/probe
python3 evaluate_native.py .tmp/probe models/keyboard-model-v1 .tmp/test.jsonl .tmp/lm/eng.bz2
```

A fixed seed samples 2048 eligible gestures without spelling hints and 2048
sentence endings from split 0, using up to three previous words. Typo cases
swap the first unequal interior pair for eligible endings, including swaps
that form real words. Long means at least ten letters. Double means at least
one adjacent repeated letter. Reference vocabulary membership does not establish
training exposure. Check each candidate's training manifest for test overlap.
Keep test cases out of tuning. Timing covers native ranking only, including
empty results. Repeat on an idle target to compare latency.

For a paired evaluation, append `--compare PATH_TO_SECOND_PROBE SECOND_BANK`.
Both processes receive exactly the same ordered cases. Gains count misses that
become hits and losses count hits that become misses. To check two implementations
of the same model, add `--require-parity` to reject any change in word order or
printed scores. The probe prints rounded scores, so this is weaker than binary
float parity. Swapping the probe order in a second run helps expose warmup bias.
A new format needs a matching native probe that reads that format and emits
the same protocol. Do not substitute training metrics for runtime results.
