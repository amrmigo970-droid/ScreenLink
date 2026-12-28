import json, socket, time, urllib.request, urllib.error
def lan_ip():
    s=socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(('8.8.8.8',80)); ip=s.getsockname()[0]; s.close(); return ip
IP=lan_ip(); PORT=18731
def get(url, hdr=None):
    req=urllib.request.Request(url)
    for k,v in (hdr or {}).items(): req.add_header(k,v)
    try:
        with urllib.request.urlopen(req, timeout=8) as r: return r.status, r.read()
    except urllib.error.HTTPError as e: return e.code, e.read()
for _ in range(60):
    if get(f'http://127.0.0.1:{PORT}/ping')[0]==200: break
    time.sleep(0.4)
code=json.load(open('/tmp/sl-state.json'))['token']
st,b=get(f'http://{IP}:{PORT}/{code}/')
print('lan page', st, len(b), 'base href injected:', (('<base href="/%s/">' % code).encode() in b))
st,b=get(f'http://{IP}:{PORT}/', {'Host':'192.168.1.50:%d'%PORT})
print('lan page no code ->', st, b[:40])
st,b=get(f'http://{IP}:{PORT}/{code}/pc')
print('lan pc page', st, len(b), 'is pc.html:', b'phonecv' in b)
