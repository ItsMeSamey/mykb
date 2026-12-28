import hashlib, json, os, socket, ssl, subprocess
p = subprocess.Popen(['desktop/run','--test'],env=dict(os.environ,QT_QPA_PLATFORM='offscreen'),stdout=subprocess.PIPE,text=True)
try:
    port,pin=p.stdout.readline().split()
    def send(**fields):
        with socket.create_connection(('127.0.0.1',int(port)),5) as sock, ssl._create_unverified_context().wrap_socket(sock) as s:
            assert hashlib.sha256(s.getpeercert(True)).hexdigest().startswith(pin[:64])
            s.sendall((json.dumps(dict({'code':pin[64:], 'items':['phone fixture']},**fields))+'\n').encode())
            return json.loads(s.makefile('rb').read() or '{}')
    assert not send(code='wrong')
    assert send()['now']==''
    version="fed1-8082d66f-501ff53b-ed6a7b0d-c1c3e712"
    assert "weights" not in send(model="old",weights="word\t\t3")
    good="2 3"+" 0.1"*15
    for bad in [good+" 1",good.replace("0.1","nan"),good.replace("0.1","0.2"),"0 0"+" 1"*15]:
        assert "updates" not in send(model=version,weights="",updates=bad)
    for _ in range(2):
        assert send(model=version,weights="",updates=good)["updates"]=="0 0"+" 0"*15
        assert send(model=version,updates=good,weights="word\t\t3")["weights"]==""
    cmd=json.dumps(dict(id='one',text='phone fixture'))
    r=send(set=cmd,test=True)
    assert r['now']=='phone fixture' and r['set']['text']=='desktop fixture'
    assert send(set=cmd)['items']==['phone fixture']
    assert 'set' not in send(ack=r['set']['id'])
    print('TLS, session binding, separate histories, both directions, retry and ack passed')
finally:
    if p.poll() is None: p.terminate()
    p.wait()
