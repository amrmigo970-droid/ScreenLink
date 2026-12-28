Harness — how to run the checks from NOTES-build.txt
====================================================

/tmp is scratch and may be gone. Recreate the three harness dirs from this folder:

1) ENDPOINTS + BUTTON VALUES  (the exe's server code, headless, Linux)
   mkdir -p /tmp/tbuild && cp Program.cs test.py gatetest.py phonetest.py btest.py page_test.py t.csproj /tmp/tbuild/
   # t.csproj compiles src/Sockets.cs, src/Server.cs, src/Stubs.cs, src/Marker.cs,
   # src/Clock.cs, src/Volume.cs, src/Lang.cs + Program.cs. Stubs.cs holds the headless
   # CaptureService/AudioTap stand-ins — when you add a CaptureService member, add it there too.
   cd /tmp/tbuild && dotnet build -c Release t.csproj
   dotnet bin/Release/net8.0/t.dll &        # listens on 127.0.0.1:18731
   python3 -u test.py                        # expect: 48 cases + "BUTTON VALUES OK"

2) PAIRING / CODE / ROUTES  (server.ps1 under pwsh)
   mkdir -p /tmp/pairtest && cp t.py ps1check.py quitcheck.py server.ps1(from the build dir) /tmp/pairtest/
   cd /tmp/pairtest && rm -f state.json && python3 -u t.py     # expect 18 cases, case 18 = "200 403"

3) INLINE C# BLOCK AS C# 5
   mkdir -p /tmp/cscheck && cp p.csproj /tmp/cscheck/
   extract between "$cs = @'" and "'@" from server.ps1 into /tmp/cscheck/block.cs
   cd /tmp/cscheck && dotnet build -c Release p.csproj         # expect 0 errors
   (keep any Payload.cs renamed away if you had one)

4) PAGE JS + RENDER
   node --check on the concatenated <script> blocks of pc.html.
   Headless render of the real page (the harness serves /workspace/build281/pc.html):
     start the harness, then
     google-chrome --headless --disable-gpu --no-sandbox --hide-scrollbars \
       --window-size=1280,900 --virtual-time-budget=12000 --user-data-dir=/tmp/crX \
       --screenshot=/downloads/x.png "http://127.0.0.1:18731/"
   JS errors: add --enable-logging=stderr --v=0 and grep the stderr for Uncaught/TypeError.

Kill a stale harness:  ss -ltnp | awk '/:18731/'   then kill that pid
(never `pkill -f t.dll` — the pattern matches your own shell command line and kills it.)
