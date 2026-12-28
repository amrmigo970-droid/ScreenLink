import subprocess, time, json, os, urllib.request, socket
os.chdir('/tmp/pairtest')
try: os.remove('/tmp/pairtest/state.json')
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
    if up(): break
    time.sleep(0.4)
else:
    print('did not come up'); p.kill(); raise SystemExit(1)
time.sleep(0.8)
def post(host, path):
    u='http://'+host+':8731'+path
    try:
        r=urllib.request.Request(u,data=b'{}',method='POST')
        with urllib.request.urlopen(r,timeout=6) as x: return x.status, x.read().decode()
    except Exception as e: return -1, str(e)
sock=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); sock.connect(('8.8.8.8',80)); IP=sock.getsockname()[0]; sock.close()
code=json.load(open('/tmp/pairtest/state.json'))['token']
print('lan quit (token):', post(IP, '/'+code+'/quit'))
print('alive still      :', up())
print('local quit       :', post('127.0.0.1', '/quit'))
time.sleep(2.0)
print('alive after quit :', up())
print('process exited   :', p.poll() is not None)
try: p.kill()
except Exception: pass
print('--- log tail ---')
try: print(open('/tmp/pairtest/screenlink.log',encoding='utf-8').read()[-400:])
except Exception as e: print(e)
