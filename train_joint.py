"""Fine-tune all keyboard heads in each optimizer step. See TRAINING.md."""
import argparse
import itertools
import json
from pathlib import Path
import random
import struct

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

from train_channels import LM, N, Tower, assets, device, emit, features, stroke, tokens
from joint_data import corpus, futo, history, jitter, reservoir


def read_names(f):
    count, size = struct.unpack('<II', f.read(8))
    names = f.read(size).decode().splitlines()
    if len(names) != count:
        raise ValueError('invalid vocabulary length')
    return names


def read_layers(f, *modules):
    with torch.no_grad():
        for module in modules:
            for param in module.parameters():
                flat = np.fromfile(f, '<f4', param.numel())
                param.copy_(torch.from_numpy(flat).view_as(param))
    if f.read(1):
        raise ValueError('unexpected trailing weights')


def token_batch(names):
    return torch.tensor([tokens(w) for w in names], device=device)


class Joint(nn.Module):
    def __init__(self, source):
        super().__init__()
        self.source = source
        with (source/'context.bin').open('rb') as f:
            self.vocab = read_names(f)
            self.ids = {w: i for i, w in enumerate(self.vocab)}
            self.lm = LM(len(self.vocab))
            read_layers(f, self.lm)
        self.key, self.typed = Tower(N), Tower(N)
        with (source/'letters.bin').open('rb') as f:
            read_layers(f, self.key, self.typed)
        self.gesture = Tower(127)
        self.gesture.blocks = nn.Sequential(nn.Linear(127,512), nn.ReLU(), nn.Linear(512,384),
                                            nn.ReLU(), nn.Linear(384,256), nn.ReLU(), nn.Linear(256,64))
        with (source/'trace.bin').open('rb') as f:
            read_layers(f, self.gesture)
        with (source/'words.bin').open('rb') as f:
            self.names = read_names(f)
            self.prior = np.fromfile(f, '<f4', len(self.names))
        self.to(device)

    def contexts(self, pairs):
        return torch.tensor([([0]*3 + [self.ids.get(w,1) for w in ctx])[-3:]
                             for ctx, _ in pairs], device=device)

    def queries(self, examples):
        prefix, typo, swipe = examples
        return (self.typed(features(token_batch(prefix), [1,0])),
                self.typed(features(token_batch(typo), [0,1])),
                self.gesture(stroke(torch.as_tensor(np.stack(swipe), device=device))))

    def losses(self, pairs, examples, gold, negatives):
        # Give repeated targets one index. All three retrieval heads update the
        # same spelling encoder, including targets added since the base export.
        labels = list(dict.fromkeys(sum(gold, []) + negatives))
        ids = {w: i for i,w in enumerate(labels)}
        keys = self.key(features(token_batch(labels)))
        language = self.lm(self.contexts(pairs))
        # Mix contextual and spelling evidence on examples with known context.
        lm_indices = torch.tensor([self.ids.get(w,1) for w in labels],device=device)
        prior = language.log_softmax(1)[:,lm_indices].masked_fill(lm_indices==1,-13.)
        losses = {}
        for task, query, words in zip(('prefix','correction','swipe'), self.queries(examples), gold):
            target = torch.tensor([ids[w] for w in words], device=device)
            scores = (query @ keys.T)*40
            if task != 'swipe':
                matching = torch.tensor([w == y for (_,w),y in zip(pairs,words)],device=device)
                scores = scores + matching[:,None] * prior
            losses[task] = F.cross_entropy(scores,target)
        target = torch.tensor([self.ids[w] for _,w in pairs], device=device)
        losses['next'] = F.cross_entropy(language, target)
        return losses

    @torch.no_grad()
    def bank(self):
        for i in range(0, len(self.names), 512):
            yield (self.key(features(token_batch(self.names[i:i+512]))) * 127).round().char()

    @torch.no_grad()
    def evaluate(self, batch):
        self.eval()
        pairs, examples, gold, _ = batch
        logits = self.lm(self.contexts(pairs))
        truth = torch.tensor([self.ids[w] for _,w in pairs], device=device)
        result = {'next_nll': F.cross_entropy(logits,truth).item(),
                  'next': (logits.argmax(1)==truth).float().mean().item()}
        # Same public bank as inference, plus open-set labels embedded on demand.
        labels = list(dict.fromkeys(self.names + sum(gold, [])))
        extra = labels[len(self.names):]
        vectors = torch.cat(list(self.bank())).float()/127
        if extra:
            vectors = torch.cat([vectors, self.key(features(token_batch(extra)))])
        freq = torch.as_tensor(np.pad(self.prior,(0,len(extra))), device=device)
        for task, query, words in zip(('prefix','correction','swipe'), self.queries(examples), gold):
            indices = torch.cat([(40*(q @ vectors.T)+freq).argmax(1) for q in query.split(32)])
            result[task] = sum(labels[i]==w for i,w in zip(indices.tolist(), words))/len(words)
        return result

    @torch.no_grad()
    def export(self, dest):
        self.eval()
        dest.mkdir(parents=True, exist_ok=False)
        for name, modules in [('context',[self.lm]), ('letters',[self.key,self.typed]),
                              ('trace',[self.gesture]), ('words',[])]:
            with (dest/(name+'.bin')).open('wb') as f:
                if name in ('context','words'):
                    names = self.vocab if name=='context' else self.names
                    raw = ('\n'.join(names)+'\n').encode()
                    f.write(struct.pack('<II', len(names), len(raw))+raw)
                for module in modules:
                    for tensor in module.parameters():
                        emit(f, tensor)
                if name=='words':
                    f.write(self.prior.tobytes())
                    for rows in self.bank():
                        f.write(rows.cpu().numpy().tobytes())
        (dest/'fusion.bin').write_bytes((self.source/'fusion.bin').read_bytes())


def corrupt(word, rng):
    i = rng.randrange(len(word)-1)
    c = rng.choice('abcdefghijklmnopqrstuvwxyz'.replace(word[i],''))
    edit = rng.choice(('delete','insert','replace','swap'))
    if edit == 'swap' and word[i]!=word[i+1]:
        return word[:i]+word[i+1]+word[i]+word[i+2:]
    if edit == 'insert':
        return word[:i]+c+word[i:]
    return word[:i]+('' if edit=='delete' else c)+word[i+1:]


def batch(size, pairs, spellings, errors, real, rng, noise, contextual=True):
    language = rng.choices(pairs, k=size)
    words = rng.choices(spellings, k=size)
    if contextual:
        for i in range(size//2,size):
            word = language[i][1]
            if word.isalpha() and 3 <= len(word) <= 20:
                words[i] = word
    prefixes = [w[:rng.randint(1,len(w)-1)] for w in words]
    edits = [(corrupt(w,rng), w) for w in words]
    if errors:
        edits[:size//4] = rng.choices(errors, k=size//4)
    swipes = [(w,'',jitter(w,noise)) for w in words]
    if real:
        n = 3*size//4
        swipes[:n] = rng.choices(real,k=n)
    wrong, corrected = map(list,zip(*edits))
    targets, rejected, paths = map(list,zip(*swipes))
    return (language, (prefixes,wrong,paths), (words,corrected,targets),
            [w for w in rejected if w] + rng.choices(spellings, k=2*size))


def replay(path, limit, rng, known):
    from picoagent.adaptive_memory import AdaptiveMemory
    memory = AdaptiveMemory(max_order=3)
    words, edits, swipes, contexts = [], [], [], []
    for kind, row in reservoir(history(path), limit, rng):
        if kind == 'feedback':
            edits.append(row)
            continue
        if kind == 'swipe':
            swipes.append(row)
            continue
        context, word, typo = row
        words.append(word)
        if typo:
            edits.append((typo, word))
        if context:
            memory.observe(context, word)
            contexts.append(context)
    # Replay the personal suffix and lexical cue distribution. New spellings
    # also train retrieval even if the deployed LM has no dedicated word ID.
    pairs = []
    for ctx in contexts:
        ranked = [(w,p) for w,p in memory.rank(ctx, require_suffix=True) if w in known]
        if ranked:
            labels, weights = zip(*ranked)
            pairs.append((ctx, rng.choices(labels, weights=weights)[0]))
    return words, edits, swipes, pairs


def run(args):
    torch.set_num_threads(args.threads)
    torch.manual_seed(args.seed)
    rng = random.Random(args.seed)
    noise = np.random.default_rng(args.seed)
    network = Joint(assets)
    train, dev = corpus(args.sentences, args.limit, args.validation*2)
    train = [(ctx,w) for ctx,w in train if w in network.ids]
    dev = [(ctx,w) for ctx,w in dev if w in network.ids]
    swipes = reservoir(itertools.chain.from_iterable(map(futo,args.train)), args.limit, rng)
    held = reservoir(futo(args.dev), args.validation, rng)
    if not held or not swipes:
        raise ValueError('no usable real swipes')
    errors = [tuple(s.split()) for s in (assets/'typos.txt').read_text().splitlines()]
    words = [w for w in network.names if w.isalpha() and 3<=len(w)<=20]
    rng.shuffle(words)
    validation = batch(args.validation, dev, words[:args.validation], [], [], rng, noise, contextual=False)
    validation[1][2][:] = [x for _,_,x in held]
    validation[2][2][:] = [w for w,_,_ in held]
    words = words[args.validation:]
    if args.archive:
        personal, fixes, traces, pairs = replay(args.archive,args.limit,rng,network.ids)
        words.extend(w for w in personal if 3 <= len(w)<=20)
        train.extend(pairs)
        errors.extend(fixes)
        swipes.extend(traces)
    print('records',len(train),len(swipes),'validation',len(dev),len(held),flush=True)
    before = network.evaluate(validation)
    print('before',before,flush=True)
    network.train()
    opt = torch.optim.AdamW([
        {'params':network.key.parameters(),'lr':args.lr/10},
        {'params':network.typed.parameters()},
        {'params':network.gesture.parameters(),'lr':args.lr*2},
        {'params':network.lm.parameters()}], lr=args.lr)
    for step in range(args.steps):
        real = [] if step < args.warmup else swipes
        inputs = batch(args.batch, train, words, errors, real, rng, noise)
        opt.zero_grad(set_to_none=True)
        losses = network.losses(*inputs)
        torch.stack(list(losses.values())).mean().backward()
        torch.nn.utils.clip_grad_norm_(network.parameters(), 1., error_if_nonfinite=True)
        opt.step()
        if step in (0, args.warmup, args.steps-1) or step%100==0:
            print(step, {k:round(v.item(),4) for k,v in losses.items()}, flush=True)
    after = network.evaluate(validation)
    print('after', after, flush=True)
    network.export(args.output)
    (args.output/'metrics.json').write_text(json.dumps({'before':before,'after':after},indent=2)+'\n')


if __name__ == '__main__':
    import os
    os.umask(0o077)
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--sentences',type=Path,required=True)
    parser.add_argument('--train',type=Path,nargs='+',required=True)
    parser.add_argument('--dev',type=Path,required=True)
    parser.add_argument('--archive',type=Path)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('--lr',type=float,default=2e-5)
    for key, default in dict(steps=2000,warmup=250,batch=128,validation=1024,
                             limit=500000,threads=1,seed=701).items():
        parser.add_argument('--'+key,type=int,default=default)
    args = parser.parse_args()
    if not 0 < args.warmup < args.steps or args.batch<4 or args.limit<1 or args.validation<1:
        parser.error('use 0 < warmup < steps, batch >= 4, and positive data sizes')
    if args.dev.resolve() in [p.resolve() for p in args.train] or args.output.exists():
        parser.error('use separate training and development files, and a new output directory')
    run(args)
