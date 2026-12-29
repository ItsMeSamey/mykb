"""Actual private MyWM + MyKB held hardware-key ownership regression.

Usage: python desktop/repeat-test.py MYWM_REPO PROVIDER NEED_EMPTY_WORKDIR
       [--wm-binary PATH] [--require-compositor-ownership]
       [--transport-pairs 30|38|170|174] [--settings-test contention|pending-term]
No host input, microphone, user state or network is admitted.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("wm", type=Path)
parser.add_argument("provider", type=Path)
parser.add_argument("work", type=Path)
parser.add_argument("--wm-binary", type=Path)
parser.add_argument("--transport-pairs", type=int, choices=(30,38,170,174))
parser.add_argument("--require-compositor-ownership", action="store_true")
parser.add_argument("--settings-test", choices=("contention","pending-term"))
args = parser.parse_args()
assert not (args.transport_pairs and args.settings_test), "select one stress case at a time"
wm, provider, work = args.wm.resolve(), args.provider.resolve(), args.work.resolve()
binary = (args.wm_binary or wm / "target/release/mywm").resolve()
assert provider.is_file() and binary.is_file()
work.mkdir(parents=True, exist_ok=True)
assert not any(work.iterdir()), "repeat fixture requires an empty owned directory"
tests = wm / "tests"

def replace(source, old, new):
    assert source.count(old) == 1, "raw fixture changed: " + old[:80]
    return source.replace(old, new)

editor = (tests / "ime-lifecycle-wayland.c").read_text()
editor = replace(editor, '"aé",3,1', '"ki hoya ",8,8')
editor = replace(editor, 'if(!s||strcmp(s,"synthetic-commit"))die("unexpected commit text");',
                 'if(!s)die("missing fixture commit");')
editor = replace(editor, 'if(before!=1||after!=0)die("unexpected delete");',
                 '(void)before;(void)after;')
editor = replace(editor, '#include <unistd.h>', '#include <unistd.h>\n#include <poll.h>\n#include <errno.h>\n#include <time.h>')
editor = replace(editor, 'editor_keys++;}', '''editor_keys++;
    struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);
    fprintf(stderr,"EDITOR_KEY %u %u %lu\\n",key,state,
        (unsigned long)(t.tv_sec*1000000ul+t.tv_nsec/1000));fflush(stderr);}''')
editor = replace(editor, 'wl_registry_bind(r,id,&wl_seat_interface,1)',
                 'wl_registry_bind(r,id,&wl_seat_interface,version<4?version:4)')
editor = replace(editor, 'static const struct wl_keyboard_listener keyboard_listener=',
                 '''static void editor_repeat(void *p,struct wl_keyboard *k,int32_t rate,int32_t delay){
    (void)p;(void)k;fprintf(stderr,"EDITOR_REPEAT %d %d\\n",rate,delay);fflush(stderr);}
static const struct wl_keyboard_listener keyboard_listener=''')
editor = replace(editor, '.key=editor_key,.modifiers=editor_mods}',
                 '.key=editor_key,.modifiers=editor_mods,.repeat_info=editor_repeat}')
editor = replace(editor, 'while(fgets(line,sizeof line,stdin)) {', '''while(1) {
        struct pollfd fds[]={{STDIN_FILENO,POLLIN,0},{wl_display_get_fd(display),POLLIN,0}};
        int ready=poll(fds,2,-1); if(ready<0 && errno==EINTR)continue; if(ready<0)die("poll");
        if(fds[1].revents&(POLLIN|POLLERR|POLLHUP)){
            if(wl_display_dispatch(display)<0)die("asynchronous Wayland dispatch");
        }
        if(!(fds[0].revents&(POLLIN|POLLHUP)))continue;
        if(!fgets(line,sizeof line,stdin))break;''')
(work / "editor.c").write_text(editor)
cargo = Path(os.environ.get("CARGO_HOME", Path.home() / ".cargo"))
protocols = next((cargo / "registry/src").glob("*/wayland-protocols-0.32.13/protocols"))
misc = next((cargo / "registry/src").glob("*/wayland-protocols-misc-0.3.12/protocols"))
for name, xml in [
    ("xdg-shell", protocols / "stable/xdg-shell/xdg-shell.xml"),
    ("text-input-v3", protocols / "unstable/text-input/text-input-unstable-v3.xml"),
    ("input-method-v2", misc / "input-method-unstable-v2.xml"),
    ("virtual-keyboard-v1", misc / "virtual-keyboard-unstable-v1.xml"),
]:
    for op, suffix in (("client-header", ".h"), ("private-code", ".c")):
        subprocess.run(["wayland-scanner", op, str(xml), str(work / (name + suffix))], check=True)
flags = subprocess.check_output(["pkg-config", "--cflags", "--libs", "wayland-client"], text=True).split()
subprocess.run(["cc", "-O2", "-I", str(work), str(work / "editor.c"),
                *map(str, (work / f for f in ("xdg-shell.c", "text-input-v3.c",
                                              "input-method-v2.c", "virtual-keyboard-v1.c"))),
                *flags, "-o", str(work / "client")], check=True)

harness = (tests / "ime-lifecycle-smoke.py").read_text()
head = harness[:harness.index('    m=raw("METHOD")')]
tail = harness[harness.index('finally:\n    for p in reversed'):]
body = r'''
    folder=root/"data"/"mykb"
    folder.mkdir(exist_ok=True)
    (folder/"settings.ini").write_text("[General]\ncorrect=true\n")
    providerlog=open(root/"provider.log","w")
    provider=launch([os.environ["MYKB_REPEAT_PROVIDER"]],
                    dict(env,WAYLAND_SOCKET=str(provider_socket.fileno()),WAYLAND_DEBUG="client"),
                    pass_fds=(provider_socket.fileno(),),stderr=providerlog)
    provider_socket.close()
    time.sleep(.65)
    a,aid=editor()
    focus(a,aid)
    cmd(a,"enable 0")
    time.sleep(.6)
    assert provider.poll() is None

    def send(code,down):
        ipc("key",code=code,pressed=down)
    def events():
        return [(int(x),int(y),int(t)) for x,y,t in re.findall(
            r"EDITOR_KEY (\d+) (\d+) (\d+)",(root/"raw.err").read_text())]
    def delta(start):
        return [(x,y) for x,y,_ in events()[start:]]
    def settle(delay=.2):
        time.sleep(delay)
        return cmd(a,"round")
    failures=[]
    def expect(name,actual,expected):
        print(name,actual,flush=True)
        if actual!=expected:failures.append((name,actual,expected))
    # Both original press owners consume their keys. Releasing in press order
    # must not turn the first release into an orphan hardware return.
    base=len(events())
    for code,down in ((15,True),(1,True),(15,False),(1,False)):
        send(code,down);time.sleep(.08)
    settle()
    expect("OVERLAPPING_CONSUMED",delta(base),[])
    # Escape hid the choices. Tab starts forwarded; while it remains held,
    # typing creates new choices, so old per-event classification swallowed
    # a duplicate press and the final physical release.
    base=len(events())
    send(15,True);time.sleep(.12)
    send(30,True);send(30,False);time.sleep(.12)
    send(15,True);send(15,False)
    settle(2)
    actual=delta(base)
    print("HELD_OWNER_AFTER_TWO_SECONDS",actual,flush=True)
    # A compositor may suppress duplicate hardware-down delivery altogether.
    expected=[(15,1),(30,1),(30,0),(15,0)]
    allowed=(expected,) if os.getenv("MYKB_REPEAT_COMPOSITOR") else (expected,expected[:-1]+[(15,1),(15,0)])
    if actual not in allowed:
        failures.append(("HELD_OWNER",actual,expected))
    # After the release, a new Tab may consume choices again. The old
    # forwarded ownership must not extend across distinct physical presses.
    base=len(events());send(15,True);send(15,False);settle()
    expect("FRESH_CONSUMED",delta(base),[])
    # Disable an editor with a consumed key held, then release physically
    # and start a fresh invalid-surrounding-text generation. Its new Tab
    # is ordinary input, regardless of the previous grab's consumed owner.
    previous=len(events())
    send(15,True);time.sleep(.1)
    cmd(a,"disable 0");time.sleep(.1)
    send(15,False);settle()
    retired=delta(previous)
    print("RETIRED_CONSUMED",retired,flush=True)
    if os.getenv("MYKB_REPEAT_COMPOSITOR"):
        expect("RETIRED_CONSUMED",retired,[])
    cmd(a,"enable-nocaret 0");time.sleep(.3)
    base=len(events());send(15,True);send(15,False);settle()
    expect("NEW_GENERATION",delta(base),[(15,1),(15,0)])
    cmd(a,"disable 0");time.sleep(.1);cmd(a,"enable 0");time.sleep(.3)
    # A legitimate held letter stays held without synthetic releases,
    # and the actual final release must arrive.
    base=len(events());send(30,True)
    time.sleep(.45)
    expect("LEGITIMATE_HOLD",delta(base),[(30,1)])
    send(30,False);settle()
    hold=events()[base:]
    expect("LEGITIMATE_RELEASE",[(x,y) for x,y,_ in hold],[(30,1),(30,0)])
    if len(hold)==2 and hold[1][2]-hold[0][2]<300000:
        failures.append(("HOLD_DURATION_US",hold,None))
    print("LEGITIMATE_HOLD_US",hold[1][2]-hold[0][2] if len(hold)==2 else None,flush=True)
    # Ordinary fast pairs must remain exact.
    base=len(events())
    codes=(48,46,32,18,33,34,35,23,36,37,38,30)
    for code in codes:
        send(code,True);send(code,False);time.sleep(.03)
    settle(.8)
    expect("ORDINARY_PAIRS",delta(base),[(c,k) for c in codes for k in (1,0)])
    raw=(root/"raw.err").read_text()
    assert re.search(r"EDITOR_REPEAT [1-9]\d* [1-9]\d*",raw),"missing native repeat-info"
    assert not failures,failures
    assert provider.poll() is None
    print("MYKB_REPEAT_PASS",flush=True)
'''
if args.settings_test:
    # Hold the synthetic profile's actual QSettings lock from a distinct
    # native Qt process. No simulated delay is inserted into the provider.
    (work/"settings-lock.cpp").write_text(r'''
#include <QCoreApplication>
#include <QLockFile>
#include <QThread>
#include <cstdio>
int main(int argc,char **argv){
    QCoreApplication app(argc,argv);
    if(argc!=2)return 2;
    QLockFile lock(QString::fromLocal8Bit(argv[1]));
    if(!lock.tryLock(1000))return 3;
    puts("LOCKED");fflush(stdout);
    QThread::msleep(2000);
    lock.unlock();
    puts("RELEASED");fflush(stdout);
}
''')
    flags=subprocess.check_output(["pkg-config","--cflags","--libs","Qt6Core"],text=True).split()
    subprocess.run(["c++","-O2","-fPIC",str(work/"settings-lock.cpp"),*flags,
                    "-o",str(work/"settings-lock")],check=True)
    body=body[:body.index("    # Both original press owners")] + r'''
    send(15,True);send(15,False);time.sleep(.18)
    suggestion=cmd(a,"round")
    assert suggestion[2] or suggestion[3],suggestion
    locker=launch([root/"settings-lock",folder/"settings.ini.lock"],env,stdout=subprocess.PIPE,text=True,bufsize=1)
    assert locker.stdout.readline().strip()=="LOCKED"
    lock_start=time.monotonic_ns()//1000
    base=len(events())
    send(30,True);time.sleep(.08);send(30,False)
    time.sleep(.08)
    assert "trained=" not in (folder/"settings.ini").read_text()
    if os.environ["MYKB_SETTINGS_TEST"]=="pending-term":
        # SIGTERM is the compositor's real provider-restart signal.
        assert delta(base)==[(30,1),(30,0)],events()
        start=time.monotonic()
        provider.terminate()
        assert provider.wait(timeout=2.5)==5
        elapsed=time.monotonic()-start
        log=(root/"provider.log").read_text(errors="replace")
        assert "pending changes may be unsaved" in log
        assert elapsed<2.4 and locker.poll() is None,elapsed
        print("MYKB_SETTINGS_PENDING_TERM_PASS",round(elapsed,3),flush=True)
    else:
        t=time.monotonic_ns()//1000;send(48,True);send(48,False)
        time.sleep(.45)
        mid=delta(base)
        print("MID_REAL_SETTINGS_LOCK",mid,flush=True)
        assert locker.poll() is None
        assert locker.stdout.readline().strip()=="RELEASED"
        unlock=time.monotonic_ns()//1000
        assert locker.wait(timeout=2)==0
        until=time.monotonic()+8
        while time.monotonic()<until:
            if any(k==48 and st==0 for k,st,_ in events()[base:]) and "trained=" in (folder/"settings.ini").read_text():break
            time.sleep(.05)
        actual=events()[base:]
        trained="trained=" in (folder/"settings.ini").read_text()
        b_up=next((tick for k,st,tick in actual if k==48 and st==0),None)
        print("SETTINGS_LOCK_US",unlock-lock_start,"B_RELEASE_US",None if b_up is None else b_up-t,
              "TRAINED_PERSISTED",trained,flush=True)
        assert trained and [(k,st) for k,st,_ in actual]==[(30,1),(30,0),(48,1),(48,0)],actual
        assert mid==[(30,1),(30,0),(48,1),(48,0)] and b_up-t<500000,actual
        provider.terminate()
        assert provider.wait(timeout=2)==0
        print("MYKB_SETTINGS_CONTENTION_PASS",flush=True)
'''
if args.transport_pairs:
    # Relay only the two privately inherited Wayland Unix sockets. Keeping
    # server→provider open while pausing the reverse direction exercises the
    # real nonblocking egress path without touching any host compositor.
    head = replace(head, "import ctypes as C,json,os,pathlib,queue,re,select,shutil,socket,subprocess,sys,threading,time",
                   "import ctypes as C,json,os,pathlib,queue,re,select,shutil,socket,subprocess,sys,threading,time,array,struct")
    head = replace(head, "        server,provider_socket=socket.socketpair()", '''
        server,wm_peer=socket.socketpair()
        provider_socket,provider_peer=socket.socketpair()
        provider_socket.setsockopt(socket.SOL_SOCKET,socket.SO_SNDBUF,4096)
        to_wm=threading.Event();to_wm.set()
        translated=[];wire=bytearray();relay_errors=[]
        def relay(src,dst,gate=None):
            try:
                while True:
                    if gate is not None and not gate.wait(.05):continue
                    if not select.select([src],[],[],.05)[0]:continue
                    if gate is not None and not gate.is_set():continue
                    data,anc,flags,_=src.recvmsg(65536,socket.CMSG_SPACE(64*4))
                    try:
                        assert not flags & (socket.MSG_CTRUNC|socket.MSG_TRUNC)
                        if not data:return
                        sent=dst.sendmsg([data],anc)
                        assert sent>0
                        while sent<len(data):
                            n=dst.send(data[sent:]);assert n>0;sent+=n
                    finally:
                        for level,kind,payload in anc:
                            if level==socket.SOL_SOCKET and kind==socket.SCM_RIGHTS:
                                fds=array.array("i");fds.frombytes(payload[:len(payload)//4*4])
                                for fd in fds:os.close(fd)
                    if gate is not None:
                        wire.extend(data)
                        while len(wire)>=8:
                            obj,header=struct.unpack_from("=II",wire)
                            size,op=header>>16,header&65535
                            assert size>=8 and size%4==0
                            if len(wire)<size:break
                            if size==20 and op==1:
                                translated.append((obj,*struct.unpack_from("=III",wire,8)))
                            del wire[:size]
            except (OSError,AssertionError) as error:relay_errors.append(repr(error))
        threading.Thread(target=relay,args=(provider_peer,wm_peer,to_wm),daemon=True).start()
        threading.Thread(target=relay,args=(wm_peer,provider_peer),daemon=True).start()''')
    body = body[:body.index("    # Both original press owners")] + r'''
    def inlog():
        rows=re.findall(r"-> zwp_virtual_keyboard_v1#(\d+)\.key\((\d+), (\d+), (\d+)\)",
                        (root/"provider.log").read_text())
        return [tuple(map(int,t)) for t in rows]
    def receipt():
        ids={t[0] for t in inlog()}
        return [t for t in translated if t[0] in ids]
    def gated_pairs(n):
        to_wm.clear();time.sleep(.08)
        for _ in range(n):
            send(42,True);send(42,False)
        time.sleep(.4)
    pairs=int(os.environ["MYKB_REPEAT_PAIRS"])
    gated_pairs(pairs)
    print("GATED generated",len(inlog()),"delivered",len(receipt()),flush=True)
    to_wm.set()
    # Do not send further input or read a new editor roundtrip: only socket
    # writability may retire the pending provider requests.
    time.sleep(.8)
    expected,actual=inlog(),receipt()
    print("WRITABLE_IDLE",len(expected),len(actual),
          "last expected",expected[-1:] ,"last delivered",actual[-1:],flush=True)
    if len(expected)!=2*pairs or actual!=expected:
        send(54,True);send(54,False);time.sleep(.4)
        print("AFTER_UNRELATED_INCOMING",len(inlog()),len(receipt()),flush=True)
        raise AssertionError("writable provider stranded or reordered native key requests")
    assert expected[-1][2:]==(42,0) and not relay_errors and provider.poll() is None
    def ticks():
        stat=pathlib.Path("/proc",str(provider.pid),"stat").read_text().rsplit(")",1)[1].split()
        return int(stat[11])+int(stat[12])
    before=ticks();time.sleep(.4);used=ticks()-before
    print("IDLE_CPU_TICKS",used,flush=True)
    assert used<=max(2,os.sysconf("SC_CLK_TCK")//4),"provider write notifier spins while idle"
    # Disconnect an owned private peer during another blocked-output burst.
    # Both notifier sources must retire and exit without an external wakeup.
    gated_pairs(30)
    provider_peer.shutdown(socket.SHUT_RDWR)
    assert provider.wait(timeout=2)==0,"provider did not exit cleanly on private disconnect"
    print("MYKB_TRANSPORT_PASS",flush=True)
'''
(work / "run.py").write_text(head + body + tail)
env = dict(os.environ, MYKB_REPEAT_PROVIDER=str(provider))
if args.transport_pairs:
    env["MYKB_REPEAT_PAIRS"] = str(args.transport_pairs)
if args.require_compositor_ownership:
    env["MYKB_REPEAT_COMPOSITOR"] = "1"
if args.settings_test:
    env["MYKB_SETTINGS_TEST"] = args.settings_test
for key in ("MYWM_TEST_IME_RESTART", "MYWM_IME_EXEC", "MYWM_PRIVATE_IME_SERVER_FD"):
    env.pop(key, None)
if not env.get("MYWM_TEST_XVFB") and not env.get("MYWM_TEST_WESTON_PREFIX") and not shutil.which("weston"):
    env["MYWM_TEST_WESTON_PREFIX"] = str(wm.parent / "myvid/.tmp/weston/usr")
subprocess.run([
    "bwrap", "--ro-bind", "/", "/", "--bind", str(work), str(work), "--dev", "/dev",
    "--tmpfs", "/dev/shm", "--tmpfs", "/tmp", "--tmpfs", "/run/user", "--proc", "/proc",
    "--unshare-pid", "--unshare-ipc", "--unshare-net", "--die-with-parent",
    "/bin/sh", "-c",
    '[ ! -e /dev/dri ] && [ ! -e /dev/nvidiactl ] && [ ! -e /dev/snd ] && exec python3 "$1" "$2" "$3"',
    "sh", str(work / "run.py"), str(binary), str(work),
], env=env, check=True)
