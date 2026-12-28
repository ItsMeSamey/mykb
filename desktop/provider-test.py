"""Use MyWM's nested isolated Wayland fixture with mykb as the actual provider."""
from pathlib import Path
import subprocess,sys,os
wm=Path(sys.argv[1]).resolve()
here=Path.cwd()
out=here/'.tmp/provider'
tests=wm/'tests'
editor=(tests/'ime-lifecycle-wayland.c').read_text()
editor=editor.replace('"aé",3,1','"ki hoya ",8,8').replace('if(!s||strcmp(s,"synthetic-commit"))','if(!s || strcmp(s,commits[0]==0?"bro ":commits[0]==1?"ve ":"q"))').replace('if(before!=1||after!=0)','if(before!=4||after!=0)')
editor=editor.replace('else if(sscanf(line,"enable-nocaret', '''else if(!strncmp(line,"secret",6)){zwp_text_input_v3_set_content_type(editor[0],128,8);zwp_text_input_v3_set_surrounding_text(editor[0],"hello ",6,6);zwp_text_input_v3_commit(editor[0]);}
            else if(sscanf(line,"enable-nocaret''')
(out/'editor.c').write_text(editor)
s=(tests/'ime-lifecycle-smoke.py').read_text()
(out/'test.py').write_text(s[:s.index('    m=raw("METHOD")')]+'''
    provider=launch([pathlib.Path(__file__).parent/"mykb-ime"],dict(env,WAYLAND_SOCKET=str(provider_socket.fileno())),pass_fds=(provider_socket.fileno(),))
    provider_socket.close()
    time.sleep(.7)
    a,aid=editor()
    focus(a,aid)
    cmd(a,"enable 0")
    time.sleep(.7)
    def key(code):
        assert provider.poll() is None,provider.returncode
        for down in (True,False):ipc("key",code=code,pressed=down)
        time.sleep(.14)
        return cmd(a,"round")
    before=cmd(a,"round")
    first=key(15)
    assert first[3]==1 and first[14]==before[14],(before,first)
    second=key(15)
    assert second[3:5]==[2,1] and second[14]==before[14],second
    normal=key(30)
    assert normal[14]==before[14]+2,normal
    folder=root/"data"/"mykb"
    folder.mkdir(exist_ok=True)
    (folder/"settings.ini").write_text("[General]"+chr(10)+"floating=true"+chr(10))
    time.sleep(.9)
    x,y,w,h=windows()[aid]["rect"]
    ipc("pointer",x=x+12+27,y=y+28+34+25)
    for down in (True,False):ipc("button",code=272,pressed=down)
    time.sleep(.2)
    clicked=cmd(a,"round")
    assert clicked[3]==3 and windows()[aid]["focused"],(clicked,windows()[aid]["rect"])
    cmd(a,"secret")
    time.sleep(.1)
    secret=key(15)
    assert secret[3]==3 and secret[14]==normal[14]+2,secret
    print("mykb private IME: Tab → bro → ve, ordinary key, floating q, retained focus and sensitive Tab passed")
'''+s[s.index('finally:\n    for p in reversed'):])
runner=(tests/'run-ime-lifecycle.sh').read_text().replace('cd "$(dirname "$0")/.."','').replace('tests/ime-lifecycle-wayland.c',str(out/'editor.c')).replace('tests/ime-lifecycle-smoke.py',str(out/'test.py'))
subprocess.run(['bash','-c',runner,'provider-test',str(wm/'target/release/mywm')],check=True,cwd=wm)
