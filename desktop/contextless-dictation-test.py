import os,pathlib,re,sys,time,stat,subprocess
sys.path.insert(0,'/code/tests')
from native_myfm_dnd import Desktop,wait
root=pathlib.Path('/f')
assert not any(root.iterdir()) and stat.S_IMODE(root.stat().st_mode)==0o700
for k in ('pid','mnt','net'):assert os.readlink('/proc/self/ns/'+k)!=os.environ['PARENT_'+k.upper()]
assert not any(pathlib.Path(p).exists() for p in ('/dev/dri','/dev/nvidiactl','/dev/snd','/dev/bus/usb','/dev/fuse'))
class VoiceDesktop(Desktop):
 def launch(self,args,env,tag):
  if tag=='weston-start':args=[a for a in args if not str(a).startswith('--width=') and not str(a).startswith('--height=') and not str(a).startswith('--scale=')]+['--width=1920','--height=1080','--scale=2']
  if tag=='mywm':
   tools=root/'desktop';tools.mkdir()
   mic=tools/'pw-record';mic.write_text('#!/bin/sh\nprintf "start\\n" >> /f/mic-starts\nprintf fixture-owned-sample\nexec sleep 30\n');mic.chmod(0o700)
   (tools/'speech.py').write_text('import pathlib,sys\np=pathlib.Path("/f/decoder-starts")\nwith p.open("a") as f:f.write("start\\n")\ndata=sys.stdin.buffer.read()\nassert data==b"fixture-owned-sample",data\nwith pathlib.Path("/f/decoder-ends").open("a") as f:f.write("end\\n")\nif pathlib.Path("/f/emit").is_file():print("fixture-dictation")\n')
   settings=root/'data'/'mykb';settings.mkdir(parents=True,exist_ok=True)
   (settings/'settings.ini').write_text('[General]\ndictateKey=W\nspeechRoot=/f\n')
   env=dict(env,MYWM_IME_EXEC='/usr/lib/mywm/mykb/mykb-ime',PATH='/f/desktop:/usr/bin',WAYLAND_DEBUG='client')
  return super().launch(args,env,tag)
d=VoiceDesktop(root,pathlib.Path('/code/mywm'),'/weston',os.environ['PARENT_PID'],os.environ['PARENT_MNT'],use_portal=False)
try:
 def log(tag):return (root/(tag+'.log')).read_text(errors='replace')
 def count(name):
  p=root/name;return len(p.read_text().splitlines()) if p.is_file() else 0
 def key(code,down):d.ipc('key',code=code,pressed=down)
 def wire(tag):return re.findall(r'wl_keyboard#\d+\.key\(\d+, \d+, (\d+), (\d+)\)',log(tag))
 def providerkeys():return re.findall(r'zwp_input_method_keyboard_grab_v2#\d+\.key\(\d+, \d+, (\d+), (\d+)\)',log('mywm'))
 wait(lambda:any(o.get('scale')==2.0 for o in d.ipc('outputs')),'scale2')
 with (root/'raw.log').open('wb') as out:raw=subprocess.Popen(['/code/raw'],env=dict(d.env,WAYLAND_DEBUG='client'),stdin=subprocess.PIPE,stdout=out,stderr=subprocess.STDOUT)
 d.procs.append(raw);rid=wait(lambda:next(iter(d.windows()),None),'raw actual window')
 p=d.launch(['/code/myterm'],dict(d.env,WAYLAND_DEBUG='client',SHELL='/bin/sh'),'term')
 ident=wait(lambda:next(iter(set(d.windows())-{rid}),None),'Terminal actual window')
 wait(lambda:re.search(r'zwp_input_method_v2#\d+\.grab_keyboard\(',log('mywm')),'supervised real provider grabbed editor')
 time.sleep(.7)
 print('ACTIVE_EDITOR_PROVIDER_CONFIRMED',flush=True)
 def method_commits():return len(re.findall(r'zwp_input_method_v2#\d+\.commit_string\("fixture-dictation "\)',log('mywm')))
 def client_commits(tag):return len(re.findall(r'zwp_text_input_v3#\d+\.commit_string\("fixture-dictation "\)',log(tag)))
 def deletes():return len(re.findall(r'zwp_input_method_v2#\d+\.delete_surrounding_text\(',log('mywm')))
 def begin(label,emit=True,repeat=False):
  starts=count('mic-starts');nds=count('decoder-starts')
  (root/'emit').unlink(missing_ok=True)
  if emit:(root/'emit').touch()
  key(125,True);key(17,True)
  wait(lambda:count('mic-starts')==starts+1,label+' fake mic start',4)
  wait(lambda:count('decoder-starts')==nds+1,label+' fake decoder start',4)
  if repeat:
   for _ in range(3):key(17,True)
   time.sleep(.2);assert count('mic-starts')==starts+1 and count('decoder-starts')==nds+1
  return starts,nds
 def end():key(17,False);key(125,False)
 def hold(label,tag,active,emit=True,repeat=False):
  starts=count('mic-starts');ends=count('decoder-ends');before=len(wire(tag));p0=len(providerkeys());c0=method_commits();cc0=client_commits(tag);del0=deletes()
  begin(label,emit,repeat);time.sleep(.2);end()
  wait(lambda:count('decoder-ends')==ends+1,label+' decoder end',5)
  if emit:
   if tag=='editor':edcmd('round')
   wait(lambda:method_commits()==c0+1 and client_commits(tag)==cc0+1,label+' exact native marker commit',5)
  time.sleep(.2)
  sent=wire(tag)[before:];pkeys=providerkeys()[p0:]
  print(label,'client=',sent,'provider=',pkeys,'capture=',count('mic-starts'),'decoder=',count('decoder-ends'),'method=',method_commits(),'client_commit=',client_commits(tag),flush=True)
  assert not any(c=='17' for c,_ in sent),sent
  if active:assert not any(c=='17' for c,_ in pkeys),pkeys
  assert count('mic-starts')==starts+1 and deletes()==del0
  if not emit:assert method_commits()==c0
 def rejected(label):
  starts=count('mic-starts');c0=method_commits()
  key(125,True);key(17,True);time.sleep(.5);end();time.sleep(.3)
  assert count('mic-starts')==starts and method_commits()==c0,label
  print(label,'NO_CAPTURE_NO_COMMIT',flush=True)
 # Real old regression: no surrounding snapshot on actual Terminal, yet
 # explicit dictation must insert through native text-input, never key emulation.
 assert not re.search(r'zwp_text_input_v3#\d+\.set_surrounding_text\(',log('term'))
 hold('CONTEXTLESS_TERMINAL', 'term',True,repeat=True)
 hold('CONTEXTLESS_TERMINAL_REPEAT_HOLD','term',True)
 # Escape cancels current recording, and later W-up cannot commit.
 c0=method_commits();ends=count('decoder-ends');begin('ESCAPE_CANCEL')
 key(1,True);key(1,False);time.sleep(.22);end();time.sleep(.5)
 assert method_commits()==c0 and count('decoder-ends')==ends
 print('ESCAPE_CANCEL_NO_COMMIT',flush=True)
 # Focus switch to independent raw client while exact hold remains pressed.
 assert d.windows()[ident]['focused']
 c0=method_commits();ends=count('decoder-ends');before=len(wire('raw'));deac=log('mywm').count('.deactivate(');begin('FOCUS_CANCEL')
 def focus(id):
  d.ipc('focus',id=id)
  if not d.windows()[id]['focused']:
   x,y,w,h=d.windows()[id]['rect']
   d.ipc('pointer',x=x+w//2,y=y+h//2)
   d.ipc('button',code=272,pressed=True);d.ipc('button',code=272,pressed=False)
  wait(lambda:d.windows()[id]['focused'],'actual focus '+str(id),4)
 focus(rid);wait(lambda:log('mywm').count('.deactivate(')>deac,'actual provider deactivation',4);time.sleep(.2);end();time.sleep(.4)
 assert method_commits()==c0 and count('decoder-ends')==ends
 assert not any(c=='17' for c,_ in wire('raw')[before:])
 print('FOCUS_CANCEL_NO_CROSS_EDITOR_COMMIT',flush=True)
 # A fresh native noneditor hold still starts and stops without output.
 hold('INACTIVE_DICTATION','raw',False,emit=False)
 ac=log('mywm').count('.activate(');focus(ident);wait(lambda:log('mywm').count('.activate(')>ac,'actual provider reactivation',4);time.sleep(.3)
 hold('CONTEXTLESS_TERMINAL_REACQUIRED','term',True)
 p.terminate();p.wait(timeout=5);raw.terminate();raw.wait(timeout=5)
 wait(lambda:not d.windows(),'prior clients exited')
 # Native editor can deliberately omit surrounding, then acquire it during
 # capture: that change invalidates the contextless generation.
 with (root/'editor.log').open('wb') as out:ed=subprocess.Popen(['/code/editor'],env=dict(d.env,WAYLAND_DEBUG='client',MYWM_PRIVATE_IME_FIXTURE='1'),stdin=subprocess.PIPE,stdout=out,stderr=subprocess.STDOUT)
 d.procs.append(ed)
 wait(lambda:'READY' in log('editor'),'editor ready')
 def edcmd(line):ed.stdin.write((line+'\n').encode());ed.stdin.flush();time.sleep(.25)
 edcmd('make');eid=wait(lambda:next(iter(d.windows()),None),'native editor actual window')
 d.ipc('focus',id=eid);edcmd('enable-nocaret 0');time.sleep(.7)
 c0=method_commits();ends=count('decoder-ends');begin('SURROUNDING_CHANGE_CANCEL')
 edcmd('surround 0');time.sleep(.4);end();time.sleep(.4)
 assert method_commits()==c0 and count('decoder-ends')==ends
 print('NEW_SURROUNDING_CANCEL_NO_COMMIT',flush=True)
 hold('VALID_SURROUNDING_DICTATION','editor',True)
 edcmd('selected 0')
 rejected('INVALID_SUPPLIED_SNAPSHOT')
 edcmd('disable 0');edcmd('enable-nocaret 0');edcmd('secret 0')
 rejected('SENSITIVE_CONTEXTLESS')
 edcmd('disable 0');edcmd('enable-nocaret 0');edcmd('normal 0')
 c0=method_commits();ends=count('decoder-ends');begin('CONTENT_CHANGE_CANCEL')
 edcmd('secret 0');time.sleep(.35);end();time.sleep(.4)
 assert method_commits()==c0 and count('decoder-ends')==ends
 print('SENSITIVE_CONTENT_CHANGE_CANCEL_NO_COMMIT',flush=True)
 edcmd('disable 0');edcmd('enable-nocaret 0');edcmd('normal 0')
 hold('NATIVE_CONTEXTLESS_REACQUIRED','editor',True)
 # Existing optimistic composition has valid surrounding state; a new
 # dictation must not reinterpret it as contextless or replace live preedit.
 edcmd('surround 0')
 pc=len(re.findall(r'zwp_input_method_v2#\d+\.set_preedit_string\("[^"]+"',log('mywm')))
 key(48,True);key(48,False);time.sleep(.16)
 key(15,True);key(15,False)
 wait(lambda:len(re.findall(r'zwp_input_method_v2#\d+\.set_preedit_string\("[^"]+"',log('mywm')))>pc,'actual nonempty native composition',4)
 edcmd('round')
 rejected('ACTIVE_COMPOSITION')
 key(1,True);key(1,False);edcmd('round')
 print('SUPERVISED_CONTEXTLESS_DICTATION_REGRESSION_PASS',flush=True)
finally:d.close()
