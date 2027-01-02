#!/usr/bin/env python3
"""Public-only MyKB candidate B research trainer. No private archive or product format.
See README.md for staged procedure, exact coverage, evaluation and native-export limits.
"""
from __future__ import annotations
import argparse
import bz2
import collections
import hashlib
import json
import math
import os
from pathlib import Path
import re
import struct
import time
from urllib.parse import urlsplit

import numpy as np
import torch
from torch import nn
from torch.nn import functional as F

FORMAT = "mykb.shared-lexical-b.research.v1"
ARCH = dict(variant="B",char_dim=24,position_dim=8,channels=48,latent=64,key=64,lex_depth=2,
            context_slot=32,context_hidden=128,max_chars=64,gesture_widths=[512,384,256],
            temporal_channels=0,temporal_depth=0,temporal_hidden=0)
LARGE = dict(variant="C",char_dim=48,position_dim=16,channels=96,latent=128,key=64,lex_depth=3,
             context_slot=48,context_hidden=256,max_chars=64,gesture_widths=[],
             temporal_channels=192,temporal_depth=4,temporal_hidden=256)

def architecture(args,previous=None):
    variant=args.variant or (previous["variant"] if previous else "B")
    cfg=dict(previous if previous is not None else (ARCH if variant=="B" else LARGE))
    assert cfg["variant"]==variant
    for name in ("char_dim","position_dim","channels","latent","lex_depth","context_slot","context_hidden",
                 "temporal_channels","temporal_depth","temporal_hidden"):
        v=getattr(args,name,None)
        if v is not None:cfg[name]=v
    if args.gesture_widths is not None:cfg["gesture_widths"]=[int(x)for x in args.gesture_widths.split(",")]
    assert all(4<=cfg[n]<=512 for n in ("char_dim","position_dim","channels","latent","context_slot","context_hidden"))
    assert 1<=cfg["lex_depth"]<=6
    if variant=="B":
        assert 1<=len(cfg["gesture_widths"])<=6 and all(16<=v<=1024 for v in cfg["gesture_widths"])
        assert cfg["temporal_channels"]==cfg["temporal_depth"]==cfg["temporal_hidden"]==0
    else:
        assert not cfg["gesture_widths"] and 16<=cfg["temporal_channels"]<=384 and 1<=cfg["temporal_depth"]<=6 and 16<=cfg["temporal_hidden"]<=1024
    if previous is not None:assert cfg==previous,"architecture cannot change on checkpoint continuation"
    return cfg
ALPHABET = "abcdefghijklmnopqrstuvwxyz'"
WORD = re.compile(r"[a-z]+(?:'[a-z]+)*")
KEYS = {c: (i+(10-len(row))/2., float(y))
        for y,row in enumerate(("qwertyuiop","asdfghjkl","zxcvbnm")) for i,c in enumerate(row)}
ROW = np.dtype([("label", "<u4"), ("stroke", "<f4", (65,))], align=False)
STAGES = {"synthetic":1, "real":2, "posttrain":3}
assert ROW.itemsize == 264


def sha(path):
    with Path(path).open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def json_write(path, value):
    path = Path(path)
    tmp = path.with_name(path.name+".pending")
    with tmp.open("x", encoding="utf-8") as f:
        json.dump(value, f, sort_keys=True, indent=2, allow_nan=False)
        f.write("\n"); f.flush(); os.fsync(f.fileno())
    os.replace(tmp, path)


def read_names(f):
    count, length = struct.unpack("<II", f.read(8))
    assert 0 < count <= 1_000_000 and 0 < length <= 64*count+count
    raw = f.read(length)
    assert len(raw)==length
    names=raw.decode("utf-8").splitlines()
    assert len(names)==count==len(set(names))
    return names


def valid_word(w):
    return bool(WORD.fullmatch(w)) and len(w)<=ARCH["max_chars"]


class Vocabulary:
    def __init__(self, words_path, context_path, extra=None, extra_sha=None, extra_source=None, extra_license=None, extra_proof=None, extra_proof_sha=None):
        self.words_path=Path(words_path)
        self.context_path=Path(context_path)
        with self.words_path.open("rb") as f:
            self.words=read_names(f)
            self.priors=np.fromfile(f, "<f4", len(self.words))
            payload=f.read()
        assert len(self.words)==80700 and all(valid_word(w) for w in self.words)
        assert len(payload)==len(self.words)*64 and self.priors.shape==(len(self.words),)
        assert np.isfinite(self.priors).all()
        self.original_count=len(self.words);self.extra=None
        if extra is not None:
            assert re.fullmatch("[0-9a-f]{64}",extra_sha or "") and sha(extra)==extra_sha
            src=urlsplit(extra_source or "")
            assert src.scheme=="https" and src.netloc and extra_license and len(extra_license)<=256
            assert extra_proof is not None and re.fullmatch("[0-9a-f]{64}",extra_proof_sha or "") and sha(extra_proof)==extra_proof_sha
            proof=json.loads(Path(extra_proof).read_text())
            assert proof["format"]=="mykb.public-lexicon-provenance.v1" and proof["lexicon_sha256"]==extra_sha
            assert proof["source"]==extra_source and proof["license"]==extra_license and proof["no_evaluation_labels"] is True
            assert proof["origin"] in ("independent_public_dictionary","public_training_labels_only") and proof["source_revision"]
            if proof["origin"]=="independent_public_dictionary":assert proof["independent_of_futo_train"] is True
            raw=Path(extra).read_text(encoding="utf-8").splitlines()
            assert raw and all(valid_word(w)for w in raw),"extra lexicon must be independently prepared supported labels, no silent truncation"
            added=sorted(set(raw)-set(self.words))
            assert len(self.words)+len(added)<=400000
            self.words+=added;self.priors=np.concatenate([self.priors,np.zeros(len(added),dtype="<f4")])
            self.extra=dict(sha256=extra_sha,public_source=extra_source,license=extra_license,rows=len(raw),unique_added=len(added),prior="zero",provenance_sha256=extra_proof_sha,origin=proof["origin"],source_revision=proof["source_revision"])
        else:assert extra_sha is None and extra_source is None and extra_license is None and extra_proof is None and extra_proof_sha is None
        self.ids={w:i for i,w in enumerate(self.words)}
        with self.context_path.open("rb") as f:
            self.context=read_names(f)
        assert self.context[:2]==["^","?"] and len(self.context)==12288
        assert all(w in self.ids for w in self.context[2:])
        self.ctx_ids={w:i for i,w in enumerate(self.context)}
        self.ctx_bank=np.asarray([self.ids[w] for w in self.context[2:]], dtype="<u4")
        self.groups=collections.defaultdict(list)
        for w in self.words:self.groups[w.replace("'","")].append(w)
        self.fingerprint=dict(words_sha256=sha(self.words_path),context_sha256=sha(self.context_path),
                              word_count=len(self.words),original_word_count=self.original_count,context_count=len(self.context),extra_lexicon=self.extra)
        self.word_array=np.array(self.words,dtype=object)
        self.sorted_words=sorted(self.words)
        self.endpoints=collections.defaultdict(list)
        for w in self.words:
            letters=w.replace("'","")
            self.endpoints[(letters[0],letters[-1],len(letters))].append(w)


def tokens(words, device):
    assert words and all(valid_word(w) for w in words)
    length=max(map(len,words))
    out=np.zeros((len(words),length),np.int64)
    for i,w in enumerate(words):out[i,:len(w)]=[ALPHABET.index(c)+1 for c in w]
    return torch.from_numpy(out).to(device)


def normalized(x):
    return F.normalize(x.float(),dim=-1,eps=1e-12)


def ste_bank(x):
    """Exact export scale, straight-through gradient on trainable bank keys."""
    q=(x.clamp(-1,1)*127).round()/127
    return x+(q-x).detach()


class Lexical(nn.Module):
    def __init__(self,cfg):
        super().__init__()
        self.cfg=cfg;c,p,h=cfg["char_dim"],cfg["position_dim"],cfg["channels"]
        self.char=nn.Embedding(28,c,padding_idx=0)
        self.startpos=nn.Embedding(64,p)
        self.endpos=nn.Embedding(64,p)
        n=c+2*p;blocks=[]
        for _ in range(cfg["lex_depth"]):
            blocks.append(nn.Sequential(nn.Conv1d(n,n,3,padding=1,groups=n),nn.Conv1d(n,h,1),nn.ReLU()))
            n=h
        self.blocks=nn.ModuleList(blocks)
        self.latent=nn.Linear(4*h+1,cfg["latent"])

    def forward(self, x):
        mask=x!=0;n=mask.sum(1)
        assert bool((n>0).all())
        pos=torch.arange(x.shape[1],device=x.device).expand_as(x)
        end=(n[:,None]-1-pos).clamp(0,63)
        y=torch.cat([self.char(x),self.startpos(pos),self.endpos(end)],dim=2)
        m=mask[:,None,:]
        y=(y*mask[:,:,None]).transpose(1,2)
        for block in self.blocks:y=block(y)*m
        mean=y.sum(2)/n[:,None]
        maximum=y.masked_fill(~m,float("-inf")).amax(2)
        first=y[:,:,0]
        last=y.gather(2,(n-1)[:,None,None].expand(-1,self.cfg["channels"],1)).squeeze(2)
        return F.relu(self.latent(torch.cat([mean,maximum,first,last,n[:,None].float()/64],dim=1)))


class Temporal(nn.Module):
    """Larger C: time-aware samples and residual temporal convolutions."""
    def __init__(self,cfg):
        super().__init__();h=cfg["temporal_channels"]
        self.stem=nn.Conv1d(6,h,5,padding=2)
        self.blocks=nn.ModuleList(nn.Conv1d(h,h,3,padding=1)for _ in range(cfg["temporal_depth"]))
        self.out=nn.Sequential(nn.Linear(4*h+1,cfg["temporal_hidden"]),nn.ReLU(),nn.Linear(cfg["temporal_hidden"],64))
    def forward(self,x):
        a=x[:,:32]/5-.9;b=x[:,32:64]-1
        dx=F.pad(a[:,1:]-a[:,:-1],(1,0));dy=F.pad(b[:,1:]-b[:,:-1],(1,0))
        t=torch.linspace(0,1,32,device=x.device,dtype=x.dtype).expand_as(a)
        duration=torch.log1p(x[:,64:]);d=duration.expand_as(a)
        y=F.relu(self.stem(torch.stack([a,b,dx,dy,t,d],dim=1)))
        for block in self.blocks:y=F.relu(y+block(y))
        return self.out(torch.cat([y.mean(2),y.amax(2),y[:,:,0],y[:,:,-1],duration],dim=1))


class SharedB(nn.Module):
    def __init__(self, context_count, cfg=None):
        super().__init__()
        cfg=dict(ARCH if cfg is None else cfg);self.cfg=cfg
        self.lex=Lexical(cfg)
        self.key=nn.Linear(cfg["latent"],64)
        self.prefix=nn.Linear(cfg["latent"],64)
        self.correction=nn.Linear(cfg["latent"],64)
        if cfg["variant"]=="B":
            layers=[];sizes=[127]+cfg["gesture_widths"]+[64]
            for i,(a,b) in enumerate(zip(sizes,sizes[1:])):
                layers.append(nn.Linear(a,b))
                if i<len(sizes)-2:layers.append(nn.ReLU())
            self.gesture=nn.Sequential(*layers)
        else:self.gesture=Temporal(cfg)
        slot=cfg["context_slot"]
        self.context_project=nn.Linear(64,slot)
        self.context_special=nn.Embedding(2,slot)
        self.context_head=nn.Sequential(nn.Linear(3*slot,cfg["context_hidden"]),nn.ReLU(),nn.Linear(cfg["context_hidden"],64))
        self.context_bias=nn.Parameter(torch.zeros(context_count-2))
        self.retrieval_log_scale=nn.Parameter(torch.tensor(math.log(40.)))
        self.context_log_scale=nn.Parameter(torch.tensor(math.log(30.)))

    def key_words(self, words):
        return normalized(self.key(self.lex(tokens(words,self.key.weight.device))))

    def typed_words(self, prefix, correction):
        x=self.lex(tokens(prefix+correction,self.key.weight.device))
        n=len(prefix)
        return normalized(self.prefix(x[:n])),normalized(self.correction(x[n:]))

    def gesture_query(self, x):
        if self.cfg["variant"]=="C":return normalized(self.gesture(x))
        # Original deployed 65→127 transform, x/y samples not interleaved.
        a=x[:,:32]/5-.9;b=x[:,32:64]-1
        y=torch.cat([a,b,x[:,64:],a[:,1:]-a[:,:-1],b[:,1:]-b[:,:-1]],dim=1)
        return normalized(self.gesture(y))

    def context_query(self, histories, vocab, fixed_bank=None):
        device=self.key.weight.device
        ids=torch.as_tensor(histories,dtype=torch.long,device=device)
        unique, inv=ids.unique(sorted=True,return_inverse=True)
        values=unique.tolist()
        lexical=[v for v in values if v>=2]
        # Construct slots by differentiable concatenation, never copy a
        # detached lexical tensor into context output.
        specials=[v for v in values if v<2]
        parts=[]
        if specials:parts.append(self.context_special(torch.tensor(specials,device=device)))
        if lexical:
            if fixed_bank is None:
                vec=ste_bank(self.key_words([vocab.context[v] for v in lexical]))
            else:
                ix=torch.as_tensor(vocab.ctx_bank[np.asarray(lexical)-2].astype("int64"),device=device)
                vec=fixed_bank[ix]
            parts.append(self.context_project(vec))
        stack=torch.cat(parts,dim=0)
        assert len(stack)==len(values)
        return normalized(self.context_head(stack[inv].reshape(-1,3*self.cfg["context_slot"])))

    def retrieval_scale(self):return self.retrieval_log_scale.clamp(0,math.log(100.)).exp()
    def context_scale(self):return self.context_log_scale.clamp(0,math.log(100.)).exp()


def init_gesture(model, path):
    """Optional exact existing public v1 gesture layer layout. No private checkpoint."""
    assert model.cfg["variant"]=="B" and model.cfg["gesture_widths"]==[512,384,256]
    with Path(path).open("rb") as f, torch.no_grad():
        for param in model.gesture.parameters():
            data=np.fromfile(f,"<f4",param.numel())
            assert data.size==param.numel() and np.isfinite(data).all()
            param.copy_(torch.from_numpy(data).view_as(param))
        assert not f.read(1)


def procedural(word,rng):
    """Curve/dwell/drift, monotonic real timing, all lexical labels.
    Apostrophes are not physical swipe keys; one-letter is stationary dwell.
    """
    letters=word.replace("'","")
    assert letters and all(c in KEYS for c in letters)
    centres=np.array([KEYS[c] for c in letters],dtype=float)
    centres+=rng.normal(0,float(rng.uniform(.05,.23)),centres.shape)+rng.normal(0,.08,2)
    if len(centres)==1:
        duration=float(rng.uniform(.045,.17))
        grid=np.linspace(0,duration,32)
        path=centres[0]+rng.normal(0,.035,(32,2))
    else:
        points=[centres[0]];times=[0.];total=0.
        for i,(a,b) in enumerate(zip(centres,centres[1:])):
            v=b-a;dist=float(np.linalg.norm(v))
            repeat=letters[i]==letters[i+1]
            travel=(.035+.018*dist)*float(rng.lognormal(0,.38))
            if repeat and rng.random()<.55:travel=max(travel,.055)
            normal=np.array([-v[1],v[0]])/(dist+1e-6)
            bend=normal*float(rng.normal(0,.12))+rng.normal(0,.035,2) if rng.random()<.8 else np.zeros(2)
            if repeat:bend+=rng.normal(0,.10,2)
            mid=(a+b)/2+bend
            overshoot=dist>.4 and rng.random()<.24
            for t in (.25,.5,.75):
                points.append((1-t)**2*a+2*t*(1-t)*mid+t*t*b)
                times.append(total+travel*t)
            if overshoot:
                points.append(b+v/dist*float(rng.uniform(.05,.24))+rng.normal(0,.035,2));times.append(total+travel*.89)
            points.append(b);times.append(total+travel)
            total+=travel
            if (repeat and rng.random()<.55) or rng.random()<.22:
                total+=float(rng.uniform(.012,.085))
                points.append(b+rng.normal(0,.025,2));times.append(total)
        duration=total
        grid=np.linspace(0,duration,32)
        points=np.asarray(points)
        path=np.column_stack([np.interp(grid,times,points[:,i]) for i in range(2)])
        path+=rng.normal(0,float(rng.choice([0.,.015,.035,.05])),path.shape)+np.linspace(0,1,32)[:,None]*rng.normal(0,.08,2)
    row=np.r_[path[:,0],path[:,1],duration].astype(np.float32)
    assert row.shape==(65,) and np.isfinite(row).all() and 0<row[-1]<=60
    return row


def corrupt(w,rng):
    pos=int(rng.integers(len(w)))
    alt=ALPHABET[:26].replace(w[pos],"")
    c=alt[int(rng.integers(len(alt)))]
    modes=["replace","insert"]
    if len(w)>1:modes+=["delete","swap"]
    if len(w)>=64:modes.remove("insert")
    op=modes[int(rng.integers(len(modes)))]
    if op=="replace":out=w[:pos]+c+w[pos+1:]
    elif op=="insert":out=w[:pos]+c+w[pos:]
    elif op=="delete":out=w[:pos]+w[pos+1:]
    else:
        pos=min(pos,len(w)-2);out=w[:pos]+w[pos+1]+w[pos]+w[pos+2:]
    # Keep actual typed alphabets valid; avoid fabricated punctuation keys
    # or empty/syntax-invalid one-letter queries.
    if not valid_word(out) or out==w:
        out=w[:pos]+c+w[pos+1:]
        if not valid_word(out):out=w.replace("'","")
        if out==w:out=(c+w[1:]) if len(w)>1 else c
    assert valid_word(out)
    return out


def variant_rng(seed,epoch,variant,word):
    # Stable per word, independent of sorted bank, batch size and B/C width.
    raw=hashlib.sha256(f"mykb-public-procedure-v1:{seed}:{epoch}:{variant}:{word}".encode()).digest()
    return np.random.default_rng(np.frombuffer(raw,dtype="<u4").copy())


def seeded(seed,stage,epoch,shard,offset=0,stream=0):
    return np.random.default_rng(np.random.SeedSequence([seed,stage,epoch,shard,offset,stream]))


class Shard:
    def __init__(self,path,allowed):
        self.path=Path(path).resolve(strict=True)
        m=re.fullmatch(r"(swipe-\d+)-(train|validation|test|audit)-[a-zA-Z0-9_.-]+\.bin",self.path.name)
        assert m and m[2] in allowed,self.path
        self.split=m[2];config=m[1]
        self.meta_path=self.path.with_suffix(".json")
        self.meta=json.loads(self.meta_path.read_text())
        self.names=self.meta["labels"]
        self.count=int(self.meta["accepted"])
        u=urlsplit(self.meta["source_url"])
        assert u.scheme=="https" and u.netloc=="huggingface.co" and u.path.startswith("/datasets/futo-org/swipe.futo.org/")
        if self.split=="audit":
            assert self.meta.get("audit_only") is True and any(f"/{config}/{sp}/" in u.path for sp in ("validation","test"))
        else:
            assert self.meta.get("audit_only",False) is False and f"/{config}/{self.split}/" in u.path
        assert self.meta["format"]=="u32 local word index + float32[65], little endian"
        assert 0<self.count and self.path.stat().st_size==264*self.count
        assert len(set(self.names))==len(self.names) and all(valid_word(w) for w in self.names)
        assert all(sum(c!="'" for c in w)>=2 for w in self.names)
        assert re.fullmatch("[0-9a-f]{64}",self.meta["source_sha256"])
        assert self.meta["audit_rule"].startswith("validation sessions SHA256(mykb-public-audit-v1:")
        self.identity=dict(name=self.path.name,split=self.split,count=self.count,
                           compact_sha256=sha(self.path),metadata_sha256=sha(self.meta_path),
                           public_source_sha256=self.meta["source_sha256"],public_source_url=self.meta["source_url"])
        self.data=np.memmap(self.path,mode="r",dtype=ROW,shape=(self.count,))

    def batch(self,indices):
        rows=self.data[indices]
        ix=rows["label"]
        assert (ix<len(self.names)).all()
        x=np.array(rows["stroke"],dtype=np.float32,copy=True)
        assert x.shape==(len(ix),65) and np.isfinite(x).all() and ((x[:,64]>0)&(x[:,64]<=60)).all()
        return [self.names[int(i)]for i in ix],x


class ContextData:
    """Exact public Tatoeba TSV.bz2, same sentence hash split as legacy.
    Train/dev only; never expose split0 in any training or selection.
    """
    def __init__(self,path,expected_sha,vocab,limit,dev_limit):
        self.path=Path(path).resolve(strict=True)
        assert self.path.suffix==".bz2" and re.fullmatch("[0-9a-f]{64}",expected_sha) and limit>0 and dev_limit>0
        assert sha(self.path)==expected_sha
        self.identity=dict(sha256=expected_sha,limit=limit,dev_limit=dev_limit,
                           public_source="https://downloads.tatoeba.org/exports/per_language/eng/eng_sentences.tsv.bz2",
                           split="SHA256(normalized sentence)[0:2] LE modulo100; 0 untouched/1 dev/else train")
        self.train=[];self.dev=[]
        with bz2.open(self.path,"rt",encoding="utf-8",errors="strict") as f:
            for line in f:
                cols=line.rstrip("\n").split("\t",2)
                if len(cols)<3 or cols[1] not in ("eng","en"):continue
                words=WORD.findall(cols[2].lower().replace("’","'"))
                if len(words)<2:continue
                split=int.from_bytes(hashlib.sha256(" ".join(words).encode()).digest()[:2],"little")%100
                if split==0:continue
                dest,max_n=(self.dev,dev_limit) if split==1 else (self.train,limit)
                ids=[vocab.ctx_ids.get(w,1) for w in words]
                for i in range(1,len(ids)):
                    if len(dest)>=max_n:break
                    if ids[i]>=2:dest.append((([0]*3+ids[max(0,i-3):i])[-3:],ids[i]))
                if len(self.train)>=limit and len(self.dev)>=dev_limit:break
        assert self.train and self.dev,"no eligible Tatoeba context"
        self.train=np.asarray([h+[y] for h,y in self.train],dtype=np.int64)
        self.dev=np.asarray([h+[y] for h,y in self.dev],dtype=np.int64)
        self.identity.update(actual_train=len(self.train),actual_dev=len(self.dev))


def retrieval_losses(model,vocab,words,traces,rng,negative_count,device,hard_negatives=0):
    prefix=[w[:int(rng.integers(1,len(w)+1))]for w in words]
    # An apostrophe immediately before the cut is not a lexical trailing
    # apostrophe target. Keep the actual prefix's preceding characters.
    prefix=[p.rstrip("'") for p in prefix]
    typo=[w if rng.random()<.15 else corrupt(w,rng) for w in words]
    import bisect
    hard=[]
    if hard_negatives:
        # Ambiguous completions, similar physical start/end+length, and actual
        # single-edit competitors are far harder than random global labels.
        # Fixed total negative budget so memory/latency do not explode.
        targets=set(words)
        for j in rng.permutation(len(words)):
            choices=[]
            w=words[j];p=prefix[j];letters=w.replace("'","")
            lo=bisect.bisect_left(vocab.sorted_words,p)
            hi=bisect.bisect_left(vocab.sorted_words,p+"{")
            if hi>lo:choices.append(vocab.sorted_words[int(rng.integers(lo,hi))])
            nearby=vocab.endpoints.get((letters[0],letters[-1],max(1,len(letters)+int(rng.integers(-1,2)))),[])
            if nearby:choices.append(nearby[int(rng.integers(len(nearby)))])
            if typo[j] in vocab.ids:choices.append(typo[j])
            variant=corrupt(w,rng)
            if variant in vocab.ids:choices.append(variant)
            for candidate in choices:
                if candidate not in targets:
                    targets.add(candidate);hard.append(candidate)
                    if len(hard)>=hard_negatives:break
            if len(hard)>=hard_negatives:break
    random_count=max(0,negative_count-len(hard))
    labels=list(dict.fromkeys(words+hard+vocab.word_array[rng.integers(len(vocab.words),size=random_count)].tolist()))
    # All vocabulary words with identical physical letter path are admitted
    # positive for swipe, not contradictory negatives. Exact typed targets separate.
    labels=list(dict.fromkeys(labels+[alias for w in words for alias in vocab.groups.get(w.replace("'",""),[])]))
    ids={w:i for i,w in enumerate(labels)}
    target=torch.tensor([ids[w] for w in words],device=device)
    keys=ste_bank(model.key_words(labels))
    qp,qt=model.typed_words(prefix,typo)
    qg=model.gesture_query(torch.as_tensor(traces,device=device,dtype=torch.float32))
    pri=torch.tensor([float(vocab.priors[vocab.ids[w]]) if w in vocab.ids else 0. for w in labels],device=device)
    scale=model.retrieval_scale()
    scores=[scale*(q@keys.T)+pri for q in (qp,qt,qg)]
    group_ids={w:i for i,w in enumerate(dict.fromkeys(w.replace("'","")for w in labels))}
    g=torch.tensor([group_ids[w.replace("'","")]for w in labels],device=device)
    positive=g[target,None].eq(g[None,:])
    swipe=(torch.logsumexp(scores[2],dim=1)-torch.logsumexp(scores[2].masked_fill(~positive,float("-inf")),dim=1)).mean()
    return dict(prefix=F.cross_entropy(scores[0],target), correction=F.cross_entropy(scores[1],target),swipe=swipe)


def context_loss(model,vocab,context,rng,batch,negative_count,device):
    rows=context.train[rng.integers(len(context.train),size=batch)]
    labels=np.unique(np.r_[rows[:,3],rng.integers(2,len(vocab.context),size=negative_count)])
    targets=np.searchsorted(labels,rows[:,3])
    bank=ste_bank(model.key_words([vocab.context[int(i)]for i in labels]))
    query=model.context_query(rows[:,:3],vocab)
    ti=torch.as_tensor(labels-2,device=device,dtype=torch.long)
    scores=model.context_scale()*(query@bank.T)+model.context_bias[ti]
    return F.cross_entropy(scores,torch.as_tensor(targets,device=device,dtype=torch.long))


def checkpoint_load(path,expected,vocab,device):
    assert path is not None and re.fullmatch("[0-9a-f]{64}",expected or "")
    assert sha(path)==expected,"checkpoint SHA mismatch"
    # New private local checkpoint, tensor/primitives only; no executable pickle.
    snap=torch.load(path,map_location=device,weights_only=True)
    assert snap["format"]==FORMAT and snap["vocab"]==vocab.fingerprint
    prior_sources={"dadcc3709c27bb05a3fe8ccf08d61c1512749ba24b748688b01d750e8061cad5",
        "eacd91965067edbb82d1597bb20d9acce61b55309dab73e02e9e036b7c7f89f7"}
    current=sha(Path(__file__))
    assert snap["config"]["trainer_source_sha256"]==current or (
        snap["config"]["trainer_source_sha256"] in prior_sources and
        snap["config"]["stage"]=="real" and snap["state"]["complete"]
    ),"unrecognised trainer source/continuation checkpoint"
    assert isinstance(snap["model"],dict) and isinstance(snap["optimizer"],dict)
    return snap


def checkpoint_save(out,model,opt,config,state,vocab,history,context_updates,context_continuous,ancestry,real_seen,all_real_seen):
    path=out/"checkpoint.pt";tmp=out/"checkpoint.pt.pending"
    assert not tmp.exists()
    snap=dict(format=FORMAT,architecture=model.cfg,vocab=vocab.fingerprint,config=config,state=state,
              train_public_real_labels=sorted(real_seen),all_exposed_real_labels=sorted(all_real_seen),
              model=model.state_dict(),optimizer=opt.state_dict(),torch_rng=torch.get_rng_state(),
              cuda_rng=(torch.cuda.get_rng_state(model.key.weight.device) if model.key.weight.is_cuda else None),
              stage_history=history,context_updates=context_updates,context_continuous=context_continuous,
              ancestry=ancestry)
    with tmp.open("xb") as f:torch.save(snap,f);f.flush();os.fsync(f.fileno())
    os.replace(tmp,path)
    digest=sha(path)
    json_write(out/"checkpoint-receipt.json",dict(format=FORMAT,sha256=digest,bytes=path.stat().st_size,
               config=config,cursor=state["cursor"],counters=state["counters"],completed=state["complete"],
               unit_receipts=state["receipts"],context_updates=context_updates,context_continuous=context_continuous,
               train_public_real_labels=len(real_seen),train_public_real_labels_sha256=hashlib.sha256(("\n".join(sorted(real_seen))+"\n").encode()).hexdigest(),
               all_exposed_real_labels=len(all_real_seen),ancestry=ancestry))
    return digest


def default_lr(stage):return {"synthetic":1e-3,"real":2e-4,"posttrain":5e-5}[stage]


def setup(args):
    assert 0<args.threads<=32 and 0<=args.seed<2**32
    assert 256<=args.cuda_budget_mib<=2048
    os.environ.setdefault("CUBLAS_WORKSPACE_CONFIG",":4096:8")
    torch.set_num_threads(args.threads)
    torch.manual_seed(args.seed)
    torch.use_deterministic_algorithms(True)
    vocab=Vocabulary(args.words,args.context_vocab,args.extra_lexicon,args.extra_lexicon_sha,args.extra_lexicon_source,args.extra_lexicon_license,args.extra_lexicon_proof,args.extra_lexicon_proof_sha)
    chosen=args.device
    if chosen=="auto":chosen="cuda" if torch.cuda.is_available() else "cpu"
    device=torch.device("cuda:0" if chosen=="cuda" else chosen)
    if chosen=="cuda":
        assert torch.cuda.is_available(),"CUDA requested but unavailable"
        torch.backends.cuda.matmul.allow_tf32=False
        torch.backends.cudnn.allow_tf32=False
        torch.backends.cudnn.benchmark=False
        torch.backends.cudnn.deterministic=True
        total=torch.cuda.get_device_properties(device).total_memory
        free,_=torch.cuda.mem_get_info(device)
        limit=args.cuda_budget_mib*1024**2
        assert free>=limit+512*1024**2,"CUDA memory headroom insufficient; use CPU or smaller explicit budget"
        torch.cuda.set_per_process_memory_fraction(min(1.,limit/total),device)
        torch.cuda.manual_seed(args.seed)
        torch.cuda.reset_peak_memory_stats(device)
        print(json.dumps(dict(event="cuda_research_allocator_cap",device=torch.cuda.get_device_name(device),total=total,
                              free_at_start=free,allocator_budget_bytes=limit,physical_vram_cap_claim=False),sort_keys=True),flush=True)
    return vocab,device


def load_context(args,vocab):
    if args.context is None:
        assert args.retrieval_only_pilot,"provide public Tatoeba --context/--context-sha or explicitly --retrieval-only-pilot"
        return None
    assert not args.retrieval_only_pilot
    return ContextData(args.context,args.context_sha,vocab,args.context_limit,args.context_dev_limit)


def make_output(path,resume):
    path=Path(path)
    if path.exists():
        assert path.is_dir() and not path.is_symlink()
        # Same output is accepted only for exact checkpoint resume; never
        # overwrite unrelated files or somebody else's experiment.
        assert resume is not None and (path/"checkpoint.pt").resolve()==Path(resume).resolve()
        assert all(p.name in ("checkpoint.pt","checkpoint-receipt.json") for p in path.iterdir())
    else:path.mkdir(parents=True,mode=0o700)
    return path.resolve()


def train(args):
    vocab,device=setup(args);context=load_context(args,vocab)
    stage=args.stage
    assert args.epochs>0 and args.batch>0 and args.negatives>0 and args.context_negatives>0 and args.context_batch>0
    assert args.log_every>0 and args.checkpoint_every>=0 and 4<=args.synthetic_variants<=16
    assert 0<=args.replay_fraction<=1 and args.context_weight>0
    assert 0<=args.hard_negatives<=args.negatives and 1<=args.prefix_weight<=2
    lr=args.lr if args.lr is not None else default_lr(stage)
    assert math.isfinite(lr) and lr>0
    shards=[]
    if stage=="synthetic":
        assert not args.train_shards and args.selection_receipt is None
    elif stage=="real":
        assert args.train_shards and args.selection_receipt is None
        shards=[Shard(p,{"train"})for p in args.train_shards]
    else:
        assert args.train_shards and args.selection_receipt is not None and args.selection_sha is not None
        assert sha(args.selection_receipt)==args.selection_sha
        selection=json.loads(args.selection_receipt.read_text())
        assert selection["architecture"] in ("B","C") and re.fullmatch("[0-9a-f]{64}",selection["winner_checkpoint_sha256"]) and selection["audit_unexposed"] is True
        shards=[Shard(p,{"train","validation","test"})for p in args.train_shards]
        assert any(s.split in ("validation","test")for s in shards)
    shards.sort(key=lambda s:s.path.name)
    assert len({s.path for s in shards})==len(shards)==len({s.identity["compact_sha256"] for s in shards})
    snap=checkpoint_load(args.resume,args.resume_sha,vocab,device) if args.resume is not None else None
    arch=architecture(args,snap["architecture"] if snap is not None else None)
    if stage=="posttrain":
        assert snap is not None and selection["architecture"]==arch["variant"]
        winner=args.resume_sha if snap["config"]["stage"]=="real" else snap["ancestry"][-1]["sha256"]
        assert selection["winner_checkpoint_sha256"]==winner
    config=dict(stage=stage,epochs=args.epochs,seed=args.seed,batch=args.batch,threads=args.threads,trainer_source_sha256=sha(Path(__file__)),
                architecture=arch,device=device.type,cuda_allocator_budget_mib=args.cuda_budget_mib if device.type=="cuda" else None,precision="fp32",synthetic_variants=args.synthetic_variants,
                negatives=args.negatives,context_negatives=args.context_negatives,context_batch=args.context_batch,
                context_weight=args.context_weight,replay_fraction=args.replay_fraction,lr=lr,
                hard_negatives=args.hard_negatives,prefix_weight=args.prefix_weight,stratified_replay=args.stratified_replay,
                shards=[s.identity for s in shards],context=None if context is None else context.identity,
                selection_sha=args.selection_sha if stage=="posttrain" else None,
                retrieval_only_pilot=context is None)
    out=make_output(args.out,args.resume)
    model=SharedB(len(vocab.context),arch).to(device)
    opt=torch.optim.AdamW(model.parameters(),lr=lr,weight_decay=.01,foreach=False)
    history=[];context_updates=0;context_continuous=True;ancestry=[];real_seen=set();all_real_seen=set()
    state=dict(cursor=[0,0,0],complete=False,counters={"steps":0,"primary":0,"synthetic_replay":0,"real_oov":0,"context_updates":0},
               receipts=[],coverage=torch.zeros(len(vocab.words)*args.synthetic_variants if stage=="synthetic" else 0,dtype=torch.uint8))
    if args.resume is not None:
        assert args.gesture_init is None
        assert snap is not None
        real_seen=set(snap["train_public_real_labels"]);all_real_seen=set(snap["all_exposed_real_labels"])
        assert real_seen<=all_real_seen and all(valid_word(w)for w in all_real_seen)
        model.load_state_dict(snap["model"],strict=True)
        opt.load_state_dict(snap["optimizer"])
        torch.set_rng_state(snap["torch_rng"].cpu())
        if device.type=="cuda" and snap.get("cuda_rng") is not None:torch.cuda.set_rng_state(snap["cuda_rng"].cpu(),device)
        old=snap["config"]["stage"]
        history=list(snap["stage_history"]);context_updates=int(snap["context_updates"])
        context_continuous=bool(snap["context_continuous"])
        ancestry=list(snap["ancestry"])
        if old==stage and stage=="real" and args.continue_real:
            assert snap["state"]["complete"],"refinement requires completed prior real checkpoint"
            for key in ("architecture","shards","context","context_weight","precision"):
                assert snap["config"][key]==config[key],f"real refinement changed {key}"
            assert not snap["config"]["retrieval_only_pilot"] and all(s.split=="train" for s in shards)
            assert lr<=snap["config"]["lr"],"refinement must not raise learning rate"
            history.append(dict(stage=old,checkpoint_sha256=args.resume_sha,config=snap["config"],
                                counters=snap["state"]["counters"],unit_receipts=snap["state"]["receipts"]))
            ancestry.append(dict(from_stage="real-refinement",sha256=args.resume_sha))
            for pg in opt.param_groups:pg["lr"]=lr
        elif old==stage:
            assert snap["config"]==config,"same-stage resume requires exact data/seed/schedule/optimizer configuration"
            state=snap["state"];state["coverage"]=state["coverage"].cpu()
            assert not state["complete"],"stage already complete"
        else:
            assert STAGES[stage]==STAGES[old]+1 and snap["state"]["complete"],"must complete procedural then real then selected continuation"
            assert snap["config"]["context"] is None or snap["config"]["context"]==config["context"],"trained context corpus/split must stay exact"
            assert old!="synthetic" or all(r["primary"]==len(vocab.words)*snap["config"]["synthetic_variants"] and r["covered_labels"]==len(vocab.words) and r["variants_per_label"]==snap["config"]["synthetic_variants"] for r in snap["state"]["receipts"])
            history.append(dict(stage=old,checkpoint_sha256=args.resume_sha,config=snap["config"],
                                counters=snap["state"]["counters"],unit_receipts=snap["state"]["receipts"]))
            ancestry.append(dict(from_stage=old,sha256=args.resume_sha))
            for pg in opt.param_groups:pg["lr"]=lr
    else:
        assert stage=="synthetic","new architecture must cover entire public vocabulary procedurally before real training"
        assert args.resume_sha is None
        if args.gesture_init is not None:
            assert re.fullmatch("[0-9a-f]{64}",args.gesture_init_sha or "") and sha(args.gesture_init)==args.gesture_init_sha
            init_gesture(model,args.gesture_init)
            ancestry.append(dict(public_v1_gesture_sha256=args.gesture_init_sha))
        else:assert args.gesture_init_sha is None
    context_continuous=context_continuous and context is not None
    assert all(pg["lr"]==lr for pg in opt.param_groups)
    model.train()
    long_ids=np.asarray([i for i,w in enumerate(vocab.words)if len(w.replace("'",""))>=13],dtype=np.int64)
    unseen_ids=np.asarray([i for i,w in enumerate(vocab.words)if w not in real_seen],dtype=np.int64)
    counts=state["counters"];n_units=1 if stage=="synthetic" else len(shards)
    unit_sizes=[len(vocab.words)*args.synthetic_variants] if stage=="synthetic" else [s.count for s in shards]
    ee,ss,off=state["cursor"]
    assert 0<=ee<args.epochs and 0<=ss<n_units and 0<=off<unit_sizes[ss] and off%args.batch==0
    assert counts["primary"]==ee*sum(unit_sizes)+sum(unit_sizes[:ss])+off
    assert len(state["receipts"])==ee*n_units+ss
    if stage=="synthetic":
        expected=np.zeros(unit_sizes[0],np.uint8)
        expected[seeded(args.seed,STAGES[stage],ee,0).permutation(unit_sizes[0])[:off]]=1
        assert np.array_equal(expected,state["coverage"].cpu().numpy()),"resume coverage is not exact processed permutation prefix"
    else:assert not bool(state["coverage"].any())
    print(json.dumps(dict(event="training_start",stage=stage,parameter_count=sum(p.numel() for p in model.parameters()),
                          device=device.type,architecture=arch,precision="fp32",resume=args.resume_sha or None,primary_per_epoch=sum(unit_sizes),
                          context_present=context is not None,exact_cursor=state["cursor"]),sort_keys=True),flush=True)
    for epoch in range(ee,args.epochs):
        first_shard=ss if epoch==ee else 0
        for shard_i in range(first_shard,n_units):
            size=unit_sizes[shard_i]
            perm=seeded(args.seed,STAGES[stage],epoch,shard_i).permutation(size)
            begin=off if epoch==ee and shard_i==ss else 0
            for offset in range(begin,size,args.batch):
                ids=perm[offset:offset+args.batch]
                rng=seeded(args.seed,STAGES[stage],epoch,shard_i,offset,1)
                primary=len(ids)
                if stage=="synthetic":
                    words=vocab.word_array[ids//args.synthetic_variants].tolist()
                    traces=np.stack([procedural(w,variant_rng(args.seed,epoch,int(j%args.synthetic_variants),w))for w,j in zip(words,ids)])
                    assert not bool(state["coverage"][torch.from_numpy(ids)].any()),"duplicate label in procedural epoch"
                    replay_n=0;oov=0
                else:
                    words,traces=shards[shard_i].batch(ids)
                    oov=sum(w not in vocab.ids for w in words)
                    # Preserve measured real rows; stochastic small replay/augmentation is
                    # explicit, bounded and deterministic. No gold enters evaluation bank.
                    traces[:,:64]+=rng.normal(0,.025,traces[:,:64].shape).astype(np.float32)
                    traces[:,64]=np.clip(traces[:,64]*rng.lognormal(0,.025,primary),.001,60)
                    replay_n=int(round(primary*args.replay_fraction))
                    if replay_n:
                        if args.stratified_replay:
                            long_n=replay_n//4;unseen_n=replay_n//4
                            replay_ix=np.r_[rng.integers(len(vocab.words),size=replay_n-long_n-unseen_n),
                                rng.choice(long_ids,size=long_n),rng.choice(unseen_ids,size=unseen_n)]
                            rng.shuffle(replay_ix)
                        else:replay_ix=rng.integers(len(vocab.words),size=replay_n)
                        replay_words=vocab.word_array[replay_ix].tolist()
                        traces=np.concatenate([traces,np.stack([procedural(w,rng)for w in replay_words])])
                        words+=replay_words
                opt.zero_grad(set_to_none=True)
                losses=retrieval_losses(model,vocab,words,traces,rng,args.negatives,device,args.hard_negatives)
                if context is not None:
                    losses["context_sampled"]=context_loss(model,vocab,context,rng,args.context_batch,args.context_negatives,device)
                loss=(args.prefix_weight*losses["prefix"]+losses["correction"]+losses["swipe"]+
                      (args.context_weight*losses["context_sampled"] if context is not None else 0))/(2+args.prefix_weight+(args.context_weight if context is not None else 0))
                assert bool(torch.isfinite(loss))
                loss.backward()
                torch.nn.utils.clip_grad_norm_(model.parameters(),1.,error_if_nonfinite=True)
                opt.step()
                # Receipt counts only after actual successful optimizer step.
                if stage=="synthetic":state["coverage"][torch.from_numpy(ids)]=1
                else:
                    all_real_seen.update(words[:primary])
                    if shards[shard_i].split=="train":real_seen.update(words[:primary])
                counts["steps"]+=1;counts["primary"]+=primary
                counts["synthetic_replay"]+=replay_n;counts["real_oov"]+=oov
                if context is not None:counts["context_updates"]+=1;context_updates+=1
                next_offset=offset+primary
                if next_offset==size:
                    receipt=dict(epoch=epoch,shard=shard_i,primary=size,
                        source="whole_vocabulary" if stage=="synthetic" else shards[shard_i].identity,
                        permutation_sha256=hashlib.sha256(perm.astype("<u8").tobytes()).hexdigest())
                    if stage=="synthetic":
                        bitset=state["coverage"].cpu().numpy()
                        assert int(bitset.sum())==len(vocab.words)*args.synthetic_variants
                        assert (bitset.reshape(len(vocab.words),args.synthetic_variants).sum(1)==args.synthetic_variants).all()
                        receipt.update(covered_labels=len(vocab.words),variants_per_label=args.synthetic_variants,covered_variants=int(bitset.sum()),coverage_sha256=hashlib.sha256(np.packbits(bitset,bitorder="little").tobytes()).hexdigest(),
                                       one_letter=sum(len(w.replace("'",""))==1 for w in vocab.words),
                                       apostrophe=sum("'" in w for w in vocab.words),
                                       long21plus=sum(len(w)>20 for w in vocab.words))
                        state["coverage"].zero_()
                    state["receipts"].append(receipt)
                    next_cursor=[epoch,shard_i+1,0]
                    if shard_i+1==n_units:next_cursor=[epoch+1,0,0]
                    state["cursor"]=next_cursor
                    state["complete"]=epoch+1==args.epochs and shard_i+1==n_units
                    print(json.dumps(dict(event="unit_complete",**receipt),sort_keys=True),flush=True)
                else:state["cursor"]=[epoch,shard_i,next_offset]
                if counts["steps"]==1 or counts["steps"]%args.log_every==0 or next_offset==size:
                    print(json.dumps(dict(event="step",step=counts["steps"],cursor=state["cursor"],
                          losses={k:round(float(v.detach()),6)for k,v in losses.items()},primary=counts["primary"]),sort_keys=True),flush=True)
                if next_offset==size or (args.checkpoint_every and counts["steps"]%args.checkpoint_every==0):
                    dg=checkpoint_save(out,model,opt,config,state,vocab,history,context_updates,context_continuous,ancestry,real_seen,all_real_seen)
                    print(json.dumps(dict(event="checkpoint",sha256=dg,cursor=state["cursor"]),sort_keys=True),flush=True)
            off=0
        ss=0
    assert state["complete"] and counts["primary"]==args.epochs*sum(unit_sizes)
    memory=None
    if device.type=="cuda":
        memory=dict(peak_allocated=int(torch.cuda.max_memory_allocated(device)),peak_reserved=int(torch.cuda.max_memory_reserved(device)),
                    allocator_budget=args.cuda_budget_mib*1024**2,physical_vram_cap_claim=False)
        assert memory["peak_reserved"]<=memory["allocator_budget"]
    print(json.dumps(dict(event="stage_complete",stage=stage,counters=counts,checkpoint_sha256=sha(out/"checkpoint.pt"),
                          full_context_training=context_continuous and context_updates>0,train_public_real_labels=len(real_seen),all_exposed_real_labels=len(all_real_seen),cuda_memory=memory),sort_keys=True),flush=True)


@torch.no_grad()
def exact_bank(model,vocab,batch=512):
    model.eval()
    q=[]
    for offset in range(0,len(vocab.words),batch):
        q.append((model.key_words(vocab.words[offset:offset+batch])*127).round().clamp(-127,127).to(torch.int8).cpu())
    bank=torch.cat(q)
    assert tuple(bank.shape)==(len(vocab.words),64)
    return bank


def length_bucket(w):
    n=len(w.replace("'",""))
    return "1" if n==1 else "2-4" if n<=4 else "5-8" if n<=8 else "9-12" if n<=12 else "13-20" if n<=20 else ">20"


class Scores:
    def __init__(self,vocab,bank_count=None,real_seen=None,all_real_seen=None):
        self.vocab=vocab;self.bank_count=bank_count or len(vocab.words);self.real_seen=real_seen;self.all_real_seen=all_real_seen
        self.rows=collections.defaultdict(collections.Counter)
    def add(self,gold,top):
        for w,rank in zip(gold,top.tolist()):
            labels=[self.vocab.words[i] for i in rank]
            known=w in self.vocab.ids and self.vocab.ids[w]<self.bank_count
            alias=w.replace("'","")
            buckets=["all",length_bucket(w)]
            if self.real_seen is not None:buckets.append("official_train_real_seen" if w in self.real_seen else "official_train_real_unseen")
            if self.all_real_seen is not None:buckets.append("all_exposed_real_seen" if w in self.all_real_seen else "all_exposed_real_unseen")
            for bucket in buckets:
                r=self.rows[bucket];r["total"]+=1;r["in_bank"]+=int(known);r["oov"]+=int(not known)
                r["top1"]+=int(known and labels[0]==w)
                r["top3"]+=int(known and w in labels)
                r["physical_alias_top1"]+=int(labels[0].replace("'","")==alias)
                r["physical_alias_top3"]+=int(any(x.replace("'","")==alias for x in labels))
    def summary(self):
        out={}
        for k,r in self.rows.items():
            data={n:int(r[n])for n in ("total","in_bank","oov","top1","top3","physical_alias_top1","physical_alias_top3")}
            data.update(top1_all=data["top1"]/data["total"],top3_all=data["top3"]/data["total"],
                        top1_in_bank=(data["top1"]/data["in_bank"]if data["in_bank"]else None),
                        top3_in_bank=(data["top3"]/data["in_bank"]if data["in_bank"]else None))
            out[k]=data
        return out


def claim_final_audit(args,snap,shards):
    """Exact separately selected winner gate; one claim per predeclared checkpoint.
    No audit tuning or blind retry. Actual outer owner establishes unexposed
    split provenance and writes the approved receipt before opening audit rows.
    """
    assert args.audit_approval is not None and re.fullmatch("[0-9a-f]{64}",args.audit_approval_sha or "")
    assert sha(args.audit_approval)==args.audit_approval_sha and args.audit_use_dir is not None
    grant=json.loads(args.audit_approval.read_text())
    assert grant["format"]=="mykb.final-swipe-audit-grant.v1" and grant["audit_unexposed"] is True
    assert re.fullmatch("[0-9a-f]{64}",grant["selection_receipt_sha256"])
    selected=Path(grant["selection_receipt_path"]);assert sha(selected)==grant["selection_receipt_sha256"]
    selection=json.loads(selected.read_text())
    winner=grant["winner_checkpoint_sha256"];final=grant["posttrain_checkpoint_sha256"]
    assert winner!=final and all(re.fullmatch("[0-9a-f]{64}",x)for x in (winner,final))
    assert selection["architecture"]==grant["architecture"] and selection["winner_checkpoint_sha256"]==winner and selection["audit_unexposed"] is True
    final_path=Path(grant["posttrain_checkpoint_path"])
    receipt_path=Path(grant["posttrain_receipt_path"])
    assert sha(final_path)==final and sha(receipt_path)==grant["posttrain_receipt_sha256"]
    post=json.loads(receipt_path.read_text())
    assert post["format"]==FORMAT and post["sha256"]==final and post["completed"] is True
    assert post["config"]["stage"]=="posttrain" and post["config"]["architecture"]["variant"]==grant["architecture"]
    assert post["config"]["selection_sha"]==grant["selection_receipt_sha256"] and post["ancestry"][-1]["sha256"]==winner
    assert grant["architecture"]==snap["architecture"]["variant"] and snap["state"]["complete"]
    # Comparing pre/post winner is permitted only after the selected
    # posttraining checkpoint actually exists and is complete. Preselection
    # arbitrary real or synthetic checkpoint cannot claim the audit.
    checkpoints=grant["checkpoint_sha256"]
    assert checkpoints in ([final],[winner,final]) and args.checkpoint_sha in checkpoints
    if args.checkpoint_sha==final:
        assert snap["config"]["stage"]=="posttrain" and snap["config"]["selection_sha"]==grant["selection_receipt_sha256"] and snap["ancestry"][-1]["sha256"]==winner
    else:assert args.checkpoint_sha==winner and snap["config"]["stage"]=="real"
    assert grant["audit_shards"]==[s.identity for s in shards]
    assert grant["evaluation"]==dict(seed=args.seed,eval_limit=args.eval_limit,eval_batch=args.eval_batch,eval_bank=args.eval_bank)
    assert args.context is None and args.typed_sample==0,"final swipe audit must not mix selection context/synthetic metrics"
    d=args.audit_use_dir.resolve();assert str(d)==grant["audit_use_dir"] and not args.audit_use_dir.is_symlink()
    if not d.exists():
        d.mkdir(mode=0o700,parents=False)
        with (d/"gate.sha256").open("x")as f:f.write(args.audit_approval_sha+"\n");f.flush();os.fsync(f.fileno())
    assert d.is_dir() and not d.is_symlink() and d.stat().st_uid==os.getuid() and (d.stat().st_mode&0o777)==0o700
    assert (d/"gate.sha256").read_text().strip()==args.audit_approval_sha
    claim=d/(args.checkpoint_sha+".claimed")
    with claim.open("x")as f:f.write("AUDIT_EXPOSURE_CLAIMED_NO_AUTOMATIC_RETRY\n");f.flush();os.fsync(f.fileno())
    return claim


@torch.no_grad()
def evaluate(args):
    vocab,device=setup(args)
    assert args.eval_batch>0 and args.eval_limit>=0 and args.typed_sample>=0 and not args.output.exists()
    snap=checkpoint_load(args.checkpoint,args.checkpoint_sha,vocab,device)
    model=SharedB(len(vocab.context),snap["architecture"]).to(device);model.load_state_dict(snap["model"]);model.eval()
    real_seen=set(snap["train_public_real_labels"]);all_real_seen=set(snap["all_exposed_real_labels"])
    assert real_seen<=all_real_seen
    # Exact fixed bank, quantized like export. No evaluation labels admitted.
    bank=exact_bank(model,vocab).to(device=device,dtype=torch.float32)/127
    pri=torch.from_numpy(vocab.priors.copy()).to(device=device,dtype=torch.float32)
    bank_counts={"original":vocab.original_count,"expanded":len(vocab.words)}
    requested=["original","expanded"] if args.eval_bank=="both" else [args.eval_bank]
    def scoring(q,name):
        count=bank_counts[name]
        # Chunk the lexical matrix so large expanded banks do not create
        # unbounded score allocations; exact top3 by merging chunk top3.
        values=None;indices=None
        for start in range(0,count,16384):
            end=min(count,start+16384)
            local=model.retrieval_scale()*(q@bank[start:end].T)+pri[start:end]
            v,j=torch.topk(local,min(3,end-start),dim=1);j+=start
            if values is not None:
                v=torch.cat([values,v],dim=1);j=torch.cat([indices,j],dim=1)
                v,k=torch.topk(v,3,dim=1);j=j.gather(1,k)
            values,indices=v,j
        return indices
    allowed={"audit"} if args.audit else {"validation","test"}
    shards=[Shard(p,allowed)for p in args.eval_shards]
    shards.sort(key=lambda s:s.path.name)
    assert len(shards)==len({s.path for s in shards})==len({s.identity["compact_sha256"] for s in shards})
    audit_claim=claim_final_audit(args,snap,shards) if args.audit else None
    if not args.audit:assert args.audit_approval is None and args.audit_approval_sha is None and args.audit_use_dir is None
    results={n:Scores(vocab,bank_counts[n],real_seen,all_real_seen)for n in requested}
    seen=[];start=time.monotonic()
    for i,s in enumerate(shards):
        limit=min(args.eval_limit,s.count)if args.eval_limit else s.count
        ix=seeded(args.seed,77,0,i).permutation(s.count)[:limit]
        seen.append(dict(**s.identity,evaluated=limit,indices_sha256=hashlib.sha256(ix.astype("<u8").tobytes()).hexdigest()))
        for offset in range(0,limit,args.eval_batch):
            labels,traces=s.batch(ix[offset:offset+args.eval_batch])
            q=model.gesture_query(torch.from_numpy(traces).to(device))
            for name in requested:results[name].add(labels,scoring(q,name))
    result=dict(format=FORMAT,checkpoint_sha256=args.checkpoint_sha,bank_count=len(vocab.words),
                bank_quantization="int8/127",gold_injected=False,swipe={n:results[n].summary()for n in requested},shards=seen,
                evaluated_bank_counts={n:bank_counts[n]for n in requested},architecture=model.cfg,train_public_real_labels=len(real_seen),all_exposed_real_labels=len(all_real_seen),
                audit=args.audit,metric_scope="full lexical neural rank + fixed priors; exact-score ties may follow torch ordering; not deployed geometry/shortlist/native latency",
                elapsed_seconds=time.monotonic()-start)
    if args.typed_sample:
        pref={n:Scores(vocab,bank_counts[n],real_seen,all_real_seen)for n in requested};corr={n:Scores(vocab,bank_counts[n],real_seen,all_real_seen)for n in requested}
        rng=seeded(args.seed,78,0,0)
        words=vocab.word_array[rng.permutation(vocab.original_count)[:min(args.typed_sample,vocab.original_count)]].tolist()
        for off in range(0,len(words),args.eval_batch):
            ws=words[off:off+args.eval_batch]
            prefix=[w[:int(rng.integers(1,len(w)+1))].rstrip("'")for w in ws]
            typo=[corrupt(w,rng)for w in ws]
            p,q=model.typed_words(prefix,typo)
            for name in requested:pref[name].add(ws,scoring(p,name));corr[name].add(ws,scoring(q,name))
        result["synthetic_typed_prefix"]={n:pref[n].summary()for n in requested};result["synthetic_typed_correction"]={n:corr[n].summary()for n in requested}
    if args.context is not None:
        # Only Tatoeba dev for architecture selection. No final audit context
        # claim because its untouched split0 is deliberately not read here.
        assert not args.audit
        ctx=ContextData(args.context,args.context_sha,vocab,args.context_limit,args.context_dev_limit)
        cb=bank[torch.from_numpy(vocab.ctx_bank.astype("int64")).to(device)]
        nll=0.;hit1=hit3=total=0
        for off in range(0,len(ctx.dev),args.eval_batch):
            rows=ctx.dev[off:off+args.eval_batch]
            q=model.context_query(rows[:,:3],vocab,bank)
            logits=model.context_scale()*(q@cb.T)+model.context_bias
            target=torch.from_numpy(rows[:,3]-2).to(device)
            nll+=float(F.cross_entropy(logits,target,reduction="sum"))
            top=torch.topk(logits,3,dim=1).indices
            hit1+=int((top[:,0]==target).sum());hit3+=int((top==target[:,None]).any(1).sum());total+=len(rows)
        result["context_dev"]=dict(total=total,nll=nll/total,top1=hit1/total,top3=hit3/total,
                                   context_source=ctx.identity,model_context_updates=snap["context_updates"])
    assert not args.output.exists()
    json_write(args.output,result)
    if audit_claim is not None:
        with audit_claim.with_suffix(".completed").open("x")as f:f.write(sha(args.output)+"\n");f.flush();os.fsync(f.fileno())
    print(json.dumps(result,sort_keys=True),flush=True)


@torch.no_grad()
def export(args):
    vocab,device=setup(args)
    snap=checkpoint_load(args.checkpoint,args.checkpoint_sha,vocab,device)
    assert snap["state"]["complete"],"do not export incomplete stage"
    model=SharedB(len(vocab.context),snap["architecture"]);model.load_state_dict(snap["model"]);model.eval()
    out=args.out
    out.mkdir(mode=0o700,parents=True,exist_ok=False)
    bank=exact_bank(model,vocab)
    (out/"lexicon.txt").write_text("\n".join(vocab.words)+"\n",encoding="utf-8")
    (out/"context-lexicon.txt").write_text("\n".join(vocab.context)+"\n",encoding="utf-8")
    (out/"bank-i8.bin").write_bytes(bank.numpy().tobytes(order="C"))
    (out/"prior-f32.bin").write_bytes(vocab.priors.astype("<f4").tobytes())
    (out/"context-bank-index-u32.bin").write_bytes(vocab.ctx_bank.tobytes())
    layout=[];offset=0
    with (out/"network-f32.bin").open("xb") as f:
        for name,w in model.named_parameters():
            array=w.detach().cpu().numpy().astype("<f4",copy=False)
            raw=array.tobytes(order="C")
            layout.append(dict(name=name,shape=list(array.shape),dtype="little-endian IEEE754 float32",offset_bytes=offset,bytes=len(raw)))
            f.write(raw);offset+=len(raw)
    files={}
    for p in sorted(out.iterdir()):files[p.name]=dict(sha256=sha(p),bytes=p.stat().st_size)
    manifest=dict(format=FORMAT,checkpoint_sha256=args.checkpoint_sha,architecture=model.cfg,trainer_source_sha256=sha(Path(__file__)),
        architecture_generation="candidate-b-shared-lexical-UNQUALIFIED-native",
        no_old_format_compatibility=True,word_ids="lexicon.txt line index zero based",context_ids="context-lexicon.txt; 0 START 1 UNKNOWN input-only",
        bank_dtype=f"signed int8, round-to-nearest ties-even, row-major [{len(vocab.words)},64], divide 127",context_output="known context ids 2+ mapped to quantized bank index; bias indexed id-2",
        parameters=layout,source_vocab=vocab.fingerprint,files=files,
        context_updates=snap["context_updates"],continuous_context_training=snap["context_continuous"],
        inference=dict(tokens="PAD0, a-z 1..26, apostrophe27; no truncation allowed >64",
         positions="start index and length-1-start; padding masked before and between conv blocks",
         convolution="depthwise cross-correlation k3 zero pad1 then pointwise k1 ReLU, architecture-declared repeats; no batchnorm",
         lexical_pool="mean, max valid, first valid, last valid, length/64 then architecture-declared latent Linear/ReLU",
         heads="separate key/prefix/correction Linear latent→64, L2 normalize eps1e-12",
         gesture=("original stroke transform x/5-.9, y-1, duration, adjacent dx,dy; configurable MLP hidden ReLU, normalized output" if model.cfg["variant"]=="B" else "x/5-.9,y-1,padded adjacent dx/dy,relative sample t 0..1,log1p duration; conv5 stem ReLU, configurable residual conv3 ReLU blocks, mean/max/first/last + log1p duration pooled, hidden ReLU→64 normalized"),
         context="3 chronological input slots, known quantized keys→configured Linear64→slot, specials own vectors; 3*slot→configured hidden ReLU→64 normalized; tied logits against mapped known bank + learned bias",
         score="exp(clamp(log_scale,0,ln100))*dot(query,key)+fixed word prior; context likewise with context bias"),
        native_cpp_parser_implemented=False,android_or_desktop_runtime_qualified=False,geometry_calibrator_qualified=False,
        source_and_data_licenses_notice_required_before_release=True)
    json_write(out/"manifest.json",manifest)
    print(json.dumps(dict(event="research_export",network_bytes=offset,total_bytes=sum(p.stat().st_size for p in out.iterdir()),
                          output=str(out),not_product_model=True),sort_keys=True),flush=True)


def parser():
    p=argparse.ArgumentParser(description=__doc__)
    sub=p.add_subparsers(dest="command",required=True)
    def common(x):
        x.add_argument("--words",type=Path,required=True);x.add_argument("--context-vocab",type=Path,required=True)
        x.add_argument("--threads",type=int,default=4);x.add_argument("--seed",type=int,default=41)
        x.add_argument("--device",choices=("auto","cpu","cuda"),default="auto");x.add_argument("--cuda-budget-mib",type=int,default=1792)
        x.add_argument("--extra-lexicon",type=Path);x.add_argument("--extra-lexicon-sha")
        x.add_argument("--extra-lexicon-source");x.add_argument("--extra-lexicon-license")
        x.add_argument("--extra-lexicon-proof",type=Path);x.add_argument("--extra-lexicon-proof-sha")
    def contexts(x):
        x.add_argument("--context",type=Path);x.add_argument("--context-sha")
        x.add_argument("--context-limit",type=int,default=250000);x.add_argument("--context-dev-limit",type=int,default=4096)
    t=sub.add_parser("train");common(t);contexts(t)
    t.add_argument("--variant",choices=("B","C"))
    for field in ("char_dim","position_dim","channels","latent","lex_depth","context_slot","context_hidden","temporal_channels","temporal_depth","temporal_hidden"):
        t.add_argument("--"+field.replace("_","-"),type=int)
    t.add_argument("--gesture-widths");t.add_argument("--synthetic-variants",type=int,default=4)
    t.add_argument("--out",type=Path,required=True);t.add_argument("--stage",choices=STAGES,required=True)
    t.add_argument("--resume",type=Path);t.add_argument("--resume-sha")
    t.add_argument("--gesture-init",type=Path);t.add_argument("--gesture-init-sha")
    t.add_argument("--train-shards",type=Path,nargs="+");t.add_argument("--selection-receipt",type=Path);t.add_argument("--selection-sha")
    t.add_argument("--retrieval-only-pilot",action="store_true")
    t.add_argument("--continue-real",action="store_true",help="Refine a completed real-stage model on exactly the same train-only inputs, preserving optimizer")
    t.add_argument("--hard-negatives",type=int,default=0)
    t.add_argument("--prefix-weight",type=float,default=1.)
    t.add_argument("--stratified-replay",action="store_true")
    t.add_argument("--epochs",type=int,default=1);t.add_argument("--batch",type=int,default=192)
    t.add_argument("--negatives",type=int,default=384);t.add_argument("--context-negatives",type=int,default=384);t.add_argument("--context-batch",type=int,default=128)
    t.add_argument("--context-weight",type=float,default=1.0);t.add_argument("--replay-fraction",type=float,default=.25);t.add_argument("--lr",type=float)
    t.add_argument("--checkpoint-every",type=int,default=0);t.add_argument("--log-every",type=int,default=50)
    t.set_defaults(func=train)
    e=sub.add_parser("eval");common(e);contexts(e)
    e.add_argument("--checkpoint",type=Path,required=True);e.add_argument("--checkpoint-sha",required=True)
    e.add_argument("--eval-shards",type=Path,nargs="+",required=True);e.add_argument("--output",type=Path,required=True)
    e.add_argument("--audit-approval",type=Path);e.add_argument("--audit-approval-sha");e.add_argument("--audit-use-dir",type=Path)
    e.add_argument("--eval-bank",choices=("original","expanded","both"),default="original");e.add_argument("--eval-batch",type=int,default=64);e.add_argument("--eval-limit",type=int,default=0);e.add_argument("--typed-sample",type=int,default=2048);e.add_argument("--audit",action="store_true")
    e.set_defaults(func=evaluate)
    x=sub.add_parser("export");common(x);x.set_defaults(device="cpu")
    x.add_argument("--checkpoint",type=Path,required=True);x.add_argument("--checkpoint-sha",required=True);x.add_argument("--out",type=Path,required=True);x.set_defaults(func=export)
    return p


if __name__=="__main__":
    os.umask(0o077)
    args=parser().parse_args()
    args.func(args)
