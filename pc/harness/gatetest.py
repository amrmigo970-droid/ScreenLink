import json, socket, time, urllib.request, sys

def lan():
    s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.connect(('8.8.8.8',80)); ip=s.getsockname()[0]; s.close(); return ip
IP=lan(); PORT=18731
st=json.load(open('/tmp/sl-state.json')); code=st['token']
def req(path, body=None):
    u=f'http://{IP}:{PORT}/{code}{path}'
    try:
        if body is None:
            with urllib.request.urlopen(u,timeout=8) as x: return x.status, x.read().decode()
        d=json.dumps(body).encode()
        r=urllib.request.Request(u,data=d,method='POST')
        with urllib.request.urlopen(r,timeout=8) as x: return x.status, x.read().decode()
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode()
    except Exception as e:
        return -1, str(e)

def status():
    _, b = req('/status')
    return json.loads(b)

def show(tag):
    d=status()
    print(f'{tag}: control={d.get("control")} phoneConns={d.get("phoneConns")} phoneAgeMs={d.get("phoneAgeMs")} phoneFrames={d.get("phoneFrames")} ctlSeen={d.get("ctlSeen")} lastCtl={d.get("lastCtl")!r} lastCtlWhy={d.get("lastCtlWhy")!r} viewers={d.get("viewers")} audioOn={d.get("audioOn")} audioPktAgeMs={d.get("audioPktAgeMs")}')
    return d

# pair first
urllib.request.urlopen(f'http://{IP}:{PORT}/pair?key='+st['pair'],timeout=5).read()
show('A no viewer')
print('B move with gate closed:', req('/mouse', {'type':'move','x':0.4,'y':0.6}))
show('C after refused move')

# open a stream viewer
s=socket.create_connection((IP,PORT),timeout=8)
s.sendall(f'GET /{code}/stream.mjpg HTTP/1.1\r\nHost: {IP}\r\n\r\n'.encode())
s.settimeout(3)
try: s.recv(4096)
except Exception as e: print('stream recv:', e)
time.sleep(1.6)
show('D viewer open')
print('E click with viewer:', req('/mouse', {'type':'click','button':'right','x':0.5,'y':0.5}))
print('F bad button:', req('/mouse', {'type':'click','button':'sideways','x':0.5,'y':0.5}))
print('G key:', req('/key', {'key':'enter'}))
print('H volume:', req('/volume', {'action':'up'}))
show('I after accepted commands')

# the audio header, from the real streamer
a=socket.create_connection((IP,PORT),timeout=8)
a.sendall(f'GET /{code}/audio.pcm HTTP/1.1\r\nHost: {IP}\r\n\r\n'.encode())
a.settimeout(3)
head=b''
try:
    while b'\r\n\r\n' not in head:
        c=a.recv(1)
        if not c: break
        head+=c
except Exception as e:
    print('audio head recv:', e)
print('J audio header:', head.decode(errors='replace').split('\r\n')[0:2])
time.sleep(2.4)
a.close()
print('K audio/info:', req('/audio/info')[1])

s.close()
time.sleep(2.2)
show('L viewer closed')
print('M move after close:', req('/mouse', {'type':'move','x':0.1,'y':0.1}))
