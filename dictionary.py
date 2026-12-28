from pathlib import Path
from urllib.request import urlopen
import re
from math import sqrt

src = 'https://raw.githubusercontent.com/hermitdave/FrequencyWords/master/content/2018/en/en_50k.txt'
data = urlopen(src).read().decode()
words = []
for line in data.splitlines():
    word, count = line.rsplit(' ', 1)
    if re.fullmatch('[a-z]{2,20}', word):
        words.append(f'{word} {max(1, round(sqrt(int(count))/12))}')
    if len(words) == 25000:
        break

# Keep rare dictionary entries behind the ranked conversational vocabulary.
from hashlib import sha256
from collections import defaultdict

def hunspell(name, digest):
    data = urlopen('https://raw.githubusercontent.com/wooorm/dictionaries/main/dictionaries/en/' + name).read()
    if sha256(data).hexdigest() != digest:
        raise ValueError('Review updated SCOWL data and license before rebuilding')
    return data.decode().splitlines()

rules = defaultdict(list)
for line in hunspell('index.aff', '8ae1f19d4840d957728ad90555d5a8dff6cc5c046279c95ff0c00fc0a0136c7b'):
    fields = line.split()
    if len(fields) == 5 and fields[0] == 'SFX' and fields[1] != 'M':
        _, flag, strip, suffix, pattern = fields
        rules[flag].append((strip.replace('0',''), suffix, re.compile(pattern+'$')))
extra = set()
for line in hunspell('index.dic', 'f0b1a234bd178bdd01875b2a392a9647f888b8fe879f79c52aae62c2759b3647')[1:]:
    stem, _, flags = line.partition('/')
    if not re.fullmatch("[a-z]{2,28}", stem):
        continue
    extra.add(stem)
    for flag in flags:
        for strip, suffix, pattern in rules[flag]:
            if pattern.search(stem):
                extra.add(stem.removesuffix(strip)+suffix)
extra.difference_update(line.split()[0] for line in words)
words.extend(word+' 1' for word in sorted(extra))
Path('app/src/main/assets/spoken.txt').write_text('\n'.join(words)+'\n')
