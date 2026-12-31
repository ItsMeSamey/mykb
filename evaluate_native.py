"""Replay public test inputs through engine/probe.cpp. Report aggregates only."""
import argparse
import bz2
from collections import Counter
import tempfile
import hashlib
from pathlib import Path
import random
import re
import struct
import subprocess

import numpy as np

from joint_data import WORD, futo


def sentences(path, split, extra=None, vocab=None):
    with bz2.open(path, 'rt', encoding='utf8') as lines:
        for line in lines:
            words = WORD.findall(line.split('\t')[2].lower().replace('’', "'"))
            if len(words) < 2:
                continue
            digest = hashlib.sha256(' '.join(words).encode()).digest()
            bucket = int.from_bytes(digest[:2], 'little') % 100
            if extra is not None and bucket >= 2:
                extra.update(w for w in words if 6 <= len(w) <= 20 and w.isalpha() and w not in vocab)
            if bucket == split:
                yield ' '.join(words[-4:-1]), words[-1]


def sample(rows, count):
    rng = random.Random(44)
    result = []
    for i, row in enumerate(rows):
        if i < count:
            result.append(row)
        else:
            j = rng.randrange(i + 1)
            if j < count:
                result[j] = row
    return result


def fixtures(args, extra, vocab):
    for word, _, trace in sample(futo(args.swipes), args.count):
        yield 'swipe', word, '4 _ ' + ' '.join(map(str, trace.tolist()))
    for ctx, word in sample(sentences(args.sentences, int(args.split == 'dev'), extra, vocab), args.count):
        yield 'next', word, '0 _ ' + ctx
        # One deterministic interior adjacent transposition per eligible word.
        for i in range(1, len(word)-2):
            if word[i] != word[i+1]:
                typo = word[:i] + word[i:i+2][::-1] + word[i+2:]
                yield 'typo', word, '1 ' + typo + ' ' + ctx
                break


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('probe', type=Path)
    parser.add_argument('bank', type=Path)
    parser.add_argument('swipes', type=Path)
    parser.add_argument('sentences', type=Path)
    parser.add_argument('--split', choices=['dev', 'test'], default='test',
                        help='Tatoeba split 1 or 0. Supply the corresponding FUTO file.')
    parser.add_argument('--count', type=int, default=2048)
    parser.add_argument('--reference', type=Path, default=Path('models/keyboard-model-v1'))
    parser.add_argument('--compare', nargs=2, type=Path, metavar=('PROBE', 'BANK'),
                        help='replay identical cases and count changed predictions')
    parser.add_argument('--extend-v1', action='store_true',
                        help='compare V1 against an in-memory training-split vocabulary extension')
    parser.add_argument('--fallback', action='store_true',
                        help='with --extend-v1, protect the first two choices and only change swipe slot three')
    parser.add_argument('--require-no-loss', action='store_true',
                        help='fail if any prior top-one or top-three success is lost')
    parser.add_argument('--require-parity', action='store_true',
                        help='fail on differences in rankings or printed scores')
    args = parser.parse_args()
    if args.fallback and not args.extend_v1:
        parser.error('--fallback needs --extend-v1')
    if args.require_no_loss and not (args.compare or args.extend_v1):
        parser.error('--require-no-loss needs a comparison')
    if args.require_parity and not args.compare:
        parser.error('--require-parity needs --compare')
    with (args.reference / 'words.bin').open('rb') as source:
        count, size = struct.unpack('<II', source.read(8))
        vocab = set(source.read(size).decode().splitlines())
        if len(vocab) != count:
            raise ValueError('invalid reference vocabulary')
    if args.extend_v1 and (args.compare or args.split != 'dev' or args.reference.resolve() != args.bank.resolve()):
        parser.error('--extend-v1 requires --split dev and the reference bank without --compare')
    extra = Counter() if args.extend_v1 else None
    cases = list(fixtures(args, extra, vocab))
    if not cases or not any(task == 'next' for task, _, _ in cases) or cases[0][0] != 'swipe':
        raise ValueError('need swipe and sentence cases')
    print('sentence split', args.split)
    print('fixtures', hashlib.sha256(repr(cases).encode()).hexdigest(), flush=True)
    baseline = replay(args.probe, args.bank, cases, vocab)
    if args.extend_v1 or args.compare:
        if args.extend_v1:
            words = [w for w, n in extra.most_common(4096) if n >= 3]
            if not words:
                raise ValueError('no additional vocabulary')
            data = ''.join(w+'\n' for w in words).encode()
            print('extra words', len(words), hashlib.sha256(data).hexdigest())
            with tempfile.TemporaryDirectory() as directory:
                path = Path(directory) / 'words.txt'
                path.write_bytes(data)
                options = [path, '--fallback'] if args.fallback else [path]
                candidate = replay(args.probe, args.bank, cases, vocab, *options)
                if args.fallback:
                    for (task, _, _), a, b in zip(cases, baseline, candidate, strict=True):
                        if (task == 'swipe' and a.split()[:4] != b.split()[:4]) or (task != 'swipe' and a != b):
                            raise SystemExit('fallback changed a protected prediction')
        else:
            candidate = replay(*args.compare, cases, vocab)
        if args.require_parity and candidate != baseline:
            raise SystemExit('native output mismatch')
        lost = False
        for task in ('swipe', 'next', 'typo'):
            pairs = [(a, b, word) for (kind, word, _), a, b in
                     zip(cases, baseline, candidate, strict=True) if kind == task]
            for k in (1, 3):
                changes = [(word in a.split()[::2][:k], word in b.split()[::2][:k])
                           for a, b, word in pairs]
                gains = changes.count((False, True))
                losses = changes.count((True, False))
                lost |= losses > 0
                print(f'{task} top{k} n={len(pairs)} gains={gains} losses={losses}')
        if args.require_no_loss and lost:
            raise SystemExit('lost a previously correct prediction')


def replay(probe, bank, cases, vocab, *options):
    print('probe', probe, 'bank', bank, flush=True)
    output = subprocess.run([probe.resolve(), bank, *options], check=True, text=True,
                            input=''.join(line+'\n' for _, _, line in cases),
                            stdout=subprocess.PIPE).stdout.splitlines()
    predictions = []
    groups = {}
    for (task, word, line), result in zip(cases, output, strict=True):
        echo, hits, ms = result.split('\t')
        if echo != ('4 _' if task == 'swipe' else line):
            raise ValueError('probe protocol mismatch')
        fields = hits.split()
        if (len(fields) % 2 or not np.isfinite(float(ms)) or float(ms) < 0
                or any(not np.isfinite(float(score)) for score in fields[1::2])):
            raise ValueError('invalid probe result')
        predictions.append(hits)
        best = fields[::2]
        membership = ' in-ref' if word in vocab else ' out-ref'
        tags = [task, task + membership]
        if task == 'swipe':
            if len(word) >= 10:
                tags.extend(['swipe long', 'long' + membership])
            if re.search(r'(.)\1', word):
                tags.extend(['swipe double', 'double' + membership])
        for tag in tags:
            groups.setdefault(tag, []).append((word in best[:1], word in best[:3], float(ms)))
    print('predictions', hashlib.sha256('\n'.join(predictions).encode()).hexdigest())
    print('task             n   top1%   top3%   p50ms   p95ms')
    for tag, rows in sorted(groups.items()):
        a, b, ms = np.asarray(rows).T
        print(f'{tag:14} {len(rows):4} {100*a.mean():7.2f} {100*b.mean():7.2f}'
              f' {np.median(ms):7.3f} {np.percentile(ms,95):7.3f}')
    return predictions


if __name__ == '__main__':
    main()
