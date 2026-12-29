"""Streaming sources for the four keyboard tasks. Never export user text."""
from pathlib import Path
import bz2
import hashlib
import json
import random
import re
import sqlite3
import struct
import zlib

import numpy as np

WORD = re.compile("[a-z]+(?:'[a-z]+)*")
KEYS = {c: (i + (10-len(row))/2, y)
        for y, row in enumerate(("qwertyuiop", "asdfghjkl", "zxcvbnm"))
        for i, c in enumerate(row)}


def jitter(word, rng):
    """Jitter key centers, relative travel times, drift and sample noise."""
    points = np.array([KEYS[c] for c in word if c in KEYS], dtype=float)
    if len(points) < 2:
        raise ValueError("a swipe needs at least two letters")
    points += rng.normal(0, .16, points.shape) + rng.normal(0, .09, 2)
    distances = np.linalg.norm(np.diff(points, axis=0), axis=1)
    intervals = (.04 + .015 * distances) * rng.lognormal(0, .32, len(distances))
    times = np.r_[0, intervals.cumsum()]
    samples = np.linspace(0, times[-1], 32)
    path = np.array([np.interp(samples, times, axis) for axis in points.T])
    path[:, 1:-1] = (path[:, :-2] + 2*path[:, 1:-1] + path[:, 2:]) / 4
    path += rng.normal(0, .025, path.shape)
    return np.r_[path.ravel(), times[-1]].astype('f')


def futo(path):
    """Official FUTO QWERTY JSONL, using only the label and geometry."""
    with path.open('rb') as source:
        for line in source:
            record = json.loads(line)
            word = record['word'].lower()
            if record.get('layout', 'qwerty') not in ('qwerty', 'lithuanian_qwerty', 'spanish'):
                continue
            points = record.get('data')
            if not re.fullmatch('[a-z]{2,20}', word) or not isinstance(points, list) or len(points) < 2:
                continue
            x, y, t = np.array([(p['x'], p['y'], p['t']) for p in points], dtype=float).T
            t -= t[0]
            if not 0 < t[-1] < 8000 or (np.diff(t) < 0).any():
                continue
            at = np.linspace(0, t[-1], 32)
            path32 = np.r_[np.interp(at, t, x)*10-.5, np.interp(at, t, y)*3-.5, t[-1]/1000]
            if np.isfinite(path32).all():
                yield (word, '', path32.astype('f'))


def corpus(path, train_size, dev_size):
    """Keep the original trainer's sentence split, excluding the test partition."""
    train, dev = [], []
    with bz2.open(path, 'rt') as lines:
        for line in lines:
            words = WORD.findall(line.split('\t')[2].lower().replace('’', "'"))
            if len(words) < 2:
                continue
            split = int.from_bytes(hashlib.sha256(' '.join(words).encode()).digest()[:2], 'little') % 100
            if not split:
                continue
            dest, limit = (dev, dev_size) if split == 1 else (train, train_size)
            for i in range(1, len(words)):
                if len(dest) >= limit:
                    break
                dest.append((tuple(words[max(0, i-3):i]), words[i]))
            if len(train) >= train_size and len(dev) >= dev_size:
                break
    if not train or not dev:
        raise ValueError("need training and validation sentences")
    return train, dev


def history(path):
    """Read Qt qCompress chunks in sequence, without checkpoint or model writes."""
    db = sqlite3.connect(Path(path).resolve().as_uri() + '?mode=ro', uri=True)
    try:
        rows = db.execute("SELECT payload FROM history WHERE kind IN ('phone','desktop') ORDER BY id")
        for (blob,) in rows:
            size, = struct.unpack('>I', blob[:4])
            if size > 1 << 20:
                raise ValueError('oversized archive chunk')
            decoder = zlib.decompressobj()
            payload = decoder.decompress(blob[4:], size + 1)
            if not decoder.eof or len(payload) != size or decoder.unused_data:
                raise ValueError('invalid archive chunk')
            for row in payload.decode().splitlines():
                fields = row.lower().replace('’', "'").split('\t')
                if fields[0] == 'feedback' and len(fields) in (4,5):
                    typed, proposed, accepted = fields[1], fields[2], fields[-1]
                    if WORD.fullmatch(typed) and WORD.fullmatch(proposed):
                        if accepted in ('1','true'):
                            yield 'feedback', (typed,proposed)
                        elif accepted in ('0','false'):
                            yield 'feedback', (typed,typed)
                    continue
                if len(fields) != 4:
                    continue
                kind, text, old, metadata = fields
                words = text.split()
                if not words or any(not WORD.fullmatch(w) for w in words):
                    continue
                if kind == 'word':
                    yield kind, (tuple(words[-4:-1]), words[-1], old)
                elif kind == 'swipe' and len(words) == 1:
                    trace = np.asarray(metadata.split(), dtype='f') / 1000
                    if trace.shape == (65,) and np.isfinite(trace).all() and 0 < trace[-1] <= 60:
                        yield kind, (text, old, trace)
    finally:
        db.close()


def reservoir(items, limit, rng: random.Random):
    """Sample a fixed amount of RAM from a potentially 16 GiB archive."""
    batch = []
    for n, item in enumerate(items, 1):
        if n <= limit:
            batch.append(item)
        elif (index := rng.randrange(n)) < limit:
            batch[index] = item
    return batch
