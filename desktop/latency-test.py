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
    provider=launch([pathlib.Path(__file__).parent/"mykb-ime"],dict(env,WAYLAND_SOCKET=str(provider_socket.fileno()),WAYLAND_DEBUG="client"),pass_fds=(provider_socket.fileno(),),stderr=subprocess.PIPE,text=True)
    threading.Thread(target=read,args=(provider.stderr,),daemon=True).start()
    provider_socket.close()
    time.sleep(.7)
    html=root/"typing.html"
    html.write_text('<body style="margin:0"><textarea oninput="document.title=this.value.length" autofocus style="width:100%;height:100%"></textarea></body>')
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
    updates=[line for line in (root/"browser.log").read_text(errors="replace").splitlines() if ".preedit_string(" in line]
    assert len(updates)>=2 and updates[-1].split(".preedit_string(")[1]!=updates[-2].split(".preedit_string(")[1]
    print("Brave synthetic IME, one popup, two completions. Key to submit (ms)",latencies)
"""+src[end:]
exec(src)
