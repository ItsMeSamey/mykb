from pathlib import Path
import sys
root=Path.cwd()
src=(root/'desktop/provider-test.py').read_text()
start=src.index('    provider=launch')
end=src.index("'''"+'+s[s.index(',start)
src=src[:start]+"""
    events=[]
    def read(pipe):
        for line in pipe:
            for event in ('activate(', 'deactivate(', 'surrounding_text(', 'get_input_popup_surface(', 'commit(', 'destroy(', 'key(', 'done('):
                if event in line and ('zwp_input_method_v2' in line or 'wl_surface' in line or 'keyboard_grab' in line):
                    events.append((time.monotonic(),event[:-1]))
                    break
    # Isolated capture fixture. Never open an actual microphone in this test.
    folder=root/"data"/"mykb"
    folder.mkdir(parents=True,exist_ok=True)
    (folder/"settings.ini").write_text("[General]"+chr(10)+"speechRoot="+str(root)+chr(10))
    (root/"desktop").mkdir()
    (root/"desktop"/"speech.py").write_text('import sys,time; time.sleep(.4); assert sys.stdin.buffer.read()==b"early"; print("dictated")')
    fake=root/"pw-record"
    fake.write_text("#!/usr/bin/python3"+chr(10)+"import sys,time; sys.stdout.write('early'); sys.stdout.flush(); time.sleep(10)")
    fake.chmod(0o700)
    env=dict(env,PATH=str(root)+":/usr/bin")
    provider=launch([pathlib.Path(__file__).parent/"mykb-ime"],dict(env,WAYLAND_SOCKET=str(provider_socket.fileno()),WAYLAND_DEBUG="client"),pass_fds=(provider_socket.fileno(),),stderr=subprocess.PIPE,text=True)
    threading.Thread(target=read,args=(provider.stderr,),daemon=True).start()
    provider_socket.close()
    time.sleep(.7)
    html=root/"typing.html"
    html.write_text('<body style="margin:0"><textarea oninput="document.title=this.value" autofocus style="width:100%;height:100%"></textarea></body>')
    b=launch(["brave","--user-data-dir="+str(root/"profile"),"--no-first-run","--no-default-browser-check","--disable-background-networking","--disable-sync","--disable-extensions","--disable-gpu","--ozone-platform=wayland","--enable-wayland-ime","--wayland-text-input-version=3","--app="+html.as_uri()],dict(clientenv,WAYLAND_DEBUG="client"),stderr=open(root/"browser.log","w"))
    time.sleep(3)
    assert windows(),(b.poll(),(root/"browser.log").read_text()[-260:])
    id=list(windows())[0]
    click(id,272)
    time.sleep(.3)
    latencies=[]
    for code in [37,23,57,35,24,21,30,57,48,19,24,15,15]:
        start=time.monotonic()
        for down in (True,False):ipc("key",code=code,pressed=down)
        time.sleep(.16)
        received=next(t for t,k in events if t>start and k=="key")
        submitted=next(t for t,k in events if t>=received and k=="commit")
        latencies.append(round((submitted-received)*1000,2))
    assert sum(k=="get_input_popup_surface" for _,k in events)==1,events
    assert not any(k=="destroy" for _,k in events),events
    for code in [20,18,35,57,14,30]:
        for down in (True,False):ipc("key",code=code,pressed=down)
        time.sleep(.2)
    log=(root/"browser.log").read_text(errors="replace").splitlines()
    updates=[line for line in log if ".commit_string(" in line]
    assert len({line.split(".set_cursor_rectangle(")[1] for line in log if ".set_cursor_rectangle(" in line})>=10
    assert len(updates)>=4,updates
    assert '("bro ")' in updates[0] and updates[1]!=updates[0] and '("the ")' in updates[-2] and '("teh")' in updates[-1],updates
    second=updates[1].split('"')[1]
    assert second!="bro " and any('set_surrounding_text("ki hoya '+second+'teha"' in line for line in log),updates
    learned=(root/"data"/"mykb"/"examples.tsv").read_text()
    assert "ki hoya"+chr(9) in learned and second.strip()+chr(9)+chr(9)+"3" in learned
    ipc("key",code=125,pressed=True)
    ipc("key",code=17,pressed=True)
    time.sleep(.3)
    assert 'commit_string("dictated ")' not in (root/"browser.log").read_text(errors="replace")
    ipc("key",code=17,pressed=False)
    ipc("key",code=125,pressed=False)
    time.sleep(.85)
    assert 'commit_string("dictated ")' in (root/"browser.log").read_text(errors="replace"),"hold failed"
    print("Super+W held, early input buffered, release committed once")
    print("Brave synthetic IME, one popup, two completions. Key to submit (ms)",latencies)
"""+src[end:]
exec(src)
