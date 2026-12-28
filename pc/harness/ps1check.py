import subprocess, time, json, os, urllib.request
os.chdir('/tmp/pairtest')
try: os.remove('/tmp/pairtest/state.json')
except Exception: pass
try: os.remove('/tmp/pairtest/screenlink.log')
except Exception: pass
env=dict(os.environ); env['SCREENLINK_TEST']='1'
p=subprocess.Popen(['/tmp/pwsh/pwsh','-NoProfile','-File','/tmp/pairtest/server.ps1'],
                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=env)
def up():
    try:
        with urllib.request.urlopen('http://127.0.0.1:8731/ping', timeout=1) as r: return r.status==200
    except Exception: return False
t0=time.time()
while time.time()-t0<50:
    if up():
        break
    time.sleep(0.4)
else:
    print('server did not come up'); p.kill(); raise SystemExit(1)
time.sleep(1.0)
st=json.load(open('/tmp/pairtest/state.json')); code=st['token']
import socket as _s
_sock=_s.socket(_s.AF_INET,_s.SOCK_DGRAM); _sock.connect(('8.8.8.8',80)); IP=_sock.getsockname()[0]; _sock.close()
def get(path, body=None):
    u='http://'+IP+':8731/'+code+path
    try:
        if body is None:
            with urllib.request.urlopen(u,timeout=8) as r: return r.read().decode()
        r=urllib.request.Request(u,data=json.dumps(body).encode(),method='POST')
        with urllib.request.urlopen(r,timeout=8) as x: return x.read().decode()
    except Exception as e: return 'ERR '+str(e)
b=get('/status')
print('status len', len(b))
d=json.loads(b)
print('new keys:', {k:d.get(k) for k in ('phoneConns','phoneAgeMs','phoneFrames','ctlSeen','lastCtl','lastCtlWhy','control')})
print('mouse:', get('/mouse', {'type':'click','button':'left','x':0.5,'y':0.5}))
print('move :', get('/mouse', {'type':'move','x':0.2,'y':0.3}))
print('move2:', get('/mouse', {'type':'move','x':0.25,'y':0.35}))
print('key  :', get('/key', {'key':'enter'}))
print('vol  :', get('/volume', {'action':'up'}))
d2=json.loads(get('/status'))
print('after: ctlSeen=%s lastCtl=%r lastCtlWhy=%r' % (d2['ctlSeen'], d2['lastCtl'], d2['lastCtlWhy']))
print('audio/info:', get('/audio/info'))
p.kill()
time.sleep(0.5)
print('=== log ===')
try:
    print(open('/tmp/pairtest/screenlink.log',encoding='utf-8',errors='replace').read()[-1500:])
except Exception as e:
    print('no log', e)
