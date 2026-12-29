"""Actual desktop wake entry point, disposable loopback + private launcher.
No real socket, clipboard, account or systemctl is reachable from this test."""
import os
import pathlib
import socket
import subprocess
import tempfile
import threading
import time

here=pathlib.Path(__file__).resolve().parent
wake=here.parent/".tmp/target/release/mykb"
assert wake.is_file(), "Build the native dispatcher before the wake fixture"
# The owned temporary files are small, always removed, and kept within the
# project's durable QA directory (not the real user's runtime or home).
base=here.parent/".tmp"
base.mkdir(exist_ok=True)
with tempfile.TemporaryDirectory(prefix="mykb-wake-wire-",dir=base) as work:
    root=pathlib.Path(work)
    # Relative AF_UNIX names avoid the kernel pathname limit for long QA roots.
    os.chdir(root)
    guard=root/"bin"
    guard.mkdir()
    script=guard/"systemctl"
    script.write_text("#!/bin/sh\nprintf attempt > \"$MYKB_TEST_MARK\"\nprintf ignored-stdout\nexit \"$MYKB_TEST_EXIT\"\n")
    script.chmod(0o700)

    def run(name,wire,local=None,cold=False,start_exit=19):
        rt=root/name
        rt.mkdir()
        marker=rt/"start"
        path=rt/"dev.mykb.launch"
        env={"PATH":"/usr/bin","XDG_RUNTIME_DIR":name,
             "MYKB_TEST_MARK":"/f/"+name+"/start","MYKB_TEST_EXIT":str(start_exit),
             "HOME":"/f/"+name,"DBUS_SESSION_BUS_ADDRESS":"unix:path=/f/"+name+"/no-session",
             "DBUS_SYSTEM_BUS_ADDRESS":"unix:path=/f/"+name+"/no-system"}
        # The real native role uses an absolute systemctl path. Bind exactly
        # our fake systemctl in a private mount namespace; never fall back to
        # the real user service manager or expose real user files.
        argv=["/usr/bin/bwrap","--die-with-parent","--unshare-all",
              "--ro-bind","/usr","/usr","--symlink","usr/bin","/bin",
              "--symlink","usr/lib","/lib","--symlink","usr/lib","/lib64",
              "--ro-bind",str(wake),"/usr/bin/mykb",
              "--ro-bind",str(script),"/usr/bin/systemctl",
              "--bind",str(root),"/f","--chdir","/f","--proc","/proc","--dev","/dev",
              "--","/usr/bin/mykb","wake"]
        observed=[]
        ready=threading.Event()
        def listen():
            if cold:
                deadline=time.monotonic()+5
                while not marker.exists() and time.monotonic()<deadline:
                    time.sleep(.01)
                if not marker.exists():return
            with socket.socket(socket.AF_UNIX) as server:
                server.settimeout(4)
                server.bind(str(path.relative_to(root)))
                server.listen(1)
                ready.set()
                try:
                    client,_=server.accept()
                    with client:
                        client.settimeout(2)
                        observed.append(client.recv(4))
                        if local:client.sendall(local)
                        client.shutdown(socket.SHUT_WR)
                except TimeoutError:
                    return
        thread=None
        if local is not None:
            thread=threading.Thread(target=listen,daemon=True)
            thread.start()
            if not cold:assert ready.wait(2)
        if wire is None:
            child=subprocess.run(argv+["change"],
                stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.PIPE,
                env=env,timeout=8)
            ack=child.stdout
        else:
            with socket.socket(socket.AF_INET) as listener:
                listener.bind(("127.0.0.1",0));listener.listen()
                with socket.create_connection(listener.getsockname(),timeout=12) as client, listener.accept()[0] as peer:
                    child=subprocess.Popen(argv+["socket"],
                        stdin=peer,stdout=peer,stderr=subprocess.PIPE,env=env)
                    peer.close()
                    client.sendall(wire)
                    client.shutdown(socket.SHUT_WR)
                    ack=b""
                    try:
                        while data:=client.recv(16):ack+=data
                    except ConnectionResetError:pass
                    _,err=child.communicate(timeout=3)
        if thread:thread.join(timeout=6)
        print(f"{name}: ack={ack.hex()} exit={child.returncode} local={observed==[b'wake']} start={marker.exists()}")
        return ack,child.returncode,observed,marker.exists()

    assert run("good",b"\1",b"\1")== (b"\1",0,[b"wake"],False)
    assert run("malformed",b"\1\2")== (b"",1,[],False)
    assert run("bad-byte",b"\0")== (b"",1,[],False)
    assert run("wrong-local",b"\1",b"\2")== (b"",1,[b"wake"],False)
    assert run("closed-local",b"\1",b"")== (b"",1,[b"wake"],False)
    assert run("cold-start-denied",b"\1")== (b"",1,[],True)
    assert run("cold-ready",b"\1",b"\1",True,0)== (b"\1",0,[b"wake"],True)
    assert run("cold-missing",b"\1",None,True,0)== (b"",1,[],True)
    assert run("extra-local",b"\1",b"\1\2")== (b"",1,[b"wake"],False)
    assert run("path-change",None,b"\1")== (b"",0,[b"wake"],False)
os.chdir(here)
print("Exact wake wire and local launcher admission passed")
