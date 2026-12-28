import subprocess, time, json, os, socket, urllib.request, urllib.error, sys

def lan_ip():
    s=socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(('8.8.8.8',80))
    ip=s.getsockname()[0]; s.close(); return ip
IP=lan_ip()

def state():
    try: return json.load(open('/tmp/pairtest/state.json'))
    except Exception as e: return {}

def up(port=8731):
    try:
        with urllib.request.urlopen(f'http://127.0.0.1:{port}/ping', timeout=1) as r: return r.status==200
    except Exception: return False

def start():
    env=dict(os.environ); env['SCREENLINK_TEST']='1'
    p=subprocess.Popen(['/tmp/pwsh/pwsh','-NoProfile','-File','/tmp/pairtest/server.ps1'],
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, env=env)
    t0=time.time()
    while time.time()-t0<45:
        if up() and state().get('token'): time.sleep(0.6); return p
        time.sleep(0.4)
    raise SystemExit('server did not come up')

def get(url, hdr=None, data=None, method=None):
    req=urllib.request.Request(url, data=data, method=method)
    for k,v in (hdr or {}).items(): req.add_header(k,v)
    try:
        with urllib.request.urlopen(req, timeout=10) as r: return r.status, r.read().decode('utf-8','replace')
    except urllib.error.HTTPError as e: return e.code, e.read().decode('utf-8','replace')
    except Exception as e: return -1, str(e)

def post(url, obj): return get(url, {'Content-Type':'application/json'}, json.dumps(obj).encode(), 'POST')
def stop(p): p.terminate(); p.wait(timeout=15); time.sleep(1)

try: os.remove('/tmp/pairtest/state.json')
except: pass
print('LAN IP', IP, flush=True)

p=start(); st=state(); token=st['token']; pair=st.get('pair','')
print('RUN1 code', token, '| pair len', len(pair), flush=True)
print('1 pair ok       ', get(f'http://{IP}:8731/pair?key={pair}'), flush=True)
print('2 pair wrong    ', get(f'http://{IP}:8731/pair?key='+'0'*len(pair)), flush=True)
print('3 pair none     ', get(f'http://{IP}:8731/pair'), flush=True)
print('4 code ok       ', get(f'http://{IP}:8731/{token}/status')[0], flush=True)
print('5 code wrong    ', get(f'http://{IP}:8731/nope0000/status'), flush=True)
print('6 too short     ', post(f'http://{IP}:8731/{token}/setcode', {'code':'ab'}), flush=True)
print('7 bad chars     ', post(f'http://{IP}:8731/{token}/setcode', {'code':'amr!!'}), flush=True)
print('8 too long      ', post(f'http://{IP}:8731/{token}/setcode', {'code':'a'*33}), flush=True)
print('9 empty         ', post(f'http://{IP}:8731/{token}/setcode', {'code':''}), flush=True)
print('10 good         ', post(f'http://{IP}:8731/{token}/setcode', {'code':'Amr2026'}), flush=True)
print('11 old code     ', get(f'http://{IP}:8731/{token}/status'), flush=True)
print('12 new code     ', get(f'http://{IP}:8731/Amr2026/status')[0], flush=True)
print('13 pair after   ', get(f'http://{IP}:8731/pair?key={pair}')[1][:120], flush=True)
print('14 state        ', json.dumps(state())[:100], flush=True)
stop(p)

p2=start(); st2=state(); token2=st2['token']
print('RUN2 code', token2, '| persisted:', token2=='Amr2026', flush=True)
print('15 pair survives', get(f'http://{IP}:8731/pair?key={pair}')[1][:120], flush=True)
print('16 info pair    ', 'pair' in get(f'http://{IP}:8731/Amr2026/info')[1], flush=True)
print('17 set again    ', post(f'http://{IP}:8731/Amr2026/setcode', {'code':'amr2026'})[1][:80], flush=True)
print('18 case split   ', get(f'http://{IP}:8731/amr2026/status')[0], get(f'http://{IP}:8731/Amr2026/status')[0], flush=True)
stop(p2)
