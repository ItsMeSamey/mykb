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
Path('app/src/main/assets/spoken.txt').write_text('\n'.join(words)+'\n')
