"""Exercise native in-memory learning without exposing a gesture's target."""
from pathlib import Path
import subprocess
import sys

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from joint_data import jitter


def check(probe, bank):
    words = ['quizzletown', 'glimmerbookkeeper', 'hoppenheimer', 'tessellaberry']
    rng = np.random.default_rng(410)
    targets = [word for word in words for _ in range(12)]
    gestures = ['4 _ ' + ' '.join(map(str, jitter(word, rng))) for word in targets]
    data = gestures + ['3 ' + word for word in words] + gestures
    results = subprocess.check_output([probe, bank], text=True,
                                      input='\n'.join(data) + '\n').splitlines()
    hits = []
    for row in results:
        echo, ranked, _ = row.split('\t')
        assert echo == '4 _'
        hits.append(ranked.split()[::2])
    assert len(hits) == 2 * len(targets)
    before, after = hits[:len(targets)], hits[len(targets):]
    assert all(w not in row for w, row in zip(targets, before))
    for word in words:
        wins = sum(row[:1] == [word] for w, row in zip(targets, after) if w == word)
        print(word, wins, '/ 12 after learning')
        assert wins >= 9, (word, wins)


if __name__ == '__main__':
    check(*sys.argv[1:])
