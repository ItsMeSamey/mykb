import hashlib, json, os, socket, ssl, subprocess, tempfile
# An explicit QA target uses an ephemeral synthetic certificate, never the
# live desktop TLS identity or the user's clipboard history.
with tempfile.TemporaryDirectory(prefix="mykb-qa-tls-",dir=".tmp") as tls_dir:
    tls_dir=os.path.abspath(tls_dir)
    subprocess.run(["openssl","req","-x509","-newkey","rsa:2048","-nodes","-days","1",
                    "-subj","/CN=mykb-qa","-keyout",tls_dir+"/dc.key","-out",tls_dir+"/dc.pem"],
                   check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    env=dict(os.environ,QT_QPA_PLATFORM='offscreen',MYKB_QA_TLS_DIR=tls_dir)
    for key in ("DISPLAY","WAYLAND_DISPLAY","WAYLAND_SOCKET","QT_PLUGIN_PATH",
                "QT_QPA_GENERIC_PLUGINS","QT_QPA_PLATFORMTHEME","QT_STYLE_OVERRIDE"):
        env.pop(key,None)
    for key in ("HOME","XDG_DATA_HOME","XDG_CONFIG_HOME","XDG_STATE_HOME","XDG_CACHE_HOME","XDG_RUNTIME_DIR"):
        directory=os.path.join(tls_dir,key.lower())
        os.mkdir(directory,0o700)
        env[key]=directory
    # Do not contact an existing user or system session bus.
    env["DBUS_SESSION_BUS_ADDRESS"]="unix:path="+tls_dir+"/no-session-bus"
    env["DBUS_SYSTEM_BUS_ADDRESS"]="unix:path="+tls_dir+"/no-system-bus"
    p = subprocess.Popen(['.tmp/mykb-qa','--test'],env=env,stdout=subprocess.PIPE,text=True)
    try:
        port,pin=p.stdout.readline().split()
        def send(**fields):
            with socket.create_connection(('127.0.0.1',int(port)),5) as sock, ssl._create_unverified_context().wrap_socket(sock) as s:
                assert hashlib.sha256(s.getpeercert(True)).hexdigest().startswith(pin[:64])
                s.sendall((json.dumps(dict({'code':pin[64:], 'items':['phone fixture']},**fields))+'\n').encode())
                return json.loads(s.makefile('rb').read() or '{}')
        assert not send(code='wrong')
        assert send()['now']==''
        import base64,uuid,struct
        version="batch1-06b71c5e26474955"
        assert "projection" not in send(base=version,seen="")
        digest=lambda s:hashlib.sha256(s.encode()).hexdigest()
        phone="Zarvexa\t\t3"
        meta=dict(base=version,seen="",desktopHash=digest(""),modelHash=digest(""),phoneHash=digest(phone))
        assert send(**meta)["phoneHash"]==digest("")
        assert "phoneHash" not in send(**meta,words="broken")
        assert send(**meta,words=phone)["phoneHash"]==digest(phone)
        assert "projection" not in send(**meta)
        assert "words" not in send(**meta)
        assert send(**dict(meta,desktopHash=digest("stale")))["words"]==""
        assert send(**dict(meta,phoneHash=digest("")),words="")["phoneHash"]==digest("")
        assert send(**meta)["phoneHash"]!=digest(phone)
        assert send(**meta,words=phone)["phoneHash"]==digest(phone)
        row=bytes([0,3,127]+[0]*63+[0,127]+[0]*62)
        feature=lambda n:base64.b64encode(row*n).decode()
        def batch(n):return dict(base=version,seen="",batch=str(uuid.uuid4()),words="Zarvexa\t\t3",features=feature(n))
        for req in [batch(127),batch(129),dict(batch(128),base="old"),dict(batch(128),features="bad"),dict(batch(128),words="two words\t\t2")]:
            assert "accepted" not in send(**req)
        first=batch(128)
        a=send(**first)
        assert a["accepted"]==first["batch"] and a["base"]==version
        blob=base64.b64decode(a["projection"])
        assert len(blob)==32768 and struct.unpack_from("<H",blob,2)[0]>32768
        same=dict(meta,seen=a["revision"],modelHash=digest(a["projection"]))
        assert "projection" not in send(**same)
        assert send(**dict(same,modelHash=digest("lost")))["projection"]==a["projection"]
        assert send(**first)["revision"]==a["revision"]
        assert "projection" not in send(base=version,seen=a["revision"])
        assert "projection" not in send()
        b=send(**batch(128))
        assert b["revision"]!=a["revision"]
        assert send(**first)["revision"]==b["revision"]
        assert "projection" not in send(base="other")
        print("Batch size, model version, retry, stale batch, checkpoint and clipboard-only sync passed")
        cmd=json.dumps(dict(id='one',text='phone fixture'))
        r=send(set=cmd,test=True)
        assert r['now']=='phone fixture' and r['set']['text']=='desktop fixture'
        assert send(set=cmd)['items']==['phone fixture']
        assert 'set' not in send(ack=r['set']['id'])
        print('TLS, session binding, separate histories, both directions, retry and ack passed')
    finally:
        if p.poll() is None: p.terminate()
        p.wait()

# Exercise the wake handshake without a live Central account or real clipboard.
with tempfile.TemporaryDirectory(prefix="mykb-qa-runtime-",dir=".tmp") as runtime, socket.socket(socket.AF_UNIX) as listener:
    runtime=os.path.abspath(runtime)
    # A fixture listener failure must never wake the real user service.
    guard=runtime+"/bin"
    os.mkdir(guard,0o700)
    with open(guard+"/systemctl","w") as script:
        script.write("#!/bin/sh\nprintf 'QA wake refused an unexpected service start\\n' >&2\nexit 99\n")
    os.chmod(guard+"/systemctl",0o700)
    env=dict(os.environ,XDG_RUNTIME_DIR=runtime,PATH=guard+":"+os.environ["PATH"])
    listener.bind(runtime+'/dev.mykb.launch')
    listener.listen()
    listener.settimeout(2)
    for value in (b'0',b'\1'):
        a,b=socket.socketpair()
        with a,b:
            task=subprocess.Popen(['python3','desktop/wake','socket'],stdin=b,stdout=b,env=env)
            a.sendall(value)
            assert task.wait(timeout=4)==(0 if value==b'\1' else 1)
            if value==b'\1':
                assert a.recv(1)==b'\1'
                with listener.accept()[0] as dest:
                    assert dest.recv(8)==b'wake'
    subprocess.run(['python3','desktop/wake','change'],env=env,check=True,timeout=6)
    with listener.accept()[0] as dest:
        assert dest.recv(8)==b'wake'
    print('Socket and file notification checks passed')
