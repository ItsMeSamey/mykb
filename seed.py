import re
from urllib.request import urlopen
from pathlib import Path

out = Path('app/src/main/assets/books.txt')
with out.open('w') as f:
    for id in (11, 55, 1661, 1342):
        text = urlopen(f'https://www.gutenberg.org/cache/epub/{id}/pg{id}.txt').read().decode('utf8')
        body = text.split('*** START OF')[1].split('***', 1)[1].split('*** END OF')[0]
        for sentence in re.split('[.!?]+', body.lower().replace('’', "'")):
            words = re.findall("[a-z]+(?:'[a-z]+)?", sentence)
            if words:
                print(*words, file=f)

from collections import Counter, defaultdict
counts = defaultdict(Counter)
for line in out.read_text().splitlines():
    a, b = '', '^'
    for w in line.split():
        counts['*'][w] += 1
        counts[b][w] += 1
        if a:
            counts[a+' '+b][w] += 1
        a, b = b, w
with out.with_name('counts.tsv').open('w') as f:
    for key, words in counts.items():
        for w, n in words.most_common(12000 if key == '*' else 20):
            if n >= (3 if ' ' in key else 2):
                print(key, w, n, sep='\t', file=f)
out.unlink()
