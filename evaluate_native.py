"""Replay public test inputs through engine/probe.cpp. Report aggregates only."""
import argparse
import bz2
import hashlib
from pathlib import Path
import random
import re
import struct
import subprocess

import numpy as np

from joint_data import WORD, futo


def sentences(path, split):
    with bz2.open(path, 'rt', encoding='utf8') as lines:
        for line in lines:
            words = WORD.findall(line.split('\t')[2].lower().replace('’', "'"))
            if len(words) < 2:
                continue
            digest = hashlib.sha256(' '.join(words).encode()).digest()
            if int.from_bytes(digest[:2], 'little') % 100 == split:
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


def fixtures(args):
    for word, _, trace in sample(futo(args.swipes), args.count):
        yield 'swipe', word, '4 _ ' + ' '.join(map(str, trace.tolist()))
    for ctx, word in sample(sentences(args.sentences, int(args.split == 'dev')), args.count):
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
    parser.add_argument('--require-parity', action='store_true',
                        help='fail on differences in rankings or printed scores')
    args = parser.parse_args()
    if args.require_parity and not args.compare:
        parser.error('--require-parity needs --compare')
    with (args.reference / 'words.bin').open('rb') as source:
        count, size = struct.unpack('<II', source.read(8))
        vocab = set(source.read(size).decode().splitlines())
        if len(vocab) != count:
            raise ValueError('invalid reference vocabulary')
    cases = list(fixtures(args))
    if not cases or not any(task == 'next' for task, _, _ in cases) or cases[0][0] != 'swipe':
        raise ValueError('need swipe and sentence cases')
    print('sentence split', args.split)
    print('fixtures', hashlib.sha256(repr(cases).encode()).hexdigest(), flush=True)
    baseline = replay(args.probe, args.bank, cases, vocab)
    if args.compare:
        candidate = replay(*args.compare, cases, vocab)
        if args.require_parity and candidate != baseline:
            raise SystemExit('native output mismatch')
        for task in ('swipe', 'next', 'typo'):
            pairs = [(a, b, word) for (kind, word, _), a, b in
                     zip(cases, baseline, candidate, strict=True) if kind == task]
            for k in (1, 3):
                changes = [(word in a.split()[::2][:k], word in b.split()[::2][:k])
                           for a, b, word in pairs]
                gains = changes.count((False, True))
                losses = changes.count((True, False))
                print(f'{task} top{k} n={len(pairs)} gains={gains} losses={losses}')


def replay(probe, bank, cases, vocab):
    print('probe', probe, 'bank', bank, flush=True)
    output = subprocess.run([probe.resolve(), bank], check=True, text=True,
                            input=''.join(line+'\n' for _, _, line in cases),
                            stdout=subprocess.PIPE).stdout.splitlines()
    predictions = []
    groups = {}
    for (task, word, line), result in zip(cases, output, strict=True):
        echo, hits, ms = result.split('\t')
        if echo != ('4 _' if task == 'swipe' else line):
            raise ValueError('probe protocol mismatch')
        if len(hits.split()) % 2 or not np.isfinite(float(ms)) or float(ms) < 0:
            raise ValueError('invalid probe result')
        predictions.append(hits)
        best = hits.split()[::2]
        membership = ' in-ref' if word in vocab else ' out-ref'
        tags = [task, task + membership]
        if task == 'swipe':
            if len(word) >= 10:
                tags.extend(['swipe long', 'long' + membership])
            if re.search(r'(.)\1', word):
                tags.extend(['swipe double', 'double' + membership])
        for tag in tags:
            groups.setdefault(tag, []).append((word in best[:1], word in best[:3], float(ms)))
    print('task             n   top1%   top3%   p50ms   p95ms')
    for tag, rows in sorted(groups.items()):
        a, b, ms = np.asarray(rows).T
        print(f'{tag:14} {len(rows):4} {100*a.mean():7.2f} {100*b.mean():7.2f}'
              f' {np.median(ms):7.3f} {np.percentile(ms,95):7.3f}')
    return predictions


if __name__ == '__main__':
    main()
