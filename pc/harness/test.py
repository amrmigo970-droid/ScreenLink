import json, os, socket, time, urllib.request, urllib.error

def lan_ip():
    s=socket.socket(socket.AF_INET, socket.SOCK_DGRAM); s.connect(('8.8.8.8',80))
    ip=s.getsockname()[0]; s.close(); return ip
IP=lan_ip(); PORT=18731

def get(url, data=None, method=None, hdr=None):
    req=urllib.request.Request(url, data=data, method=method)
    for k,v in (hdr or {}).items(): req.add_header(k,v)
    try:
        with urllib.request.urlopen(req, timeout=8) as r: return r.status, r.read()
    except urllib.error.HTTPError as e: return e.code, e.read()
    except Exception as e: return -1, str(e).encode()

def js(url, obj=None, method=None):
    st, b = get(url, json.dumps(obj).encode() if obj is not None else None,
                method or ('POST' if obj is not None else None), {'Content-Type':'application/json'})
    try: return st, json.loads(b.decode())
    except Exception: return st, b[:120]

def wait_up():
    for _ in range(60):
        st,_ = get(f'http://127.0.0.1:{PORT}/ping')
        if st == 200: return True
        time.sleep(0.4)
    return False

assert wait_up(), 'server did not start'
st=json.load(open('/tmp/sl-state.json')); code=st['token']; pair=st['pair']
print('code', code, '| pair len', len(pair))

print('1  local page      ', get(f'http://127.0.0.1:{PORT}/')[0])
print('2  lan status      ', js(f'http://{IP}:{PORT}/{code}/status')[0])
print('3  lan wrong code  ', get(f'http://{IP}:{PORT}/nope0000/status')[0])
print('4  pair ok         ', js(f'http://{IP}:{PORT}/pair?key={pair}'))
BADKEY='0'*len(pair)
print('5  pair wrong      ', js('http://%s:%d/pair?key=%s' % (IP,PORT,BADKEY)))
print('6  pair none       ', js(f'http://{IP}:{PORT}/pair'))
print('7  setcode short   ', js(f'http://{IP}:{PORT}/{code}/setcode', {'code':'ab'}))
print('8  setcode chars   ', js(f'http://{IP}:{PORT}/{code}/setcode', {'code':'a b!'}))
print('9  setcode long    ', js(f'http://{IP}:{PORT}/{code}/setcode', {'code':'x'*33}))
print('10 setcode ok      ', js(f'http://{IP}:{PORT}/{code}/setcode', {'code':'Amr2026'}))
print('11 old code        ', get(f'http://{IP}:{PORT}/{code}/status')[0])
print('12 new code        ', get(f'http://{IP}:{PORT}/Amr2026/status')[0])
print('13 pair after      ', js(f'http://{IP}:{PORT}/pair?key={pair}')[1].get('code'))
print('14 monitors        ', js(f'http://{IP}:{PORT}/Amr2026/monitors'))
print('15 setmon 2        ', js(f'http://{IP}:{PORT}/Amr2026/setmon?i=2'))
st15, d15 = js(f'http://{IP}:{PORT}/Amr2026/status')
print('16 status mon      ', d15.get('mon'), '| w,h', d15.get('w'), d15.get('h'), '| capturing', d15.get('capturing'))
print('17 view            ', get(f'http://{IP}:{PORT}/Amr2026/view')[0])
print('18 icon            ', get(f'http://{IP}:{PORT}/Amr2026/icon.png')[0])
print('19 ping            ', js(f'http://127.0.0.1:{PORT}/ping'))
print('20 clip get        ', js(f'http://{IP}:{PORT}/Amr2026/clip'))
print('21 clip set        ', js(f'http://{IP}:{PORT}/Amr2026/clip', {'text':'hello "x"\nline2'}))
print('22 type            ', js(f'http://{IP}:{PORT}/Amr2026/type', {'text':'مرحبا'}))
print('23 key             ', js(f'http://{IP}:{PORT}/Amr2026/key', {'key':'Enter'}))
print('24 mouse           ', js(f'http://{IP}:{PORT}/Amr2026/mouse', {'type':'click','x':0.5,'y':0.5}))
print('25 volume          ', js(f'http://{IP}:{PORT}/Amr2026/volume', {'action':'mute'}))
print('26 power           ', js(f'http://{IP}:{PORT}/Amr2026/power', {'action':'lock'}))
print('27 info            ', js(f'http://{IP}:{PORT}/Amr2026/info')[1].get('url','')[:40])
print('28 phone status    ', js(f'http://{IP}:{PORT}/Amr2026/phone/status'))
import socket as _s2
def stream_head():
    c=_s2.create_connection((IP,PORT),timeout=6)
    c.sendall(b'GET /Amr2026/stream HTTP/1.1\r\nHost: h\r\n\r\n')
    c.settimeout(3); data=b''
    try:
        while b'\r\n\r\n' not in data:
            b=c.recv(4096)
            if not b: break
            data+=b
    except Exception: pass
    c.close(); return data.split(b'\r\n')[0].decode('utf-8','replace')
print('29 stream testmode ', stream_head())
body=b'hello file body'
st30,d30 = get(f'http://{IP}:{PORT}/Amr2026/up?name=t.txt', body, 'PUT')
print('30 upload          ', st30, d30[:60])
st31,d31 = js(f'http://{IP}:{PORT}/Amr2026/files')
print('31 files           ', d31.get('count'), [f['name'] for f in d31.get('files',[])])
print('32 download        ', get(f'http://{IP}:{PORT}/Amr2026/get?name=t.txt')[1][:20])
print('33 delete          ', js(f'http://{IP}:{PORT}/Amr2026/del?name=t.txt'))
st34,d34 = js(f'http://{IP}:{PORT}/Amr2026/files')
print('34 files after     ', d34.get('count'))
print('35 404             ', get(f'http://{IP}:{PORT}/Amr2026/nothing')[0])

st36,d36 = js(f'http://{IP}:{PORT}/Amr2026/status')
print('36 frame fields    ', d36.get('frameAt'), '| age', d36.get('frameAgeMs'))
st37,d37 = js(f'http://{IP}:{PORT}/Amr2026/info')
cap = d37.get('cap', {}) if isinstance(d37, dict) else {}
print('37 info cap frame  ', cap.get('frameAt'), '| age', cap.get('frameAgeMs'))
# TestMode has no capture at all, so /status must say so rather than invent an age
assert d36.get('frameAt') is None and d36.get('frameAgeMs') is None, d36
print('FRAME FIELDS OK (testmode: null)')

import socket as _s
def raw_req(head, body=b''):
    c=_s.create_connection((IP, PORT), timeout=8)
    c.sendall(head.encode()+body)
    c.shutdown(_s.SHUT_WR)
    data=b''
    while True:
        b=c.recv(4096)
        if not b: break
        data+=b
    c.close()
    return data.decode('utf-8','replace')

r38 = raw_req('PUT /Amr2026/up?name=half.bin HTTP/1.1\r\nHost: h\r\nContent-Length: 100000\r\n\r\n', b'x'*5000)
body38 = r38.split('\r\n\r\n',1)[-1].split('HTTP/1.1')[0]
print('38 truncated      ', r38.split('\r\n')[0], body38[:120])
import json as _j
d38 = _j.loads(body38)
assert r38.startswith('HTTP/1.1 500'), r38[:40]
assert d38.get('ok') is False and d38.get('error') == 'short' and d38.get('got') == 5000 and d38.get('want') == 100000, d38

st39, d39 = js(f'http://{IP}:{PORT}/Amr2026/files')
names = [f['name'] for f in d39.get('files', [])]
print('39 no half file   ', names)
assert 'half.bin' not in names, names

r40 = raw_req('PUT /Amr2026/up?name=nolen.bin HTTP/1.1\r\nHost: h\r\n\r\n')
print('40 no length      ', r40.split('\r\n')[0], r40.split('\r\n\r\n')[-1][:80])
assert r40.startswith('HTTP/1.1 411'), r40[:40]

import glob
parts = glob.glob('/tmp/sl-share/*.part-*')
print('41 no temp left   ', parts)
assert parts == [], parts

st42, d42 = get(f'http://{IP}:{PORT}/Amr2026/up?name=whole.bin', b'y'*4096, 'PUT')
d42 = _j.loads(d42)
print('42 whole upload   ', st42, d42)
assert st42 == 200 and d42.get('ok') is True and d42.get('size') == 4096, d42
import os
assert os.path.getsize('/tmp/sl-share/whole.bin') == 4096
print('UPLOAD INTEGRITY OK')

st43,d43 = js(f'http://{IP}:{PORT}/Amr2026/status')
print('43 ports          ', d43.get('ctl'), d43.get('phone'), d43.get('beacon'), '| lanChanged', d43.get('lanChanged'))
assert d43.get('ctl') is True and d43.get('phone') is True and d43.get('beacon') is True, d43
assert d43.get('lanChanged') == 0, d43.get('lanChanged')

st44,d44 = js(f'http://{IP}:{PORT}/Amr2026/audio/info')
print('44 audio liveness ', d44.get('on'), d44.get('pkts'), d44.get('pktAgeMs'))
assert d44.get('on') is True, d44  # testmode answers a fixed body; the real fields are checked in frame mode

st45,b45 = get(f'http://{IP}:{PORT}/Amr2026/shot.png')
print('45 shot.png       ', st45, len(b45), 'bytes')
assert st45 == 503, st45  # test mode has no capture at all, so no picture is invented
print('PORTS AND AUDIO OK')

st46,d46 = js(f'http://{IP}:{PORT}/Amr2026/status')
print('46 tx fields      ', d46.get('txMs'), d46.get('txMax'), d46.get('txBusy'), d46.get('txBehind'), d46.get('txKbps'))
for k in ('txMs','txMax','txBusy','txBehind','txKbps'):
    assert k in d46 and isinstance(d46[k], int), (k, d46.get(k))
print('TX FIELDS OK')

st47,d47 = js(f'http://{IP}:{PORT}/Amr2026/type', {'text':''})
print('47 type empty     ', d47)
assert d47.get('ok') is False and d47.get('error') == 'empty', d47
st48,d48 = js(f'http://{IP}:{PORT}/Amr2026/type', {'text':'مرحبا بالعالم'})
print('48 type normal    ', d48)
assert d48.get('ok') is True and d48.get('chars') == 13, d48
print('TYPING ANSWER OK')

# buttons: a word, a number and the Android constant all mean the same thing;
# anything else is refused with the value it could not read, never guessed as left
for val, want in [('right','ok'), ('r','ok'), (2,'ok'), ('MOUSEEVENTF_RIGHTDOWN','ok'),
                  ('left','ok'), (1,'ok'), ('middle','ok'), (3,'ok'), (7,'refuse'), ('sideways','refuse')]:
    st49,d49 = js(f'http://{IP}:{PORT}/Amr2026/mouse', {'type':'click','x':0.5,'y':0.5,'button':val})
    good = (d49.get('ok') is True) if want=='ok' else (d49.get('ok') is False and d49.get('error')=='button')
    print('49 button', repr(val), d49)
    assert good, (val, d49)
print('BUTTON VALUES OK')

