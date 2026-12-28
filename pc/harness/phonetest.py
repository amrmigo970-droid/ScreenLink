import json, socket, struct, time, urllib.request

def lan():
    s=socket.socket(socket.AF_INET,socket.SOCK_DGRAM); s.connect(('8.8.8.8',80)); ip=s.getsockname()[0]; s.close(); return ip
IP=lan(); PORT=18731; PH=18732
st=json.load(open('/tmp/sl-state.json')); code=st['token']
urllib.request.urlopen(f'http://{IP}:{PORT}/pair?key='+st['pair'],timeout=5).read()

def status():
    with urllib.request.urlopen(f'http://{IP}:{PORT}/{code}/phone/status',timeout=6) as r: return json.loads(r.read().decode())

def frame(n):
    return struct.pack('<I', n) + bytes([7]) * n

def phone_connect():
    p=socket.create_connection((IP,PH),timeout=6)
    p.sendall(('SLV2 %s 720 1280\n' % code).encode())
    return p

def send_frames(p, k=10):
    for i in range(k):
        p.sendall(frame(2000))
        time.sleep(0.05)

print('A status before phone :', status())

# no phone: the viewer stream must answer at once and close
v=socket.create_connection((IP,PORT),timeout=6)
v.sendall(f'GET /{code}/phone/stream HTTP/1.1\r\nHost: {IP}\r\n\r\n'.encode())
v.settimeout(4)
head=b''
t0=time.time()
try:
    while b'\r\n\r\n' not in head and time.time()-t0<4:
        c=v.recv(1)
        if not c: break
        head+=c
except Exception as e: pass
print('B viewer without phone:', head.split(b'\r\n')[0].decode(errors='replace'))
try: v.close()
except Exception: pass

# a phone connects and sends frames
p=phone_connect(); send_frames(p)
time.sleep(0.4)
print('C status with phone   :', status())

v=socket.create_connection((IP,PORT),timeout=6)
v.sendall(f'GET /{code}/phone/stream HTTP/1.1\r\nHost: {IP}\r\n\r\n'.encode())
v.settimeout(4)
head=b''
while b'\r\n\r\n' not in head:
    c=v.recv(1)
    if not c: break
    head+=c
print('D viewer with phone   :', head.split(b'\r\n')[0].decode(errors='replace'))
got=0
t0=time.time()
while time.time()-t0 < 3:
    try:
        d=v.recv(65536)
        if not d: break
        got+=len(d)
    except Exception: break
print('E bytes from the mirror:', got)

# the phone stops sending
p.close()
time.sleep(2.8)
print('F status after phone left:', status())
v.settimeout(3)
eof=False
try:
    while True:
        d=v.recv(65536)
        if not d: eof=True; break
except Exception as e:
    eof = 'timeout'
print('G viewer stream ended  :', eof)
try: v.close()
except Exception: pass

# it comes back
p2=phone_connect(); send_frames(p2, 6)
time.sleep(0.4)
print('H status when back    :', status())
v2=socket.create_connection((IP,PORT),timeout=6)
v2.sendall(f'GET /{code}/phone/stream HTTP/1.1\r\nHost: {IP}\r\n\r\n'.encode())
v2.settimeout(4)
head=b''
while b'\r\n\r\n' not in head:
    c=v2.recv(1)
    if not c: break
    head+=c
print('I viewer again        :', head.split(b'\r\n')[0].decode(errors='replace'))
got=0
t0=time.time()
while time.time()-t0 < 2:
    try:
        d=v2.recv(65536)
        if not d: break
        got+=len(d)
    except Exception: break
print('J bytes again         :', got)
p2.close(); v2.close()
