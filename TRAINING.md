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
printed scores. Rebuild both probes with the same replay header. Each native
float score now has enough digits for binary32 round trips. Prediction hashes
exclude timing and are sensitive to numeric differences. For a quality gate,
`--require-no-loss` rejects even one previously correct top-one or top-three
prediction lost in any task, regardless of the aggregate gain. Swapping the probe order in a second run helps expose warmup bias.
A new format needs a matching native probe that reads that format and emits
the same protocol. Do not substitute training metrics for runtime results.

### Comparing a private format-2 overlay

Use the unmodified baseline and a separate detached worktree at the same
revision. The original integration point is 8727a120e3d7d8d039e995e2840c779ff0585d6e.
The comparison script and split reporting landed after that revision. Run
the commands from the newer checkout with those tools. Keep patch files,
models, binaries and receipts outside the repository. Set WORK to a fresh
private directory, NATIVE and DISPATCH to the two reviewed patch paths.
Use their complete digests and source base IDs from the original receipts.
Check whether the dispatch patch already contains the native patch. Apply
only the cumulative patch if so. For sequential patches use the following.

```sh
set -eu
umask 077
base=$(git rev-parse HEAD)
git worktree add --detach "$WORK/candidate" "$base"
c++ -std=c++17 -O3 engine/probe.cpp -o "$WORK/v1"
(
  cd "$WORK/candidate"
  for patch in "$NATIVE" "$DISPATCH"; do
    git apply --stat "$patch"
    git apply --check --index "$patch"
    git apply --index "$patch"
  done
  git diff --cached --check
  git diff --cached --stat
)
```

Stop on any failed preimage. Port the changed functions against the current
engine only after reviewing the old base and integration plan. Preserve V1
cache invalidation, context handling, 32-candidate reranking, gesture repair
and the existing JNI contract. Keep pack loading outside the ranking timer.
Use the private reader and dispatch source with its own required flags. The
candidate executable must take one pack path, validate its format, model ID,
tensor bounds and ordered lexicon, and fail if C is unavailable. Disable
silent fallback in the qualifier. Use the shared `engine/replay.hpp` loop. Mode 4 takes an underscore and 65 floats, with no target hint. Modes 0
and 1 exercise next word and correction. For swipe-only replacements route
the other modes through the unchanged V1 engine and identify them as controls.
Do not use an unmodified V1 probe as the format-2 reader.

After building the candidate probe, set C_PROBE to its path, PACK to the
selected pack, PACK_SHA256 and PACK_BYTES to its independent receipt values, DEV to the [pinned FUTO dev file](https://huggingface.co/datasets/futo-org/swipe.futo.org/resolve/d71bf5fd7f45b3e7c2ed2d76a21b0dbd3b4ba566/dev.jsonl)
and ENG to the same Tatoeba export on both runs.

```sh
test "$(wc -c < "$PACK")" -eq "$PACK_BYTES"
printf '%s  %s\n' "$PACK_SHA256" "$PACK" | sha256sum -c -
engine/compare-native "$WORK/v1" "$C_PROBE" "$PACK" "$DEV" "$ENG"
```

Use the scalar C executable as the first probe with PACK and the accelerated
C executable as the second probe with the same PACK for implementation checks.

```sh
python3 evaluate_native.py "$C_SCALAR" "$PACK" "$DEV" "$ENG" --split dev \
  --compare "$C_PROBE" "$PACK" --require-parity
```

Keep x86 AVX instructions isolated behind runtime CPU detection. Verify the
scalar path separately on a baseline CPU. Build the Android JNI targets with
app/compile-net from app/ and the desktop provider with desktop/provider-build.
Inspect dynamic dependencies, both ARM JNI symbol sets and ARM64 16 KiB
alignment. Run native scalar and accelerated probes on their target hardware
before claiming parity or speed. Verify both actual clients with an empty
cache, repeat open, offline restart and a rejected truncated pack. Check that
the current V1 bank remains usable on failure. A desktop host run does not
qualify ARM or a signed package.

Freeze source, pack, split manifest, quality criteria and CPU settings after
development. Use the retained independent audit driver once under its original
access rules, with no tuning on the audit results. The public test replay has
already been observed and cannot substitute for that clean audit. Report B
only as training evidence unless an actual matched native B pack exists.
None of these steps publish or install a model.

To check V1 personalization separately, run
`python3 engine/check_personal_swipes.py "$WORK/v1" models/keyboard-model-v1`.
It repeats 48 deterministic noisy strokes before and after adding four invented
long words to an in-memory vocabulary. This measures recognition after learning.
An absent dictionary entry cannot be returned on first use by V1.

### First-use vocabulary experiment

With the current probe built, run the following on the pinned public
development inputs only.

```sh
python3 evaluate_native.py "$WORK/v1" models/keyboard-model-v1 "$DEV" "$ENG" --split dev --extend-v1
```

The second pass appends up to 4096 new English spellings of 6–20 letters
occurring at least three times in Tatoeba training buckets 2–99, ordered by
frequency. The development targets never select those words. The probe
computes quantized spelling vectors and assigns the fifth-percentile V1
prior before ranking. It uses no personal learning or gesture examples
for initialization. Both passes use the original reference vocabulary
for grouping. This experiment changes the dictionary in memory only.
Ranking times exclude vocabulary preparation. Keep training attribution
and release qualification separate before distributing any model change.

For a protected development comparison, add `--fallback --require-no-loss`
to the extension command. The probe scores supplemental keys separately.
Only keys whose raw scores beat the original winner need path alignment,
since path cost is nonnegative. The best aligned extra spelling must still
beat the original winner before it can occupy slot three. Positions
one and two, next-word predictions and corrections are checked against the
original engine. The third slot can still lose a correct suggestion, which
the no-loss gate detects. The probe keeps one model plus the extra words and
keys. This experiment can surface words outside the usual alignment
shortlist. It does not enable a dictionary extension in either client.

### Native scorer adapter

The native runner is header-only. In the private candidate worktree, expose
the verified product reader through a local adapter named `openSelected`.
It must own the selected pack for the duration of replay, reject an unexpected
model or format and return a scorer with the following method (or the existing
`kb::Engine` when the product loader initializes it directly).

```cpp
std::vector<kb::Hit> rank(const std::vector<std::string>& context,
                          const std::string& spelling, int mode,
                          const kb::Params& delta, const kb::Trace& trace);
```

For example, the entry point in `$WORK/selected.cpp` can be

```cpp
#include "replay.hpp"
#include "selected_adapter.hpp"
int main(int argc, char** argv) {
    if (argc != 2) return 64;
    auto scorer = openSelected(argv[1]);
    return kb::replay(scorer);
}
```

The adapter header is supplied by the private overlay. It must call the real
product scorer. The harness neither infers the pack layout nor implements a
substitute model. For a header-only adapter the host command is

```sh
c++ -std=c++17 -O3 -ffp-contract=off -I"$WORK/candidate/engine" \
  "$WORK/selected.cpp" -o "$WORK/selected"
engine/compare-native --require-no-loss "$WORK/v1" "$WORK/selected" "$PACK" "$DEV" "$ENG"
```

Link any additional overlay translation units with their qualified flags.
Use the production floating-point settings for a separate release comparison.
Fused operations can change scores while preserving every rank. Collect both
types of evidence and never use emulated runtimes for device latency.
