ScreenLink - how to build it on Windows
=======================================

WHAT THIS IS
  One Windows program: C# on .NET Framework 4.8, a WinForms window hosting WebView2,
  and a local HTTP/TCP server that the PC page (pc.html) and the phone app talk to.
  Version lives in one place: src/App.cs, "public const string Ver".

WHAT TO INSTALL (the smallest thing that works)
  - .NET SDK 8.0 for Windows x64. Nothing else.
      https://dotnet.microsoft.com/download/dotnet/8.0  ->  "SDK x64"
      Download about 200 MB, installed about 700 MB.
  - Visual Studio is NOT needed. Neither is the .NET Framework SDK: the project takes
    Microsoft.NETFramework.ReferenceAssemblies from NuGet, so the net48 target builds
    with the plain SDK. That NuGet restore needs internet the first time only.
  - Windows 10 or 11, x64.
  - At run time the program needs the WebView2 Runtime. It ships with Windows 11 and
    with recent Windows 10; if it is missing the program says so and offers to install it.

BUILD
  cd exe
  dotnet build -c Release ScreenLink.csproj

  Output: exe/bin/Release/net48/ScreenLink.exe
  It is one exe. The WebView2 DLLs and every page, icon and colour are embedded inside
  it and written to %LOCALAPPDATA%\ScreenLink\app the first time it runs.

  If the build ends with "detached child processes were terminated after bash returned"
  and exit code 1, that is the build sandbox talking, not the compiler. Look for
  "Build succeeded" and "0 Error(s)".

TESTS (optional)
  harness/README.txt has the headless harness: it compiles the same src/*.cs against
  .NET 8 with stubs for the Windows-only parts, serves the real page and the real
  endpoints on 127.0.0.1:18731, and the python scripts in harness/ check the routes,
  the code gate, the buttons and the page.

WHAT IS WHERE
  src/                the program
    Server.cs         HTTP server, every route, settings and the saved state
    Sockets.cs        phone sockets: screen stream (H.264), control socket, frame store
    Windows.cs        screen capture, encoding, monitor handling, the mouse pointer
    Recorder.cs       MJPEG AVI writer (timed frames) and the recording loop
    Cam.cs            the phone camera store and the MJPEG streamer for the PC page
    PhAudio.cs        the phone's sound: the block store and its level, played by Windows.cs
    Firewall.cs       the firewall rule for the port, through COM with netsh as the fallback
    Mic.cs            phone microphone
    Clip.cs           clipboard mirror
    Qr.cs             the pairing QR, drawn in the program (level M, versions 1..10)
    Icons.cs          the eight embedded icon colours
    IconWin.cs        the shipped icon as a Windows Icon
    App.cs            startup, payload extraction, window, tray, single instance
    Lang.cs           the language of the tray and the dialogs
    Marker.cs, Clock.cs, Volume.cs   small helpers
    Stubs.cs          headless stand-ins, used by harness/ only
  exe/ScreenLink.csproj   the build project and the embedded resources list
  exe/app.manifest        DPI and Windows version manifest
  pc.html             the PC page: all five tabs, Arabic and English
  page.html           the page the phone's browser opens
  view.html           the black page that shows only the camera (OBS browser source)
  icons/              the eight colour variants, png + multi-size ico
  icon.png, favicon.png, icon-512.png, icon.ico   the program's own marks
  harness/            headless harness and test scripts
  PROTOCOL-camera-record.md   the phone <-> PC protocol, written for the phone side
  NOTES-build.txt, README.txt  older notes kept as they were
  server.ps1, Start.bat        helpers

RELEASE
  The exe is the release. Copy exe/bin/Release/net48/ScreenLink.exe where it should run
  from. Nothing else has to sit next to it.
