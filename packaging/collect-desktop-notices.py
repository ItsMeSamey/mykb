#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Collect the selected Linux dispatcher graph and linked UI notice bodies.
Never collect independent prediction model data/NOTICE or dynamic system
dependency notices; those are supplied by their own respective distribution.
"""
import gzip,json,os,pathlib,subprocess,sys,shutil

ROOT=pathlib.Path(__file__).resolve().parent.parent

def selected_packages(metadata):
    packages={p["id"]:p for p in metadata["packages"]}
    nodes={n["id"]:n for n in metadata["resolve"]["nodes"]}
    roots=[p["id"] for p in packages.values() if p["name"]=="mykb" and p["id"] in metadata["workspace_members"]]
    if len(roots)!=1:raise RuntimeError("Expected exact mykb dispatcher package")
    seen=set();pending=roots.copy()
    while pending:
        key=pending.pop()
        if key in seen:continue
        seen.add(key)
        pending.extend(dep["pkg"] for dep in nodes[key]["deps"]
            if any(kind["kind"] in (None,"build") for kind in dep["dep_kinds"]))
    return sorted((packages[key] for key in seen if key not in roots),key=lambda p:(p["name"],p["version"]))

def collect(dest,metadata):
    dest.mkdir(parents=True,exist_ok=True)
    for package in selected_packages(metadata):
        if not package.get("source"):raise RuntimeError("Unexpected untracked dispatcher dependency")
        source=pathlib.Path(package["manifest_path"]).parent
        target=dest/"rust"/(package["name"]+"-"+package["version"])
        notices=sorted(x for x in source.iterdir() if x.is_file() and x.name.upper().startswith(("LICENSE","LICENCE","COPYING","NOTICE","COPYRIGHT")))
        if not notices:raise RuntimeError("Missing selected dependency notices: "+package["name"])
        target.mkdir(parents=True)
        for notice in notices:shutil.copyfile(notice,target/notice.name)
    # Complete exact selected compiler standard library catalog, compressed
    # losslessly and reproducibly by the same suite distribution convention.
    sysroot=pathlib.Path(subprocess.check_output(["rustc","--print","sysroot"],text=True).strip())
    catalog=next((p for p in (sysroot/"share/doc/rust/COPYRIGHT-library.html",pathlib.Path("/usr/share/doc/rust/html/COPYRIGHT-library.html"),pathlib.Path("/usr/share/licenses/rust/COPYRIGHT-library.html")) if p.is_file() and p.stat().st_size),None)
    if catalog is None:raise RuntimeError("Build Rust standard-library attribution unavailable")
    (dest/"rust").mkdir(exist_ok=True)
    with catalog.open("rb") as src,(dest/"rust/RUST-STDLIB-COPYRIGHT.html.gz").open("wb") as out:
        with gzip.GzipFile(filename="",mode="wb",fileobj=out,compresslevel=9,mtime=0) as packed:
            shutil.copyfileobj(src,packed,65536)
    # Actual pinned shared Qt sources include the tree's Apache terms and
    # separately marked MIT native UI sources. The current two native UI
    # MIT texts are byte-identical to this owner LICENSE; one owner copy
    # covers the distributable, and the personal profile omits that copy.
    # Any future differing text remains a genuine distinct notice.
    owner=(ROOT/"LICENSE").read_bytes()
    local=os.environ.get("MY_LOCAL_PACKAGE","0")=="1"
    for relative,name in (("ui/LICENSE.txt","native-ui-Apache-2.0.txt"),
            ("ui/qt/include/smallthingz/LICENSE-myted","native-ui-MyTed-MIT.txt"),
            ("ui/qt/licenses/MyVid-MIT.txt","native-ui-MyVid-MIT.txt")):
        source=ROOT/relative
        if source.read_bytes()==owner:
            if not local and (dest/"LICENSE").read_bytes()!=owner:
                raise RuntimeError("Distributable owner license missing or different")
            continue
        shutil.copyfile(source,dest/name)

if __name__=="__main__":
    if len(sys.argv)!=2:raise SystemExit("Usage: collect-desktop-notices.py package-license-dir")
    metadata=json.loads(subprocess.check_output(["cargo","metadata","--offline","--locked","--format-version","1",
        "--filter-platform","x86_64-unknown-linux-gnu","--manifest-path",str(ROOT/"desktop/bridge/Cargo.toml")],text=True))
    collect(pathlib.Path(sys.argv[1]),metadata)
