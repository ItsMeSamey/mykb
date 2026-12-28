"""Use MyWM's nested isolated Wayland fixture with mykb as the actual provider."""
from pathlib import Path
import subprocess,sys,os
wm=Path(sys.argv[1]).resolve()
here=Path.cwd()
out=here/'.tmp/provider'
tests=wm/'tests'
editor=(tests/'ime-lifecycle-wayland.c').read_text()
editor=editor.replace('"aé",3,1','"ki hoya ",8,8').replace('if(!s||strcmp(s,"synthetic-commit"))','static char swipe[128]; if(commits[0]==3){if(!s||!*s||strlen(s)>=sizeof swipe||s[strlen(s)-1]!=32)die("bad swipe"); strcpy(swipe,s);swipe[strlen(s)-1]=0;}else if(commits[0]==4){if(!s||!*s||!strcmp(swipe,s))die("unchanged swipe");}else if(!s || strcmp(s,commits[0]==0?"bro":commits[0]==1?"ve":commits[0]==2?"q":commits[0]==5?"first ":"second "))').replace('if(before!=1||after!=0)','if((commits[0]==4?before<2:before!=3)||after!=0)')
editor=editor.replace('else if(sscanf(line,"enable-nocaret', '''else if(!strncmp(line,"secret",6)){zwp_text_input_v3_set_content_type(editor[0],128,8);zwp_text_input_v3_set_surrounding_text(editor[0],"hello ",6,6);zwp_text_input_v3_commit(editor[0]);}
            else if(sscanf(line,"enable-nocaret''')
(out/'editor.c').write_text(editor)
s=(tests/'ime-lifecycle-smoke.py').read_text()
(out/'test.py').write_text(s[:s.index('    m=raw("METHOD")')]+'''
    # No real microphone. Keep the first decoder busy across both holds.
    tools=root/"desktop"
    tools.mkdir()
    mic=tools/"pw-record"
    mic.write_text("#!/bin/sh"+chr(10)+"printf audio"+chr(10)+"exec sleep 5"+chr(10))
    mic.chmod(0o700)
    (tools/"speech.py").write_text(chr(10).join([
        "import pathlib,time,sys","assert sys.stdin.read()=='audio'",
        "mark=pathlib.Path(__file__).with_suffix('.seen')",
        "print('second' if mark.exists() else 'first')","mark.touch()","time.sleep(.45)"]))
    env["PATH"]=str(tools)+":"+env["PATH"]
    ctl_voice,private_voice=socket.socketpair(type=socket.SOCK_DGRAM)
    ctl_voice.settimeout(4)
    env["MYWM_DICTATION"]="1"
    provider=launch([pathlib.Path(__file__).parent/"mykb-ime"],dict(env,WAYLAND_SOCKET=str(provider_socket.fileno())),pass_fds=(provider_socket.fileno(),),stdin=private_voice)
    provider_socket.close()
    private_voice.close()
    assert ctl_voice.recv(2)==b"kw"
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
    once=key(57)
    assert once[3]==2 and once[14]==second[14]+2,once
    twice=key(57)
    assert twice[14]==once[14]+2,twice
    normal=key(30)
    assert normal[14]==twice[14]+2,normal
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
    def move(dx,dy):
        ipc("pointer",x=x+12+dx,y=y+28+dy)
        time.sleep(.07)
    move(324,111)
    ipc("button",code=272,pressed=True)
    for dx,dy in [(135,59),(486,111),(459,59)]:move(dx,dy)
    ipc("button",code=272,pressed=False)
    time.sleep(.3)
    swiped=cmd(a,"round")
    assert swiped[3]==4,swiped
    move(80,17)
    for down in (True,False):ipc("button",code=272,pressed=down)
    time.sleep(.3)
    replaced=cmd(a,"round")
    assert replaced[3:5]==[5,2],replaced
    assert "gesturePairs" in (folder/"settings.ini").read_text()
    (folder/"settings.ini").write_text("[General]"+chr(10)+"speechRoot="+str(root)+chr(10))
    time.sleep(1)
    start=cmd(a,"round")
    for _ in range(2):
        for code in (125,17):ipc("key",code=code,pressed=True)
        time.sleep(.10)
        for code in (17,125):ipc("key",code=code,pressed=False)
    time.sleep(1.4)
    held=cmd(a,"round")
    assert held[3]==7 and held[14]==start[14]+4,(start,held)
    cmd(a,"secret")
    time.sleep(.1)
    secret=key(15)
    assert secret[3]==7 and secret[14]==held[14]+2,secret
    cmd(a,"disable 0")
    time.sleep(.2)
    ctl_voice.send(b"d12345678")
    time.sleep(.15)
    ctl_voice.send(b"u")
    assert ctl_voice.recv(100)==b"t12345678second"
    assert cmd(a,"round")[3]==7
    print("mykb private IME: clipboard dictation, single-space confirmation, Tab → bro → ve, ordinary key, floating q, swipe replacement and training, retained focus, rapid Super+W and sensitive Tab passed")
'''+s[s.index('finally:\n    for p in reversed'):])
runner=(tests/'run-ime-lifecycle.sh').read_text().replace('cd "$(dirname "$0")/.."','').replace('tests/ime-lifecycle-wayland.c',str(out/'editor.c')).replace('tests/ime-lifecycle-smoke.py',str(out/'test.py'))
subprocess.run(['bash','-c',runner,'provider-test',str(wm/'target/release/mywm')],check=True,cwd=wm)
