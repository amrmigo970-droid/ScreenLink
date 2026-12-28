ScreenLink — phone ⇄ PC protocol (camera, microphone, recording)
==============================================================

Everything here runs over the same HTTP server the app already talks to (default port
8731). There is no second protocol stack: camera frames and record commands are ordinary
HTTP requests on the same host and port as /info, /stream.mjpg and /files.

WHO INITIATES
  The phone drives: it pushes camera frames, pushes microphone audio, and asks for a
  recording to start or stop. The PC answers. The PC page can also start/stop a recording
  and open the recordings folder, but it never pulls frames out of the phone.
  The PC never calls the phone. If the phone stops sending, the PC just shows the camera
  as off.

1. THE CODE (how every request is authenticated)
------------------------------------------------
Every request except /pair must carry the current code, in any ONE of these shapes:

  a) path prefix       GET /<code>/rec/list
  b) header            X-ScreenLink-Code: <code>      (also accepted: X-Code, X-SL-Code)
  c) query             GET /rec/list?code=<code>      (also accepted: k, key, c, token)

The comparison ignores case and surrounding spaces. Use (b) for everything you can: it
keeps the URL stable when the code changes.

GET /pair?key=<pairKey> needs no code and is the way back in.
  -> 200 {"ok":true,"app":"ScreenLink","v":"3.2.0","name":"<pc name>","port":8731,
          "code":"<current code>"}
  -> 200 {"ok":false,"error":"bad_key"}          the pair key is wrong or has rotated

The pair key is 48 hex characters. The app gets it once and keeps it:
  GET /info  ->  {..., "pair":"<pairKey>", "codeMode":"fixed"|"rotating", ...}
Store it. It survives a code change in fixed mode (the default). It rotates in rotating
mode, and then only a new QR scan gets you back in.

WHEN THE CODE CHANGES
  The PC closes every live stream and control socket immediately. Nothing keeps running on
  the old code. A request that still carries the old code gets:

    403 {"ok":false,"error":"code required","why":"stale","changed":true,"pair":"/pair"}

  "why" is one of:
    missing  no code was sent at all
    bad      a code was sent and it is not any recent code
    stale    a code was sent that used to be valid: the code was changed

  On "stale" (or any 403) the app should, without asking the user:
    1. GET /pair?key=<stored pair key>
    2. take "code" from the answer
    3. retry the original request with the new code, and remember it
  If /pair answers bad_key, the only way back is the QR code again.

  A live stream or control socket that the PC closed must be treated as normal, not as a
  failure: reconnect with the current code. The app should not show "connection lost"
  while it still has a way to re-authenticate.

2. CAMERA
---------
Frames are JPEG. The PC keeps only the newest one, so a slow frame is dropped rather than
queued, and the picture can never fall behind.

POST /cam/frame?facing=back|front
  body: one complete JPEG, Content-Type: image/jpeg
  200  {"ok":true}
  200  {"ok":false,"error":"not_jpeg","bytes":N}     the body was not a JPEG
  200  {"ok":false,"error":"bad_size"}               empty, or larger than 12 MB
  One request per frame. The simplest path, and enough for 15 fps on a home network.

POST /cam/stream?facing=back|front
  body: frames back to back, each as [4-byte little-endian length][JPEG bytes], repeated
        until the phone closes the connection.
  200  {"ok":true,"frames":N}                        sent when the phone stops
  Use this for a steady camera feed on one connection. The response arrives only when the
  stream ends, so do not block waiting for it before sending. Length is the JPEG size only.

GET /cam/info
  {"ok":true,"on":true,"facing":"back","w":960,"h":540,"frames":128,"fps":14.8,
   "ageMs":40,"viewers":1,"err":""}
  "on" is true while frames are arriving (last frame under 5 s old).

POST /cam/stop        -> {"ok":true}     clears the picture; the PC shows the camera as off

Suggested capture settings: 960x540 (or 640x480), JPEG quality ~70, 10-15 fps, and turn
the camera off when the app leaves the foreground.

3. MICROPHONE
-------------
Audio is raw PCM: 16-bit little-endian, mono, 16000 Hz. One block is 20 ms = 640 bytes.

POST /mic/stream?rate=16000&ch=1
  body: blocks back to back, each as [4-byte little-endian length][PCM bytes], repeated.
  200  {"ok":true,"blocks":N}     sent when the phone stops

POST /mic/frame
  body: one block of PCM (Content-Length set)
  200  {"ok":true}

GET /mic/info   -> {"ok":true,"on":true,"rate":16000,"ch":1,"blocks":N,"level":0.42,
                    "ageMs":30}
POST /mic/stop  -> {"ok":true}

Send 50 blocks per second. A block may be split differently only if "rate" and "ch" say so
in the query, and the PC records what it is told.

4. RECORDING
------------
The PC records what it is showing: "screen" is the screen mirror the phone is watching,
"camera" is the phone's camera feed. The file is MJPEG AVI, which Windows plays with no
extra software.

POST /rec/start
  body {"source":"screen"|"camera", "name":"optional-label"}
  200 {"ok":true,"id":"rec123456","source":"camera",
       "file":"D:\\ScreenLink\\Recordings\\demo_2026-12-27_03-52-10.avi",
       "dir":"D:\\ScreenLink\\Recordings","fallback":false}
  200 {"ok":false,"error":"already_recording","id":"rec123456"}
  "name" is optional; it is cleaned to letters, digits, - and _, spaces become -, and it is
  cut to 40 characters. The date and time are always appended, so two recordings can never
  overwrite each other. "fallback":true means D: was not there and the file went to the
  program's own Recordings folder instead.

POST /rec/stop
  200 {"ok":true,"id":"rec123456","file":"...","source":"camera","ms":912,"frames":7,
       "bytes":178558,"err":""}
  200 {"ok":false,"error":"not_recording"}

GET /rec/status
  {"ok":true,"recording":true,"id":"rec123456","source":"camera","ms":1212,
   "bytes":178438,"dir":"D:\\ScreenLink\\Recordings"}
  Poll this for the timer in the phone's UI; it is also how the phone learns that the PC
  page started a recording.

GET /rec/list
  {"ok":true,"dir":"...","items":[
    {"id":"demo_2026-12-27_03-52-10.avi","name":"demo_2026-12-27_03-52-10.avi",
     "file":"D:\\...","bytes":178558,"ms":912,"w":960,"h":540,
     "at":"2026-12-27 03:52:11"}]}
  Newest first, 40 at most. "ms" is the real duration read out of the file.

POST /rec/play   {"id":"<name>"}   -> {"ok":true}   plays it on the PC
POST /rec/open   {"id":"<name>"}   -> {"ok":true}   opens Explorer with the file selected
POST /rec/open   {"folder":true}   -> {"ok":true}   opens the recordings folder
GET  /rec/get?id=<name>            -> the .avi bytes, Content-Type video/x-msvideo

"id" is the file name from /rec/list, not a full path.

5. FILES AND FOLDERS
-------------------
GET /files
  {"ok":true,"dir":"D:\\ScreenLink","freeBytes":227641155584,"count":9,
   "files":[{"name":"IMG_2481.HEIC","size":4400000,"time":"2026-12-27 02:12"}]}
  freeBytes is the free space of the drive that folder sits on, in bytes. It is -1 when the
  drive cannot be read (a network path, a drive that just went away). Show it in the files
  tab the way the design does; when it is -1, show "-".

POST /files/open      body {"name":"IMG_2481.HEIC"}
  200 {"ok":true,"name":"IMG_2481.HEIC","path":"D:\\ScreenLink\\IMG_2481.HEIC"}
  200 {"ok":false,"error":"<نص عربي جاهز للعرض>"}
  The name is looked up in the share folder first, then in the recordings folder. Only the
  last segment of the name is used, so it can never point outside those folders. This is the
  folder button on a finished row, and it is what the Android side already calls.

POST /openfolder      body {"path":"D:\\ScreenLink\\IMG_2481.HEIC"}
  Opens Explorer on the PC with that file selected. A path that no longer exists opens its
  folder instead. A folder path opens the folder.
  200 {"ok":true,"path":"D:\\ScreenLink\\IMG_2481.HEIC"}
  200 {"ok":false,"error":"<نص عربي جاهز للعرض>"}      nothing to open, or the PC refused
  Same action as /rec/open, with any path rather than a recording name.

Every refusal on both routes carries "error" as Arabic text written for a person, because
the app shows it as it arrives: "اكتب اسم الملف" when the name is missing, "الملف مش موجود
في مجلد المشاركة ولا في مجلد التسجيلات" when it cannot be found, and "مقدرتش أفتح الفولدر
على الكمبيوتر" when Windows refused.

6. CLIPBOARD MIRROR
-------------------
The PC watches its own Windows clipboard and keeps the last 8 text items. The phone reads
that history and can push text onto the PC clipboard. Text only, and only while the mirror
is on.

GET /clip/history
  {"ok":true,"mirror":true,"count":3,"items":[
    {"id":3,"text":"https://screenlink.app/download","chars":31,"at":"2026-12-27 06:12:01","src":"pc"},
    {"id":2,"text":"كود الاتصال: 8NZUL2QK","chars":19,"at":"2026-12-27 06:09:44","src":"phone"}]}
  Newest first, 8 at most. "text" is cut to 400 characters here; use /clip/get for the whole
  thing. "src" is "pc" when it was copied on the computer and "phone" when the phone put it
  there. "mirror":false means the history is frozen and nothing new is being collected.

GET /clip/get?id=3
  200 {"ok":true,"id":3,"text":"<the whole text>","chars":812,"at":"..."}
  200 {"ok":false,"error":"no such item"}

POST /clip/push          body {"text":"anything"}
  200 {"ok":true,"id":4,"chars":812}
  Puts the text on the Windows clipboard AND into the history as src:"phone". This is the
  phone's "الصق على الكمبيوتر" button. It works with the mirror off as well: pushing is an
  explicit action, the mirror only controls what the PC collects on its own.

POST /clip/mirror        body {"on":true}   (or {"on":false})
  200 {"ok":true,"mirror":true}
  The "مرآة الحافظة" switch. Off: the PC stops reading its clipboard and stops adding to the
  history. The 8 items already there stay readable.

POST /clip/clear
  200 {"ok":true}

Notes for the phone side
  - Poll /clip/history when the clipboard tab is open, not in the background.
  - The PC only ever stores text. An image or a file copied on the computer is skipped, not
    stored as a placeholder.
  - Two identical copies in a row are one item: the PC does not add a duplicate.

7. PHONE STATUS (battery, network)
----------------------------------
The PC shows the phone's battery and network in its status card, so the phone has to say.
Send it as a heartbeat: once when the app connects, then every 20-30 seconds, and at once
when the value changes (charging started, WiFi dropped).

POST /phone/info        body {"battery":87,"charging":true,"network":"wifi","rssi":-52}
  200 {"ok":true}
  battery   integer 0-100, or -1 when unknown
  charging  true/false
  network   "wifi" | "mobile" | "ethernet" | "none"
  rssi      optional integer, dBm, negative (WiFi signal strength)

GET /phone/info
  {"ok":true,"on":true,"battery":87,"charging":true,"network":"wifi","rssi":-52,"ageMs":1200}
  "on" is false and "ageMs" keeps growing once the PC has not heard from the phone for 90
  seconds, so the card can show the phone as away instead of showing a stale battery.
  The same numbers also appear inside /status as "battery", "charging", "network", "rssi"
  and "phoneAgeMs", so the PC page needs one poll and not two.

The phone sends this on its own; the PC never asks for it.

8. ERRORS
---------
Every JSON answer has "ok". A refusal is 200 with "ok":false and an "error" word, except
the code check, which is 403 with "error":"code required" and a "why".

9. WHAT THE PHONE SIDE MUST NOT DO
----------------------------------
  - Do not cache the code in the URL path and reuse it after a change: use the header, and
    re-pair on 403.
  - Do not send camera or microphone data through the control socket (the CTL1/8732 path);
    that one is for phone-screen H.264 and remote control only.
  - Do not wait for the response of /cam/stream or /mic/stream before sending frames.
  - Do not start a second recording: /rec/start answers already_recording and the existing
    recording keeps going.
