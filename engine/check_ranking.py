"""Compare two engine/probe.cpp builds from the repo root on synthetic input."""
import random
import statistics
import subprocess
import sys


def cases():
    yield from ("0 _ on my", "3 way on my", "0 _ on my", "2 keyboard",
                "2 communication", "2 internationalization", "1 keybaord on my")
    rng = random.Random(716)
    for n in range(3, 26):
        word = ''.join(rng.choices('abcdefghijklmnopqrstuvwxyz', k=n))
        typo = word[1] + word[0] + word[2:]
        yield f'2 {word}'
        yield f'3 {word} on my'
        yield f'2 {word}'
        yield f'1 {typo} on my'
        yield f'0 {typo} on my'
        yield f'1 {typo} on my'
        yield f'0 {word[:3]} on my'
        yield '0 _ on my'
        yield '0 _'


def run(probe, data):
    output = subprocess.check_output([probe], input=data, text=True)
    rows = [line.rsplit('\t', 1) for line in output.splitlines()]
    assert len(rows) == sum(not line.startswith('3 ') for line in data.splitlines())
    for mode in ('2 ', '0 _'):
        times = [float(ms) for row, ms in rows if row.startswith(mode)]
        print(probe, repr(mode), 'median ms', statistics.median(times))
    return [row for row, ms in rows]


if __name__ == '__main__':
    data = '\n'.join(cases()) + '\n'
    before, after = (run(probe, data) for probe in sys.argv[1:])
    for a, b in zip(before, after):
        assert a == b, (a, b)
    print(len(before), 'matching rankings and printed scores')
