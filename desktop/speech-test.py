"""Exercise speech removal in a disposable model store without downloading anything."""
import fcntl
from pathlib import Path
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory

src=Path(__file__).resolve().parent
with TemporaryDirectory() as tmp:
    project=Path(tmp)
    for path in ("desktop/speech.py","desktop/asr.py","app/src/main/assets/speech.json"):
        (project/path).parent.mkdir(parents=True,exist_ok=True)
        shutil.copyfile(src.parent/path,project/path)
    def remove(key):
        return subprocess.run([sys.executable,project/"desktop/speech.py","remove",key]).returncode
    speech=project/".tmp/speech"
    speech.mkdir(parents=True)
    active=speech/"active"
    active.write_text("base")
    base=project/".tmp/asr/base"
    base.mkdir(parents=True)
    (base/"weights").touch()
    runtime=base.parent/"env"
    runtime.mkdir()
    vosk=speech/"vosk-model-small-en-us-0.15"
    vosk.mkdir()
    assert remove("..")==1 and remove("env")==1
    with (speech/"models.lock").open("a") as lock:
        fcntl.flock(lock,fcntl.LOCK_SH)
        assert remove("base")==2 and base.is_dir()
    assert remove("US")==0 and not vosk.exists() and active.read_text()=="base"
    assert remove("base")==0 and not base.exists() and not active.exists()
    assert runtime.exists()
