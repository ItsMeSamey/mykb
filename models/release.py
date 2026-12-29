#!/usr/bin/env python3
"""Export official immutable predictor release assets from an exact tracked commit.
Run from repository root: python3 models/release.py OUTPUT
Upload ONLY the six validated files to release keyboard-model-v1.
The source data keeps its original third-party licensing; NOTICE accompanies it.
"""
import hashlib,pathlib,subprocess,sys
BASE="6cf2f85aa54873885a65d4a5fc0f2a1c34144af2"
out=pathlib.Path(sys.argv[1]);out.mkdir(parents=True,exist_ok=True)
for line in pathlib.Path("models/keyboard-v1.tsv").read_text().splitlines():
    name,length,digest=line.split("\t")
    data=subprocess.check_output(["git","show",BASE+":app/src/main/assets/"+name])
    assert len(data)==int(length) and hashlib.sha256(data).hexdigest()==digest
    path=out/name
    if path.exists():
        assert path.read_bytes()==data
    else:
        with path.open("xb") as target: target.write(data)
