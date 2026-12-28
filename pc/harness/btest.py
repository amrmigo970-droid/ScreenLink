import socket, subprocess, time, json, threading, os
LOG='/tmp/tbuild/b.log'
try: os.remove(LOG)
except Exception: pass
s=socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(('0.0.0.0',18734))
s.settimeout(0.5)
pkts=[]
env=dict(os.environ); env['SL_LOG']=LOG
p=subprocess.Popen(['/workspace/.dotnet/dotnet','bin/Release/net8.0/t.dll','beacon'],
                   stdout=subprocess.PIPE, stderr=subprocess.STDOUT, env=env, text=True)
t0=time.time()
while time.time()-t0 < 39:
    try:
        d,a=s.recvfrom(4096)
        pkts.append((round(time.time()-t0,2), a[0], d.decode()))
    except socket.timeout:
        pass
out=p.stdout.read(); p.wait()
s.close()
print(out.strip())
print('packets', len(pkts))
for t,src,b in pkts[:4]: print(' ', t, src, b)
print(' ...')
for t,src,b in pkts[-3:]: print(' ', t, src, b)
gaps=[round(pkts[i+1][0]-pkts[i][0],2) for i in range(len(pkts)-1)]
print('gaps min/max', (min(gaps) if gaps else None), (max(gaps) if gaps else None))
codes=set(json.loads(b)['code'] for _,_,b in pkts)
print('codes seen', codes)
first_new=[t for t,_,b in pkts if json.loads(b)['code']=='new999']
print('first new-code packet at', first_new[0] if first_new else None, 's (rotation was at 5.0)')
keys=set()
for _,_,b in pkts: keys |= set(json.loads(b).keys())
print('keys', sorted(keys))
print('--- log ---')
try: print(open(LOG,encoding='utf-8').read())
except Exception as e: print('no log', e)
