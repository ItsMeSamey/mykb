# Keyboard model training

This is a first source-and-provenance checkpoint for the experimental open
swipe recognizer. It is not the installed typing model, nor a complete
from-raw-corpus reproduction yet. No model weights or dataset copies are
stored here. Never use personal typing or evaluation-only examples for
training.

## Current experiment

E160, six temporal blocks, arbitrary character CTC (blank and repeated
letters handled by CTC), frozen 52 existing tensors, 33 active tensors.
The frozen reference was trained with a prior 997,135 eligible real /
997,135 synthetic pass. Two additional scripted epochs each use all
997,135 eligible real records once, their independently seeded bounded
real-path mutations, and equally many rich procedural trajectories.
Original physical/train/audit restrictions remain. Exact seed 20270121,
AdamW, batch 42 per branch, learning rates 2.5e-5 then 1.5e-5, 0.05
contrastive CTC loss on bounded confusables, 6 phases per epoch.
Phase checkpoints carry the actual optimizer. Do not confuse candidate
training with product qualification.

The two additional epochs completed (1,994,270 examples **per branch**;
5,982,810 augmented examples in total). The path-neutral
[epoch-one training and development provenance](reproduction-epoch1.json)
records the actual checkpoint/optimizer ancestry, retired phases, original
failed wrapper evidence, and frozen 8,192-row public development results.
This is selection evidence, not an independent final-set audit or a shipped
model. Exact closed top-1 was 7,325/8,192 (89.42%), versus the installed
reference 7,286 and the FUTO comparator 7,436. Paired wins/losses were
74/35 against installed and 218/329 against FUTO. Do not interpret
8,065/8,192 literal candidate-union coverage as top-1 accuracy.
No model weights, corpus rows, individual predictions, or private paths are
in the provenance document. The source-map hashes refer to the immutable
original training-source commit, not this subsequent documentation change.
The listed compact32, historical ancestry, native beam/export and complete
from-raw recreation gaps remain open.

Source in src retains the actual historical relative hierarchy. Python
3.14.10, PyTorch 2.16.0, NumPy 2.6.0 were present on the training host.
The source selects CUDA and deterministic algorithms with warn-only CTC
(the recipe does not promise bit-identical GPU results across systems).
A separate exact native CTC margin library is required; its C++ source
is included but its native build ABI/flags still need end-to-end proof.
This local entry is not the normal resource-admitted managed runner.
Only start after confirming memory/VRAM and private output ownership.

## Exact projected-input experiment
    python -B training/reproduce.py stage-sources /path/to/public-projection
    python -B training/reproduce.py verify /path/to/public-projection

Supply only the listed exact bytes (train-inputs.json); large generated
inputs have hashes, not automatic download links. phase0-binding.json
records the prior authenticated frozen checkpoint and geometry/shape
receipts. Given exact binding files in a separate directory, phase zero
can be reproduced with the historical affinity:

    taskset -c 8-9 python -B training/reproduce.py run-augmented /work/public --binding /work/binding-phase0 --output /work/phase0 --phase 0

The projection, binding and fresh phase output must be siblings. For each later
phase pass the immediately previous output and a fresh binding/output, for
example --phase 1 --previous /work/phase0 --binding /work/binding-phase1
--output /work/phase1. Continuation checks the actual prior receipt and
checkpoint/shape hashes, then the unchanged trainer verifies optimizer, frozen
base, global roster and phase boundaries. The entry is not yet actual-tested.
The FUTO source metadata records original raw download URLs, checksums
and split filtering. All eight exact raw TRAIN shards are now authenticated
against the immutable official parquet revision; use immutable_url and verify
size/SHA before converting. Do not substitute a newer revision.
Exact compact32 producer is not yet recovered. Exact older C and E source
ancestry and actual training receipts are now pinned in ancestry/training-chain.json.
These historical trainers are reference sources, not a permission to retrain on
held examples; their raw context loader must be given only properly projected
TRAIN data in a future verified from-scratch entry. Exact corpus projection source and attribution are preserved separately from the
trainer; only its authenticated TRAIN outputs should enter training. The exact
legacy native open-beam source and full quantization/evaluation entry remain to
be recovered or replaced with a genuinely qualified equivalent. FP32 ONNX
export source is present under export/, with synthetic native parity fixture
creation; its actual package/toolchain and parity are still pending. Accordingly, the
projected-input verifier is useful now, but do not advertise a complete
from-scratch recreation or finished candidate until these gaps close.
