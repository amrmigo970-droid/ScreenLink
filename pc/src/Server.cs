using System;
using System.Collections.Generic;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Threading;

namespace ScreenLink {

public class Srv {
    public static Srv I;

    public bool TestMode = false;
    // set by the window: quitting from the PC page is the same quit as the tray menu
    public Action OnQuit = null;
    // set by the harness so the refusal can be proved without a phone attached
    public bool GateForceOff = false;
    public bool GateForceOn = false;
    public string Root = "";
    public string ShareDir = "";
    // Files picked on the PC and meant for the phone wait in the temp folder, not in the
    // folder the phone's own files land in. A file he already had on the PC has no
    // business leaving a copy in the folder he opens to look at what the phone sent.
    public string OutDir = "";
    static bool outSwept = false;
    void OutReady() {
        if (OutDir == null || OutDir.Length == 0) {
            try { OutDir = Path.Combine(Path.GetTempPath(), "ScreenLink-out"); } catch { OutDir = ""; }
        }
        try { if (OutDir.Length > 0) { Directory.CreateDirectory(OutDir); } } catch { }
        if (outSwept || OutDir.Length == 0) { return; }
        outSwept = true;
        try {
            string[] old = Directory.GetFiles(OutDir);
            for (int i = 0; i < old.Length; i++) {
                try { File.Delete(old[i]); } catch { }
            }
        } catch { }
    }
    string OutFull(string name) {
        OutReady();
        if (OutDir.Length == 0 || name == null || name.Length == 0) { return null; }
        try {
            string f = Path.GetFullPath(Path.Combine(OutDir, name));
            if (!f.StartsWith(Path.GetFullPath(OutDir))) { return null; }
            return f;
        } catch { return null; }
    }
    string ShareFull(string name) {
        if (name == null || name.Length == 0) { return null; }
        try {
            string f = Path.GetFullPath(Path.Combine(ShareDir, name));
            if (!f.StartsWith(Path.GetFullPath(ShareDir))) { return null; }
            return f;
        } catch { return null; }
    }
    // the five settings he can change, saved beside the code so they survive a restart
    public string Qual = "mid";
    public int MonPref = 1;
    public bool Auto = false;
    public bool Hidden = false;
    // drawn into the captured frame, so the phone sees where the pointer is
    public bool CursorOn = true;
    // when a phone connects, ask it for the microphone on its own
    public bool MicAuto = false;
    // the phone's microphone is a thing the PC asks for over the control channel. What the
    // app answers goes here, so the page can say why no sound is arriving instead of
    // leaving him guessing.
    public string MicAck = "";
    public int MicAckTick = 0;
    public bool MicAsked = false;

    // "M 1" starts the phone's microphone, "M 0" stops it. The phone answers on the same
    // socket with "M ok 1" or "M no <why>"; an app that does not know the command simply
    // says nothing, and the page then reports that no audio is arriving.
    public string AskMic(bool on) {
        MicAck = ""; MicAckTick = 0; MicAsked = on;
        string r = "none";
        try { r = PushToPhone("M " + (on ? "1" : "0")); } catch { r = "none"; }
        try { CtlLog.Now("mic ask " + (on ? "on" : "off") + " -> " + r); } catch { }
        return r;
    }
    // The phone's own sound, not its microphone. "A 1" opens the phone's sound stream,
    // "A 0" closes it, "A 2" mutes it without closing. The app answers "A ok ..." or
    // "A no <why>" on the control socket.
    public bool PhOn = false;
    public bool PhMuted = false;
    // what we believe the phone's own mute is set to. "A 2" flips it on the phone, so it is
    // only sent when the belief and the wanted state differ; a flip sent twice would leave
    // the phone muted while the page says it is playing.
    public bool PhPhoneMuted = false;
    public string PhAck = "";
    public int PhAckTick = 0;
    public bool PhAsked = false;
    public string AskPh(int cmd) {
        PhAck = ""; PhAckTick = 0;
        if (cmd == 1) { PhAsked = true; } else if (cmd == 0) { PhAsked = false; }
        string r = "none";
        try { r = PushToPhone("A " + cmd); } catch { r = "none"; }
        try { CtlLog.Now("phone audio ask A " + cmd + " -> " + r); } catch { }
        return r;
    }
    // the port to try first on the next start (0 = the default 8731)
    public int PortPref = 0;
    // accept the phone's camera frames. Off means /cam/* refuses, which is what the
    // camera switch in the settings page turns off.
    public bool CamOn = true;
    public string Theme = "dark";
    // picture settings he can change at runtime, saved so they survive a restart
    public int QWidth = 960;
    public int QLevel = 50;
    public int QFps = 30;
    public string Acc = "amber";
    byte[] QrPng = null;
    string QrPngFor = "";
    // true once /quality sets the picture size: until then any saved qw/qq are what an
    // older build happened to write, and they must not override the default
    public bool QUserSet = false;
    // what the page sees and the PC cannot: hardware or software decode, and why its mirror
    // stream ended. Reported by the page, read back in /status.
    public string DiagHw = "";
    public string DiagEnd = "";
    public int DiagTick = 0;
    public string StatePath = "";
    public int Port = 8731;
    public string Token = "";
    public string PairKey = "";
    public string Mode = "saved";
    // fixed: the code stays, and a device that paired before keeps coming back on its own.
    // rotating: a new code after every session and the pair key dies with it, so the phone
    // has to be handed the new code again. Default fixed is today's behaviour.
    public string CodeMode = "fixed";
    int lastLanTick = 0;
    int lastRotTick = 0;
    bool sessHad = false;
    // A code that has just stopped being current is remembered only so a refused request
    // can be told why. "the code changed" is a different thing from "wrong code", and the
    // phone needs the difference to re-pair instead of showing a dead end. A retired code
    // never lets anyone in: the check below only names it.
    class RetiredCode { public string Code; public int Tick; }
    readonly List<RetiredCode> retired = new List<RetiredCode>();
    readonly object codeSync = new object();
    public int CodeChangedTick = 0;
    // what the phone says about itself: battery, charging, network. It is a heartbeat, so
    // an old value must not read as a current one - PhoneTick is when it last spoke.
    public int PhoneBattery = -1;
    public bool PhoneCharging = false;
    public string PhoneNetwork = "";
    public int PhoneRssi = 0;
    public int PhoneTick = 0;
    // Text the PC page sends to the phone used to exist only as one write on the control
    // socket: no phone connected meant the text was gone and the page never said so. Now
    // it is kept for two minutes (ten lines at most) and goes out when the phone connects.
    class PhoneOutItem { public int Id; public string Line; public int T; }
    readonly List<PhoneOutItem> phoneOut = new List<PhoneOutItem>();
    readonly object phoneOutSync = new object();
    int phoneOutId = 0;
    // the real version: this string is what the About card and the update check show
    public string Version = Program.Ver;
    public string NetProfile = "unknown";
    public List<string> LanIps = new List<string>();
    public string LanUrl = "";

    long lanSeen = 0;
    // requests from the network that carried a missing, wrong or retired code. A phone that
    // reaches this counter got through the firewall, so it says where the problem is not.
    long codeRefused = 0;
    long frameCount = 0;
    DateTime t0 = DateTime.UtcNow;

    string sigOffer = null;
    string sigAnswer = null;
    List<string> pcCand = new List<string>();
    List<string> phoneCand = new List<string>();

    TcpListener lsn = null;
    volatile bool running = false;

    public static readonly object SigLock = new object();

    // ---------- lifecycle ----------

    public bool Start(int first) {
        I = this;
        for (int p = first; p < first + 12; p++) {
            try {
                TcpListener l = new TcpListener(System.Net.IPAddress.Any, p);
                l.Start();
                lsn = l;
                Port = p;
                break;
            } catch { lsn = null; }
        }
        if (lsn == null) { return false; }
        running = true;
        Thread t = new Thread(AcceptLoop);
        t.IsBackground = true;
        t.Start();
        if (!TestMode) {
            // the gate changes by itself; a line at every change is the difference between
            // "the pad is dead" and "the phone is not connected"
            Thread gt = new Thread(delegate() {
                bool wasOpen = false;
                bool sawOne = false;
                while (running) {
                    bool nowOpen = false;
                    try { nowOpen = ControlOk(); } catch { }
                    if (!sawOne || nowOpen != wasOpen) {
                        CtlLog.Now("gate " + (nowOpen ? "open" : "closed") + " " + Gate.Why());
                        wasOpen = nowOpen;
                        sawOne = true;
                    }
                    Thread.Sleep(500);
                }
            });
            gt.IsBackground = true;
            gt.Start();
        }
        return true;
    }

    public void Stop() {
        running = false;
        try { if (lsn != null) { lsn.Stop(); } } catch { }
        lsn = null;
    }

    void AcceptLoop() {
        while (running) {
            try {
                TcpClient c = lsn.AcceptTcpClient();
                // small frames written one at a time: without this the stack waits for
                // more data before sending, which is felt as lag on the mirror
                try { c.NoDelay = true; } catch { }
                TcpClient cc = c;
                Thread t = new Thread(delegate() { try { Handle(cc); } catch { } });
                t.IsBackground = true;
                t.Start();
            } catch {
                if (!running) { break; }
                Thread.Sleep(150);
            }
        }
    }

    // ---------- helpers ----------

    public static string CleanName(string n) {
        try { n = System.Uri.UnescapeDataString(n == null ? "" : n); } catch { }
        n = Path.GetFileName(n == null ? "" : n);
        char[] bad = Path.GetInvalidFileNameChars();
        for (int i = 0; i < bad.Length; i++) { n = n.Replace(bad[i].ToString(), "_"); }
        if (n == null || n.Trim().Length == 0) { n = "file"; }
        if (n.Length > 120) { n = n.Substring(0, 120); }
        return n;
    }

    public static string FreeName(string dir, string name) {
        string b = Path.GetFileNameWithoutExtension(name);
        string e = Path.GetExtension(name);
        string cand = name;
        int i = 1;
        while (File.Exists(Path.Combine(dir, cand)) || Directory.Exists(Path.Combine(dir, cand))) {
            cand = b + " (" + i + ")" + e;
            i++;
        }
        return cand;
    }

    public static string Mime(string n) {
        string e = (Path.GetExtension(n) == null ? "" : Path.GetExtension(n)).ToLower();
        switch (e) {
            case ".jpg": case ".jpeg": return "image/jpeg";
            case ".png": return "image/png";
            case ".gif": return "image/gif";
            case ".webp": return "image/webp";
            case ".mp4": return "video/mp4";
            case ".mov": return "video/quicktime";
            case ".mkv": return "video/x-matroska";
            case ".webm": return "video/webm";
            case ".mp3": return "audio/mpeg";
            case ".m4a": return "audio/mp4";
            case ".wav": return "audio/wav";
            case ".pdf": return "application/pdf";
            case ".txt": return "text/plain; charset=utf-8";
            case ".zip": return "application/zip";
        }
        return "application/octet-stream";
    }

    public static string JStr(string json, string key) {
        if (json == null) { return null; }
        string pat = "\"" + key + "\"";
        int i = json.IndexOf(pat, StringComparison.Ordinal);
        if (i < 0) { return null; }
        i = json.IndexOf(':', i + pat.Length);
        if (i < 0) { return null; }
        i++;
        while (i < json.Length && (json[i] == ' ' || json[i] == '\t' || json[i] == '\r' || json[i] == '\n')) { i++; }
        if (i >= json.Length) { return null; }
        if (json[i] != '"') { return null; }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.Length) {
            char ch = json[i];
            if (ch == '"') { return sb.ToString(); }
            if (ch == '\\' && i + 1 < json.Length) {
                char n = json[i + 1];
                i += 2;
                switch (n) {
                    case 'n': sb.Append('\n'); break;
                    case 'r': sb.Append('\r'); break;
                    case 't': sb.Append('\t'); break;
                    case 'b': sb.Append('\b'); break;
                    case 'f': sb.Append('\f'); break;
                    case '"': sb.Append('"'); break;
                    case '\\': sb.Append('\\'); break;
                    case '/': sb.Append('/'); break;
                    case 'u':
                        if (i + 4 <= json.Length) {
                            try { sb.Append((char)Convert.ToInt32(json.Substring(i, 4), 16)); } catch { }
                            i += 4;
                        }
                        break;
                    default: sb.Append(n); break;
                }
                continue;
            }
            sb.Append(ch);
            i++;
        }
        return sb.ToString();
    }

    // the raw token for a key: a quoted string comes back unquoted, a number comes back
    // as its digits. The button can arrive either way and both must be understood.
    public static string JRaw(string json, string key) {
        if (json == null) { return null; }
        string pat = "\"" + key + "\"";
        int i = json.IndexOf(pat, StringComparison.Ordinal);
        if (i < 0) { return null; }
        i = json.IndexOf(':', i + pat.Length);
        if (i < 0) { return null; }
        i++;
        while (i < json.Length && (json[i] == ' ' || json[i] == '\t' || json[i] == '\r' || json[i] == '\n')) { i++; }
        if (i >= json.Length) { return null; }
        if (json[i] == '"') { return JStr(json, key); }
        int st = i;
        while (i < json.Length && json[i] != ',' && json[i] != '}' && json[i] != ' ' && json[i] != '\r' && json[i] != '\n') { i++; }
        return json.Substring(st, i - st);
    }

    public static double JNum(string json, string key, double dflt) {
        if (json == null) { return dflt; }
        string pat = "\"" + key + "\"";
        int i = json.IndexOf(pat, StringComparison.Ordinal);
        if (i < 0) { return dflt; }
        i = json.IndexOf(':', i + pat.Length);
        if (i < 0) { return dflt; }
        i++;
        while (i < json.Length && (json[i] == ' ' || json[i] == '\t')) { i++; }
        int s = i;
        while (i < json.Length && (char.IsDigit(json[i]) || json[i] == '-' || json[i] == '.' || json[i] == 'e' || json[i] == 'E' || json[i] == '+')) { i++; }
        if (i <= s) { return dflt; }
        try { return double.Parse(json.Substring(s, i - s), System.Globalization.CultureInfo.InvariantCulture); } catch { return dflt; }
    }

    public static string FixCand(string txt, string ip) {
        if (txt == null || ip == null || ip.Length == 0) { return txt; }
        try {
            return System.Text.RegularExpressions.Regex.Replace(txt,
                @"(candidate:\S+\s+\d+\s+\w+\s+\d+\s+)[A-Za-z0-9\-\.]+\.local(\s+\d+\s+typ\s+\w+)",
                "${1}" + ip + "${2}");
        } catch { return txt; }
    }

    // ---------- request ----------

    void Handle(TcpClient client) {
        NetworkStream s = client.GetStream();
        bool handed = false;
        string remoteIp = "";
        try {
            s.ReadTimeout = 15000;
            try {
                IPEndPoint ep = (IPEndPoint)client.Client.RemoteEndPoint;
                remoteIp = ep.Address.ToString();
                if (remoteIp == "::1") { remoteIp = "::1"; }
                if (remoteIp.StartsWith("::ffff:")) { remoteIp = remoteIp.Substring(7); }
            } catch { }

            MemoryStream ms = new MemoryStream();
            byte[] buf = new byte[4096];
            int hdrEnd = -1;
            while (ms.Length < 131072) {
                int n = s.Read(buf, 0, buf.Length);
                if (n <= 0) { break; }
                ms.Write(buf, 0, n);
                byte[] all = ms.ToArray();
                for (int i = 0; i + 3 < all.Length; i++) {
                    if (all[i] == 13 && all[i + 1] == 10 && all[i + 2] == 13 && all[i + 3] == 10) { hdrEnd = i; break; }
                }
                if (hdrEnd >= 0) { break; }
            }
            if (hdrEnd < 0) { return; }

            byte[] raw = ms.ToArray();
            string head = Encoding.UTF8.GetString(raw, 0, hdrEnd);
            byte[] leftover = new byte[raw.Length - (hdrEnd + 4)];
            Buffer.BlockCopy(raw, hdrEnd + 4, leftover, 0, leftover.Length);

            string[] lines = head.Split(new string[] { "\r\n" }, StringSplitOptions.None);
            if (lines.Length == 0) { return; }
            string[] first = lines[0].Split(' ');
            if (first.Length < 2) { return; }
            string method = first[0].ToUpper();
            string target = first[1];

            Dictionary<string, string> headers = new Dictionary<string, string>();
            for (int i = 1; i < lines.Length; i++) {
                int ci = lines[i].IndexOf(':');
                if (ci > 0) {
                    string k = lines[i].Substring(0, ci).Trim().ToLower();
                    headers[k] = lines[i].Substring(ci + 1).Trim();
                }
            }

            string path = target;
            string query = "";
            int qi = target.IndexOf('?');
            if (qi >= 0) { path = target.Substring(0, qi); query = target.Substring(qi + 1); }

            bool isLocal = (remoteIp == "127.0.0.1" || remoteIp == "::1" || remoteIp == "");
            if (!isLocal) { Interlocked.Increment(ref lanSeen); }
            int nowTick2 = System.Environment.TickCount;
            // the PC's own address is not the phone: the PC page must not keep a session alive
            if (!isLocal && !LanIps.Contains(remoteIp)) { lastLanTick = nowTick2; }
            CheckSession(nowTick2);

            if (path == "/pair") {
                // pairing is the one route a saved device may call without the current code
            } else if (!isLocal) {
                string why;
                string gp = GatePath(path, query, headers, out why);
                if (gp == null) {
                    // "code required" on its own told the phone nothing: it could not tell a
                    // missing code from a wrong one from a code that had just been changed,
                    // so it showed a dead end. The body now names the case and the way back.
                    System.Threading.Interlocked.Increment(ref codeRefused);
                    SendText(s, "403 Forbidden", "application/json; charset=utf-8",
                        "{\"ok\":false,\"error\":\"code required\",\"why\":\"" + why +
                        "\",\"changed\":" + ((why == "stale") ? "true" : "false") +
                        ",\"pair\":\"/pair\"}", "");
                    return;
                }
                path = gp;
            }

            Dictionary<string, string> qs = new Dictionary<string, string>();
            if (query.Length > 0) {
                string[] parts = query.Split('&');
                for (int i = 0; i < parts.Length; i++) {
                    string kv = parts[i];
                    int eq = kv.IndexOf('=');
                    if (eq > 0) { qs[kv.Substring(0, eq)] = kv.Substring(eq + 1); }
                    else if (kv.Length > 0) { qs[kv] = ""; }
                }
            }

            MaybeRedetect();
            string outPath = Dispatch(s, client, method, path, qs, headers, leftover, remoteIp, isLocal, ref handed);
            if (!handed) { SendText(s, "404 Not Found", "text/plain; charset=utf-8", "not found", ""); }
        } catch {
        } finally {
            if (!handed) {
                try { s.Close(); } catch { }
                try { client.Close(); } catch { }
            }
        }
    }

    // ---------- the code ----------

    // The code may arrive as the first path segment, in a header, or in the query. The
    // phone has used all three shapes at different times, and a device that is refused
    // for the shape it picked reads exactly like a wrong code.
    string GatePath(string path, string query, Dictionary<string, string> headers, out string why) {
        why = "missing";
        string given = "";
        string[] hk = new string[] { "x-screenlink-code", "x-code", "x-sl-code" };
        for (int i = 0; i < hk.Length; i++) {
            if (given.Length == 0 && headers.ContainsKey(hk[i])) { given = headers[hk[i]]; }
        }
        if (given.Length == 0 && headers.ContainsKey("authorization")) {
            string a = headers["authorization"].Trim();
            if (a.Length > 7 && a.Substring(0, 7).ToLower() == "bearer ") { given = a.Substring(7); }
        }
        if (given.Length == 0) { given = QueryCode(query); }
        given = given.Trim();

        string p = StripCode(path, Token);
        if (p != null) { return p; }
        if (given.Length > 0 && SameCode(given, Token)) { return path; }

        lock (codeSync) {
            for (int i = 0; i < retired.Count; i++) {
                RetiredCode r = retired[i];
                if (SameCode(given, r.Code) || StripCode(path, r.Code) != null) { why = "stale"; return null; }
            }
        }
        if (given.Length > 0) { why = "bad"; }
        return null;
    }

    // "/CODE/stream.mjpg" -> "/stream.mjpg", "/CODE" -> "/", anything else -> null
    static string StripCode(string path, string code) {
        if (path == null || code == null || code.Length == 0) { return null; }
        if (path.Length == code.Length + 1 && path[0] == '/' && path.Substring(1).Equals(code, StringComparison.OrdinalIgnoreCase)) { return "/"; }
        if (path.Length > code.Length + 1 && path[0] == '/' && path[code.Length + 1] == '/' &&
            path.Substring(1, code.Length).Equals(code, StringComparison.OrdinalIgnoreCase)) {
            return path.Substring(code.Length + 1);
        }
        return null;
    }

    static bool SameCode(string a, string b) {
        if (a == null || b == null || a.Length == 0 || a.Length != b.Length) { return false; }
        return string.Compare(a, b, StringComparison.OrdinalIgnoreCase) == 0;
    }

    static string QueryCode(string query) {
        if (query == null || query.Length == 0) { return ""; }
        string[] keys = new string[] { "code", "k", "key", "c", "token" };
        string[] parts = query.Split('&');
        for (int i = 0; i < keys.Length; i++) {
            for (int j = 0; j < parts.Length; j++) {
                int eq = parts[j].IndexOf('=');
                if (eq <= 0) { continue; }
                if (!parts[j].Substring(0, eq).Equals(keys[i], StringComparison.OrdinalIgnoreCase)) { continue; }
                string v = parts[j].Substring(eq + 1);
                try { v = Uri.UnescapeDataString(v.Replace("+", " ")); } catch { }
                if (v.Length > 0) { return v; }
            }
        }
        return "";
    }

    // The code changed. Everything that was let in with the old one is closed here, on the
    // spot: he watched a stream keep running on a code that no longer existed and said it
    // must not happen. A change logs everything out, and /pair is the way back in.
    void DropSessions(string why) {
        CodeChangedTick = System.Environment.TickCount;
        try { Streamer.DropAll(); } catch { }
        try { CamStreamer.DropAll(); } catch { }
        try { CtlCast.DropAll(); } catch { }
        try { PhoneCast.DropAll(); } catch { }
        WatchOn = false;
        try { CtlLog.Now("code changed (" + why + "): every session on the old code was closed"); } catch { }
    }

    void Retire(string prev) {
        CodeChangedTick = System.Environment.TickCount;
        if (prev == null || prev.Length == 0) { return; }
        if (SameCode(prev, Token)) { return; }
        lock (codeSync) {
            for (int i = 0; i < retired.Count; i++) {
                if (SameCode(retired[i].Code, prev)) { retired[i].Tick = System.Environment.TickCount; return; }
            }
            RetiredCode r = new RetiredCode();
            r.Code = prev;
            r.Tick = System.Environment.TickCount;
            retired.Insert(0, r);
            while (retired.Count > 4) { retired.RemoveAt(retired.Count - 1); }
        }
    }

    // a name that came out of the recordings list goes back into a query string encoded,
    // so the recording routes read their id through this
    static string Qd(Dictionary<string, string> qs, string k) {
        if (!qs.ContainsKey(k)) { return ""; }
        string v = qs[k];
        try { v = Uri.UnescapeDataString(v.Replace("+", " ")); } catch { }
        return v;
    }

    string Q(Dictionary<string, string> qs, string k, string dflt) {
        if (qs.ContainsKey(k)) { return qs[k]; }
        return dflt;
    }

    int Qi(Dictionary<string, string> qs, string k, int dflt) {
        if (!qs.ContainsKey(k)) { return dflt; }
        try { return int.Parse(qs[k]); } catch { return dflt; }
    }

    // ---------- body ----------

    static string ReadBody(NetworkStream s, byte[] leftover, long len) {
        MemoryStream ms = new MemoryStream();
        if (leftover != null && leftover.Length > 0) {
            int n0 = (int)Math.Min((long)leftover.Length, len);
            ms.Write(leftover, 0, n0);
        }
        byte[] buf = new byte[8192];
        while (ms.Length < len) {
            int want = (int)Math.Min((long)buf.Length, len - ms.Length);
            int n = s.Read(buf, 0, want);
            if (n <= 0) { break; }
            ms.Write(buf, 0, n);
        }
        return Encoding.UTF8.GetString(ms.ToArray());
    }

    // Reads the request body through one place, so a body that arrives with a
    // Content-Length ends when that many bytes are read instead of waiting for a close the
    // client will never send. left < 0 means "until the connection ends".
    static int BodyRead(NetworkStream s, byte[] pre, ref int prePos, ref long left, byte[] buf, int off, int want) {
        if (want <= 0) { return 0; }
        if (left >= 0) {
            if (left <= 0) { return 0; }
            if (want > left) { want = (int)left; }
        }
        int r;
        if (pre != null && prePos < pre.Length) {
            r = Math.Min(want, pre.Length - prePos);
            Buffer.BlockCopy(pre, prePos, buf, off, r);
            prePos += r;
        } else {
            r = s.Read(buf, off, want);
        }
        if (r > 0 && left > 0) { left -= r; }
        return r;
    }

    // a refusal the phone can show as it is: the text is already written for a person
    static string ErrJson(string msg) {
        return "{\"ok\":false,\"error\":\"" + Esc(msg) + "\"}";
    }

    // the phone's own numbers, and how old they are
    public string PhoneInfoJson() {
        int age = (PhoneTick == 0) ? -1 : unchecked(System.Environment.TickCount - PhoneTick);
        bool on = (age >= 0 && age < 90000);
        // a phone that went away comes back as a new connection, so the microphone request
        // has to be able to happen again
        if (!on) { MicAsked = false; PhAsked = false; }
        return "{\"ok\":true,\"on\":" + (on ? "true" : "false") +
               ",\"battery\":" + PhoneBattery + ",\"charging\":" + (PhoneCharging ? "true" : "false") +
               ",\"network\":\"" + Esc(PhoneNetwork) + "\",\"rssi\":" + PhoneRssi +
               ",\"ageMs\":" + age + "}";
    }

    // free space of the drive a folder is on, in bytes; -1 when it cannot be read
    public static long FreeBytes(string dir) {
        try {
            string root = Path.GetPathRoot(Path.GetFullPath(dir));
            if (root == null || root.Length == 0) { return -1; }
            System.IO.DriveInfo d = new System.IO.DriveInfo(root);
            return d.AvailableFreeSpace;
        } catch { return -1; }
    }

    // Explorer with the file selected. A path that is not there opens its folder instead,
    // so the button never does nothing.
    public static bool ShowInFolder(string p) {
        try {
            if (p == null) { p = ""; }
            p = p.Trim();
            if (p.Length == 0) { return false; }
            if (Directory.Exists(p)) {
                System.Diagnostics.Process.Start("explorer.exe", "\"" + p + "\"");
                return true;
            }
            if (File.Exists(p)) {
                System.Diagnostics.Process.Start("explorer.exe", "/select,\"" + p + "\"");
                return true;
            }
            string dir = Path.GetDirectoryName(p);
            if (dir != null && dir.Length > 0 && Directory.Exists(dir)) {
                System.Diagnostics.Process.Start("explorer.exe", "\"" + dir + "\"");
                return true;
            }
            return false;
        } catch { return false; }
    }

    static byte[] ReadBodyBytes(NetworkStream s, byte[] leftover, long len) {
        MemoryStream ms = new MemoryStream();
        if (leftover != null && leftover.Length > 0) {
            int n0 = (int)Math.Min((long)leftover.Length, len);
            ms.Write(leftover, 0, n0);
        }
        byte[] buf = new byte[65536];
        while (ms.Length < len) {
            int want = (int)Math.Min((long)buf.Length, len - ms.Length);
            int n = s.Read(buf, 0, want);
            if (n <= 0) { break; }
            ms.Write(buf, 0, n);
        }
        return ms.ToArray();
    }

    static string ReadBodyText(NetworkStream s, byte[] leftover, Dictionary<string, string> headers, int max) {
        long len = 0;
        if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
        if (len <= 0) { return ""; }
        if (len > max) { len = max; }
        return ReadBody(s, leftover, len);
    }

    // returns how many bytes actually reached the file; why says what went wrong, if
    // anything did. A short read, a full disk and a dropped connection all end up here
    // as a count that does not match the declared length.
    static long ReceiveToFile(NetworkStream s, byte[] leftover, long len, string path, out string why) {
        why = "";
        FileStream fs = null;
        long written = 0;
        try {
            fs = File.Open(path, FileMode.CreateNew, FileAccess.Write);
            if (leftover != null && leftover.Length > 0) {
                long n0 = Math.Min((long)leftover.Length, len);
                fs.Write(leftover, 0, (int)n0);
                written = n0;
            }
            byte[] buf = new byte[65536];
            while (written < len) {
                int want = (int)Math.Min((long)buf.Length, len - written);
                int n = s.Read(buf, 0, want);
                if (n <= 0) { why = "short"; break; }
                fs.Write(buf, 0, n);
                written += n;
            }
            fs.Flush(true);
        } catch (System.Exception ex) {
            string m = (ex.Message == null) ? "" : ex.Message.ToLower();
            why = (m.IndexOf("space") >= 0 || m.IndexOf("disk") >= 0) ? "disk" : "short";
            if (written <= 0) { why = "write"; }
        } finally { try { if (fs != null) { fs.Close(); } } catch { } }
        return written;
    }

    // ---------- response ----------

    static void SendHeaders(NetworkStream s, string status, string ctype, long len, string extra) {
        string h = "HTTP/1.1 " + status + "\r\nContent-Type: " + ctype + "\r\nContent-Length: " + len +
                   "\r\nCache-Control: no-store\r\nConnection: close\r\n" + extra + "\r\n";
        byte[] hb = Encoding.ASCII.GetBytes(h);
        s.Write(hb, 0, hb.Length);
    }

    static void SendBytes(NetworkStream s, string status, string ctype, byte[] body, string extra) {
        string h = "HTTP/1.1 " + status + "\r\nContent-Type: " + ctype + "\r\nContent-Length: " + body.Length +
                   "\r\nCache-Control: no-store, no-cache\r\nPragma: no-cache\r\nConnection: close\r\n" + extra + "\r\n";
        byte[] hb = Encoding.ASCII.GetBytes(h);
        s.Write(hb, 0, hb.Length);
        if (body.Length > 0) { s.Write(body, 0, body.Length); }
        s.Flush();
    }

    static void SendText(NetworkStream s, string status, string ctype, string text, string extra) {
        SendBytes(s, status, ctype, Encoding.UTF8.GetBytes(text == null ? "" : text), extra);
    }

    static void SendFileStream(NetworkStream s, string path, string ctype, string dispName) {
        FileStream fs = File.Open(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
        try {
            string safe = "";
            for (int i = 0; i < dispName.Length; i++) {
                char c = dispName[i];
                safe += (c >= 32 && c <= 126) ? c.ToString() : "_";
            }
            SendHeaders(s, "200 OK", ctype, fs.Length, "Content-Disposition: attachment; filename=\"" + safe + "\"\r\n");
            byte[] buf = new byte[65536];
            int n;
            while ((n = fs.Read(buf, 0, buf.Length)) > 0) { s.Write(buf, 0, n); }
            s.Flush();
        } finally { fs.Close(); }
    }

    // ---------- routes ----------

    string Dispatch(NetworkStream s, TcpClient client, string method, string path,
                    Dictionary<string, string> qs, Dictionary<string, string> headers,
                    byte[] leftover, string remoteIp, bool isLocal, ref bool handed) {

        if (path == "/" || path == "/index.html" || path == "/pc") {
            string hostHdr = headers.ContainsKey("host") ? headers["host"] : "";
            string file = "page.html";
            if (path == "/pc" || hostHdr.StartsWith("localhost") || hostHdr.StartsWith("127.0.0.1") || hostHdr.StartsWith("[::1]")) { file = "pc.html"; }
            string fp = Path.Combine(Root, file);
            if (File.Exists(fp)) {
                byte[] bytes = File.ReadAllBytes(fp);
                if (!isLocal) {
                    string html = Encoding.UTF8.GetString(bytes);
                    html = html.Replace("<head>", "<head><base href=\"/" + Token + "/\">");
                    bytes = Encoding.UTF8.GetBytes(html);
                }
                SendBytes(s, "200 OK", "text/html; charset=utf-8", bytes, "");
            } else {
                SendText(s, "404 Not Found", "text/plain; charset=utf-8", "missing page", "");
            }
            return null;
        }

        if (path == "/stream.mjpg" || path == "/stream") {
            int w = Qi(qs, "w", 1280);
            int q = Qi(qs, "q", 55);
            if (TestMode) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no stream in test mode", "");
            } else {
                // same two settings the phone-mirror socket already uses: no Nagle delay
                // and a send buffer of about one and a half frames, so the kernel cannot
                // build a multi-frame backlog that shows up as lag on the phone
                try { client.NoDelay = true; } catch { }
                try { client.SendBufferSize = 65536; } catch { }
                CaptureService.SetQuality(w, q);
                CaptureService.Resume();
                // No frame at all means the capture is not running. A silent 200 would leave
                // the phone on a black screen with nothing to show him; 503 says "no picture
                // yet" in the one way the app can report. A frame that is merely old still
                // streams: the viewer then sees the last picture, which is the truth.
                byte[] first = null;
                long sq0 = 0;
                for (int i = 0; i < 12; i++) {
                    lock (FrameStore.Sync) { first = FrameStore.Peek(out sq0); }
                    if (first != null && first.Length > 0) { break; }
                    System.Threading.Thread.Sleep(100);
                }
                if (first == null || first.Length == 0) {
                    SendText(s, "503 Service Unavailable", "application/json; charset=utf-8",
                        "{\"ok\":false,\"error\":\"no_frame\",\"why\":\"no picture yet\"}", "");
                    return null;
                }
                Streamer.ServeAsync(s);
                handed = true;
            }
            return null;
        }

        if (path == "/shot.jpg" || path == "/frame") {
            int w = Qi(qs, "w", 1280);
            int q = Qi(qs, "q", 55);
            if (!TestMode) { CaptureService.SetQuality(w, q); }
            byte[] jpg = null;
            bool lockHit = false;
            if (!TestMode) { try { lockHit = SessionLock.Stop(); } catch { } }
            if (!lockHit) { jpg = TestMode ? null : CaptureService.Latest(); }
            if (jpg == null || jpg.Length == 0) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no frame yet", "");
            } else {
                Interlocked.Increment(ref frameCount);
                double el = (DateTime.UtcNow - t0).TotalSeconds;
                double fps = el > 0 ? Math.Round(frameCount / el, 1) : 0;
                SendBytes(s, "200 OK", "image/jpeg", jpg, "X-Avg-Fps: " + fps.ToString(System.Globalization.CultureInfo.InvariantCulture) + "\r\n");
                try { CapClock.Served(); } catch { }
            }
            return null;
        }

        if (path == "/info") {
            string stats = "{\"capw\":0,\"caph\":0,\"frames\":0,\"ms\":0,\"capfps\":0,\"error\":\"test\"}";
            if (!TestMode) { try { stats = CaptureService.Stats(); } catch { } }
            double el = (DateTime.UtcNow - t0).TotalSeconds;
            double fps = el > 0 ? Math.Round(frameCount / el, 1) : 0;
            string lkf = "\"lock\":false,\"lockAt\":0,\"lockInfo\":\"test\"";
            if (!TestMode) { try { lkf = SessionLock.Fields(); } catch { } }
            string json = "{\"url\":\"" + LanUrl + "\",\"port\":" + Port +
                          ",\"name\":\"" + Esc(SafeMachineName()) + "\",\"v\":\"" + Esc(Version) + "\"" +
                          ",\"served\":" + frameCount +
                          ",\"servefps\":" + fps.ToString(System.Globalization.CultureInfo.InvariantCulture) +
                          ",\"pair\":\"" + PairKey + "\",\"codeMode\":\"" + CodeMode + "\",\"cap\":" + stats + "," + lkf + "}";
            SendText(s, "200 OK", "application/json", json, "");
            return null;
        }

        if (path == "/signal/offer") {
            if (method == "POST") {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string pcIp = LanIps.Count > 0 ? LanIps[0] : "";
                lock (SigLock) {
                    sigOffer = FixCand(ReadBody(s, leftover, len), pcIp);
                    sigAnswer = null;
                    pcCand = new List<string>();
                    phoneCand = new List<string>();
                }
                SendText(s, "200 OK", "application/json", "{\"ok\":true}", "");
            } else {
                string o;
                lock (SigLock) { o = sigOffer; }
                if (o == null) { SendText(s, "200 OK", "application/json", "{\"offer\":null}", ""); }
                else { SendText(s, "200 OK", "application/json; charset=utf-8", "{\"offer\":" + o + "}", ""); }
            }
            return null;
        }

        if (path == "/signal/answer") {
            if (method == "POST") {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                lock (SigLock) { sigAnswer = FixCand(ReadBody(s, leftover, len), remoteIp); }
                SendText(s, "200 OK", "application/json", "{\"ok\":true}", "");
            } else {
                string a;
                lock (SigLock) { a = sigAnswer; }
                if (a == null) { SendText(s, "200 OK", "application/json", "{\"answer\":null}", ""); }
                else { SendText(s, "200 OK", "application/json; charset=utf-8", "{\"answer\":" + a + "}", ""); }
            }
            return null;
        }

        if (path == "/signal/cand") {
            string role = Q(qs, "role", "pc");
            if (method == "POST") {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                string pcIp = LanIps.Count > 0 ? LanIps[0] : "";
                lock (SigLock) {
                    if (role == "pc") { pcCand.Add(FixCand(body, pcIp)); } else { phoneCand.Add(FixCand(body, remoteIp)); }
                }
                SendText(s, "200 OK", "application/json", "{\"ok\":true}", "");
            } else {
                int since = Qi(qs, "since", 0);
                StringBuilder sb = new StringBuilder();
                int total;
                lock (SigLock) {
                    List<string> list = (role == "pc") ? pcCand : phoneCand;
                    total = list.Count;
                    sb.Append("{\"cands\":[");
                    bool firstOut = true;
                    for (int i = since; i < list.Count; i++) {
                        if (!firstOut) { sb.Append(","); }
                        sb.Append(list[i]);
                        firstOut = false;
                    }
                    sb.Append("],\"next\":");
                    sb.Append(total);
                    sb.Append("}");
                }
                SendText(s, "200 OK", "application/json; charset=utf-8", sb.ToString(), "");
            }
            return null;
        }

        if (path == "/signal/reset") {
            lock (SigLock) {
                sigOffer = null;
                sigAnswer = null;
                pcCand = new List<string>();
                phoneCand = new List<string>();
            }
            SendText(s, "200 OK", "application/json", "{\"ok\":true}", "");
            return null;
        }

        if (path == "/capture/pause") {
            if (!TestMode) { try { CaptureService.Pause(); } catch { } }
            SendText(s, "200 OK", "application/json", "{\"ok\":true,\"paused\":true}", "");
            return null;
        }

        if (path == "/capture/resume") {
            if (!TestMode) { try { CaptureService.Resume(); } catch { } }
            SendText(s, "200 OK", "application/json", "{\"ok\":true,\"paused\":false}", "");
            return null;
        }

        if (path == "/shot.png") {
            if (TestMode) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no frame yet", "");
            } else {
                byte[] png = null;
                try { png = CaptureService.ShotPng(); } catch { }
                if (png == null || png.Length == 0) {
                    // capture is stopped, or the session is locked: say so rather than
                    // serve a picture that is not what the stream would show
                    SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no frame yet", "");
                } else {
                    SendBytes(s, "200 OK", "image/png", png, "");
                    try { CapClock.Served(); } catch { }
                }
            }
            return null;
        }

        if (path == "/watching") {
            if (method == "POST") {
                long wl = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out wl); }
                string wb = ReadBody(s, leftover, wl);
                string onRaw = JRaw(wb, "on");
                bool on = false;
                if (onRaw != null) {
                    string v = onRaw.Trim().ToLowerInvariant();
                    on = (v == "true" || v == "1" || v == "on" || v == "yes");
                }
                WatchOn = on;
                WatchTick = System.Environment.TickCount;
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"watching\":" + (on ? "true" : "false") + ",\"control\":" + (ControlOk() ? "true" : "false") + "}", "");
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"watching\":" + (WatchOn ? "true" : "false") + ",\"control\":" + (ControlOk() ? "true" : "false") + "}", "");
            }
            return null;
        }

        // control is only obeyed while the phone says it is looking at the screen
        if ((path == "/mouse" || path == "/key" || path == "/type" || path == "/clip") && !ControlOk()) {
            if (path == "/mouse") { CtlLog.Tick("mouse-refused", "ctl /mouse REFUSED no_share gate " + Gate.Why()); }
            else { CtlLog.Now("ctl " + path + " REFUSED no_share gate " + Gate.Why()); }
            System.Threading.Interlocked.Increment(ref CtlSeen);
            LastCtl = path;
            LastCtlWhy = "no_share";
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"no_share\"}", "");
            return null;
        }

        if (path == "/mouse") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                string reply = "{\"ok\":false,\"error\":\"bad json\"}";
                string desc = "/mouse";
                try {
                    string typ = JStr(body, "type");
                    // a position may arrive as a number or as a string, and it may be
                    // absent. Absent is not zero: zero is the top-left corner.
                    string rx = JRaw(body, "x");
                    string ry = JRaw(body, "y");
                    bool hasPos = false;
                    double fx = 0, fy = 0;
                    if (rx != null && rx.Length > 0 && ry != null && ry.Length > 0) {
                        double.TryParse(rx, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fx);
                        double.TryParse(ry, System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fy);
                        hasPos = true;
                    }
                    string raw = JRaw(body, "button");
                    string btn = Input.NormButton(raw);
                    if (raw != null && raw.Length > 0 && btn == null) {
                        // never guess: a left click where he asked for a right one is worse
                        string bad = "{\"ok\":false,\"error\":\"button\",\"got\":\"" + raw.Replace("\"", "'") + "\"}";
                        NoteCtl("/mouse " + typ + " button=" + raw, "button", bad);
                        SendText(s, "200 OK", "application/json; charset=utf-8", bad, "");
                        return null;
                    }
                    if (btn == null) { btn = "left"; }
                    bool isMove = (typ == "move");
                    desc = "/mouse " + (typ == null ? "?" : typ) + " " + btn +
                           (hasPos ? (" at " + fx.ToString("0.###", System.Globalization.CultureInfo.InvariantCulture) +
                                      "," + fy.ToString("0.###", System.Globalization.CultureInfo.InvariantCulture)) : " here");
                    if (isMove && !hasPos) {
                        reply = "{\"ok\":false,\"error\":\"no_position\"}";
                    } else if (TestMode) {
                        reply = "{\"ok\":true,\"test\":true,\"type\":\"" + typ + "\",\"pos\":\"" + (hasPos ? "at" : "here") + "\"}";
                    } else {
                        int[] b = CaptureService.SelBounds();
                        string res = "ok";
                        if (isMove) { Input.Move(fx, fy, b[0], b[1], b[2], b[3]); }
                        else if (typ == "click") { res = hasPos ? Input.ClickAt(fx, fy, b[0], b[1], b[2], b[3], btn) : Input.ClickHereAt(btn); }
                        else if (typ == "down") { res = hasPos ? Input.ButtonAt(fx, fy, b[0], b[1], b[2], b[3], btn, true) : Input.ButtonHereAt(btn, true); }
                        else if (typ == "up") { res = hasPos ? Input.ButtonAt(fx, fy, b[0], b[1], b[2], b[3], btn, false) : Input.ButtonHereAt(btn, false); }
                        else if (typ == "wheel") {
                            int d = (int)JNum(body, "delta", 1);
                            Input.Wheel(d);
                        } else {
                            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"unknown type\"}", "");
                            return null;
                        }
                        // answered after the injection, with where the pointer really is and
                        // what Windows said about the events: a dead click can no longer hide
                        string at = Input.CursorAt();
                        string atPart = (at.Length > 0) ? ("," + at) : "";
                        string sw = Input.SwapButtons() ? "true" : "false";
                        string btnPart = ",\"button\":\"" + btn + "\",\"swapButton\":" + sw;
                        if (res == "ok") { reply = "{\"ok\":true" + atPart + btnPart + "}"; }
                        else {
                            string why = res.StartsWith("fail:") ? res.Substring(5) : res;
                            reply = "{\"ok\":false,\"error\":\"refused\",\"why\":\"" + why.Replace("\"", "'") + "\"" + atPart + btnPart + "}";
                        }
                    }
                } catch { reply = "{\"ok\":false,\"error\":\"bad request\"}"; }
                NoteCtl(desc, (reply.IndexOf("\"ok\":true") >= 0) ? "ok" : "refused", reply);
                SendText(s, "200 OK", "application/json; charset=utf-8", reply, "");
            }
            return null;
        }

        if (path == "/type") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    string txt = JStr(body, "text");
                    if (txt == null) { txt = ""; }
                    NoteCtl("/type " + txt.Length + " chars", "sent", "");
                    string focus = "";
                    if (!TestMode) { try { focus = Input.ForegroundTitle(); } catch { } }
                    string fpart = (focus.Length > 0) ? (",\"focus\":\"" + focus + "\"") : "";
                    if (txt.Length == 0) {
                        // nothing to type is not a success: it is what a wrong field name
                        // in the caller looks like from here
                        SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"empty\",\"chars\":0" + fpart + "}", "");
                    } else if (txt.Length > Input.TypeMax) {
                        SendText(s, "200 OK", "application/json; charset=utf-8",
                            "{\"ok\":false,\"error\":\"too_long\",\"chars\":0,\"want\":" + txt.Length + ",\"max\":" + Input.TypeMax + "}", "");
                    } else {
                        int n = 0;
                        if (TestMode) { n = txt.Length; } else { try { n = Input.TypeText(txt); } catch { n = 0; } }
                        if (n <= 0) {
                            SendText(s, "200 OK", "application/json; charset=utf-8",
                                "{\"ok\":false,\"error\":\"blocked\",\"chars\":0,\"want\":" + txt.Length + fpart + "}", "");
                        } else if (n < txt.Length) {
                            SendText(s, "200 OK", "application/json; charset=utf-8",
                                "{\"ok\":false,\"error\":\"partial\",\"chars\":" + n + ",\"want\":" + txt.Length + fpart + "}", "");
                        } else {
                            SendText(s, "200 OK", "application/json; charset=utf-8",
                                "{\"ok\":true,\"chars\":" + n + ",\"want\":" + txt.Length + fpart + "}", "");
                        }
                    }
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            }
            return null;
        }

        if (path == "/key") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    string k = JStr(body, "key");
                    string kr;
                    if (TestMode) {
                        kr = "{\"ok\":true,\"result\":\"test\",\"key\":\"" + k + "\"}";
                    } else {
                        string r = Input.Key(k);
                        string okv = (r == "ok") ? "true" : "false";
                        kr = "{\"ok\":" + okv + ",\"result\":\"" + (r == null ? "" : r.Replace("\"", "'")) + "\"}";
                    }
                    NoteCtl("/key " + (k == null ? "" : k), "ok", kr);
                    SendText(s, "200 OK", "application/json", kr, "");
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            }
            return null;
        }

        if (path == "/quit" && method == "POST") {
            // only the page on this PC may quit the program; the phone must never be able to
            if (!isLocal) {
                SendText(s, "403 Forbidden", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"local only\"}", "");
                return null;
            }
            CtlLog.Now("quit from the PC page");
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            if (OnQuit != null) {
                // answer first, then go: the page has to see its reply before the port closes
                Thread qt = new Thread(delegate() {
                    Thread.Sleep(250);
                    try { OnQuit(); } catch { }
                });
                qt.IsBackground = true;
                qt.Start();
            }
            return null;
        }

        if (path == "/power") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    string a = JStr(body, "action");
                    if (a != "lock" && a != "shutdown" && a != "restart") {
                        NoteCtl("/power " + (a == null ? "" : a), "unknown", "");
                        SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"unknown action\"}", "");
                    } else if (TestMode) {
                        SendText(s, "200 OK", "application/json", "{\"ok\":true,\"test\":true,\"action\":\"" + a + "\"}", "");
                    } else {
                        // the work runs on its own thread and we answer with what it really
                        // said: a shutdown.exe that refuses must not be reported as ok
                        string act = a;
                        string[] box = new string[1];
                        Thread pt = new Thread(delegate() { try { box[0] = Power.Run(act, 1200); } catch { box[0] = null; } });
                        pt.IsBackground = true;
                        pt.Start();
                        pt.Join(1500);
                        string res = box[0];
                        string reply;
                        string why = "";
                        if (res == null) {
                            reply = "{\"ok\":true,\"action\":\"" + act + "\",\"pending\":true}";
                            why = "pending";
                        } else if (res == "ok") {
                            reply = "{\"ok\":true,\"action\":\"" + act + "\"}";
                            why = "ok";
                        } else if (res == "ok:pending") {
                            reply = "{\"ok\":true,\"action\":\"" + act + "\",\"pending\":true}";
                            why = "ok pending";
                        } else {
                            string d = res.StartsWith("fail:") ? res.Substring(5) : res;
                            if (d.StartsWith("exec code=")) {
                                string code = d.Substring(10);
                                reply = "{\"ok\":false,\"action\":\"" + act + "\",\"error\":\"exec\",\"code\":" + code + "}";
                                why = "refused code=" + code;
                            } else if (d.StartsWith("lock code=")) {
                                string code = d.Substring(10);
                                reply = "{\"ok\":false,\"action\":\"lock\",\"error\":\"refused\",\"code\":" + code + "}";
                                why = "refused code=" + code;
                            } else {
                                reply = "{\"ok\":false,\"action\":\"" + act + "\",\"error\":\"exec\"}";
                                why = d;
                            }
                        }
                        NoteCtl("/power " + act, why, "");
                        SendText(s, "200 OK", "application/json; charset=utf-8", reply, "");
                    }
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            }
            return null;
        }

        if (path == "/volume") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    string a = JStr(body, "action");
                    NoteCtl("/volume " + (a == null ? "" : a), "sent", "");
                    // the same path in test mode: the harness stubs the Windows call, but the
                    // reply is assembled by the same code, so the shape is the real one
                    string r = Input.Volume(a);
                    if (r == null || r.Length == 0) { r = "\"ok\":false,\"error\":\"no answer\""; }
                    SendText(s, "200 OK", "application/json; charset=utf-8", "{" + r + "}", "");
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            }
            return null;
        }

        if (path == "/clip") {
            if (method == "POST") {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    string txt = JStr(body, "text");
                    if (txt == null) { txt = ""; }
                    NoteCtl("/clip set " + txt.Length + " chars", "sent", "");
                    string okv = "true";
                    if (!TestMode) {
                        if (!Clip.SetText(txt)) { okv = "false"; }
                        else { try { ClipWatch.Note(txt); } catch { } }
                    }
                    SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + okv + "}", "");
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            } else {
                string txt = "";
                if (!TestMode) { try { txt = Clip.GetText(); } catch { } }
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"text\":" + JsonStr(txt) + "}", "");
            }
            return null;
        }

        if (path == "/phone/status") {
            string j = "{\"port\":8732,\"up\":false,\"w\":0,\"h\":0,\"frames\":0,\"fps\":0,\"err\":\"test\"}";
            if (!TestMode) { j = PhoneCast.Status(); }
            SendText(s, "200 OK", "application/json; charset=utf-8", j, "");
            return null;
        }

        if (path == "/phone/clear") {
            if (!TestMode) { try { PhoneCast.Clear(); } catch { } }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        if (path == "/phone/stream") {
            if (TestMode) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no phone in test mode", "");
            } else {
                PhoneStreamer.ServeAsync(s);
                handed = true;
            }
            return null;
        }

        // ---------- phone camera ----------

        // the one button in the camera card: closing it must leave nothing behind, so the
        // picture is dropped, every live viewer is cut, and the choice is written to disk
        if ((path == "/cam/close" || path == "/cam/open") && method == "POST") {
            bool camWant = (path == "/cam/open");
            CamOn = camWant;
            try { CamStore.Want = camWant; } catch { }
            if (!camWant) {
                try { CamStore.Clear(); } catch { }
                try { CamStreamer.DropAll(); } catch { }
            }
            bool camSaved = false;
            try { camSaved = SaveState(); } catch { camSaved = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"camon\":" + (camWant ? "true" : "false") +
                ",\"saved\":" + (camSaved ? "true" : "false") + "}", "");
            return null;
        }

        // one JPEG per request. Simple enough that any camera code on the phone can drive
        // it with the same client it already uses for the rest of the API.
        if ((path == "/cam/frame" || path == "/cam/stream" || path == "/cam/mjpg") && !CamOn) {
            try { CamStore.Refuse(); } catch { }
            SendText(s, "409 Conflict", "application/json; charset=utf-8",
                "{\"ok\":false,\"error\":\"camera_off\",\"why\":\"the camera switch is off on the PC\"}", "");
            return null;
        }

        if (path == "/cam/frame" && (method == "POST" || method == "PUT")) {
            long clen = 0;
            if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out clen); }
            // a streaming body is commonly sent chunked, and then there is no Content-Length
            // to check: decode the chunks instead of refusing the frame
            bool cchunk = IsChunked(headers);
            if (!cchunk && (clen <= 0 || clen > 12582912)) {
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"bad_size\"}", "");
                return null;
            }
            byte[] body = cchunk ? new BodyIn(s, leftover, -1, true).ReadAll(12582912)
                                 : ReadBodyBytes(s, leftover, clen);
            int jw, jh;
            if (!AviWriter.JpegSize(body, out jw, out jh)) {
                CamStore.Fail("frame was not a jpeg");
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"not_jpeg\",\"bytes\":" + body.Length + "}", "");
                return null;
            }
            CamStore.Put(body, Q(qs, "facing", ""), jw, jh);
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        // the same frames, pushed over one connection: [4-byte little-endian length][jpeg],
        // repeated. The response arrives when the phone stops, so the phone must not wait
        // for it before sending.
        if (path == "/cam/stream" && method == "POST") {
            string facing = Q(qs, "facing", "");
            // the frames are framed [4-byte little-endian length][jpeg] inside the body, and
            // the body itself may be chunked on top of that: BodyIn unwraps whichever framing
            // the phone's client chose, so the frame loop only ever sees frame bytes
            bool schunk = IsChunked(headers);
            long left = -1;
            if (!schunk && headers.ContainsKey("content-length")) {
                long cl = 0;
                if (long.TryParse(headers["content-length"], out cl)) { left = cl; }
            }
            BodyIn bin = new BodyIn(s, leftover, left, schunk);
            byte[] lenBuf = new byte[4];
            int accepted = 0;
            while (true) {
                if (!bin.ReadExact(lenBuf, 4)) { break; }
                int n = lenBuf[0] | (lenBuf[1] << 8) | (lenBuf[2] << 16) | (lenBuf[3] << 24);
                if (n <= 0 || n > 12582912) { break; }
                byte[] frame = new byte[n];
                if (!bin.ReadExact(frame, n)) { break; }
                int jw, jh;
                if (AviWriter.JpegSize(frame, out jw, out jh)) { CamStore.Put(frame, facing, jw, jh); accepted++; }
            }
            CamStore.Fail("stream ended");
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"frames\":" + accepted + "}", "");
            return null;
        }

        // the camera alone on a black page, for OBS's browser source: nothing else on it
        if (path == "/cam/view") {
            string vh = "<!doctype html><html dir=\"rtl\"><head><meta charset=\"utf-8\">"
                + "<title>ScreenLink</title><style>"
                + "html,body{margin:0;height:100%;background:#000;overflow:hidden}"
                + "img{position:fixed;inset:0;width:100%;height:100%;object-fit:contain;display:block}"
                + "</style></head><body><img src=\"/cam/mjpg\" alt=\"\"></body></html>";
            SendText(s, "200 OK", "text/html; charset=utf-8", vh, "");
            return null;
        }

        // what the settings card needs: is OBS running on this machine, which version is
        // installed, and the address of the page to give it
        if (path == "/obs/info") {
            bool orun = false;
            try {
                string[] names = new string[] { "obs64", "obs" };
                for (int i = 0; i < names.Length && !orun; i++) {
                    System.Diagnostics.Process[] ps = System.Diagnostics.Process.GetProcessesByName(names[i]);
                    if (ps != null) {
                        if (ps.Length > 0) { orun = true; }
                        for (int j = 0; j < ps.Length; j++) { try { ps[j].Dispose(); } catch { } }
                    }
                }
            } catch { }
            string over = "";
            try { over = ObsVersion(); } catch { }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"running\":" + (orun ? "true" : "false") + ",\"version\":" + JsonStr(over) +
                ",\"url\":" + JsonStr("http://127.0.0.1:" + Port + "/cam/view") +
                ",\"camOn\":" + (CamOn ? "true" : "false") + "}", "");
            return null;
        }

        if (path == "/obs/open" && method == "POST") {
            bool ook = false;
            try { ook = OpenObs(); } catch { ook = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + (ook ? "true" : "false") + "}", "");
            return null;
        }

        if (path == "/cam/mjpg") {
            try { client.NoDelay = true; } catch { }
            CamStreamer.ServeAsync(s);
            handed = true;
            return null;
        }

        if (path == "/cam/info") {
            SendText(s, "200 OK", "application/json; charset=utf-8", CamStore.InfoJson(), "");
            return null;
        }

        if (path == "/cam/stop" && method == "POST") {
            CamStore.Clear();
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        // ---------- phone microphone ----------

        if (path == "/mic/frame" && (method == "POST" || method == "PUT")) {
            long mlen = 0;
            if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out mlen); }
            if (mlen <= 1 || mlen > 4194304) {
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"bad_size\"}", "");
                return null;
            }
            byte[] pcm = ReadBodyBytes(s, leftover, mlen);
            MicStore.Put(pcm, Qi(qs, "rate", 16000), Qi(qs, "ch", 1));
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"bytes\":" + pcm.Length + "}", "");
            return null;
        }

        if (path == "/mic/stream" && method == "POST") {
            int mrate = Qi(qs, "rate", 16000);
            int mch = Qi(qs, "ch", 1);
            // same framing story as the camera: [4-byte length][pcm] inside a body the phone
            // sends chunked, because an open-ended stream has no length to declare
            bool mchunk = IsChunked(headers);
            long mleft = -1;
            if (!mchunk && headers.ContainsKey("content-length")) {
                long cl2 = 0;
                if (long.TryParse(headers["content-length"], out cl2)) { mleft = cl2; }
            }
            BodyIn mbin = new BodyIn(s, leftover, mleft, mchunk);
            byte[] mlenBuf = new byte[4];
            long accepted = 0;
            while (true) {
                if (!mbin.ReadExact(mlenBuf, 4)) { break; }
                int n = mlenBuf[0] | (mlenBuf[1] << 8) | (mlenBuf[2] << 16) | (mlenBuf[3] << 24);
                if (n <= 0 || n > 4194304) { break; }
                byte[] blk2 = new byte[n];
                if (!mbin.ReadExact(blk2, n)) { break; }
                MicStore.Put(blk2, mrate, mch);
                accepted++;
            }
            MicStore.Fail("stream ended");
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"blocks\":" + accepted + "}", "");
            return null;
        }

        if (path == "/mic/info") {
            string mi = MicStore.InfoJson();
            int mack = (MicAckTick == 0) ? -1 : unchecked(System.Environment.TickCount - MicAckTick);
            mi = mi.Substring(0, mi.Length - 1) + ",\"asked\":" + (MicAsked ? "true" : "false") +
                 ",\"ack\":\"" + Esc(MicAck) + "\",\"ackAgeMs\":" + mack +
                 ",\"auto\":" + (MicAuto ? "true" : "false") + "}";
            SendText(s, "200 OK", "application/json; charset=utf-8", mi, "");
            return null;
        }

        if (path == "/mic/stop" && method == "POST") {
            MicStore.Clear();
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        // The phone's own sound. Same framing as /mic/stream: a chunked body of
        // [4-byte LE length][pcm16 LE] blocks, no declared length, ends when the phone stops.
        if (path == "/ph/audio" && method == "POST") {
            int prate = Qi(qs, "rate", 48000);
            int pch = Qi(qs, "ch", 2);
            bool pchunk = IsChunked(headers);
            long pleft = -1;
            if (!pchunk && headers.ContainsKey("content-length")) {
                long cl3 = 0;
                if (long.TryParse(headers["content-length"], out cl3)) { pleft = cl3; }
            }
            BodyIn pbin = new BodyIn(s, leftover, pleft, pchunk);
            byte[] plen = new byte[4];
            long pblocks = 0;
            while (true) {
                if (!pbin.ReadExact(plen, 4)) { break; }
                int pn = plen[0] | (plen[1] << 8) | (plen[2] << 16) | (plen[3] << 24);
                if (pn <= 0 || pn > 4194304) { break; }
                byte[] pblk = new byte[pn];
                if (!pbin.ReadExact(pblk, pn)) { break; }
                PhAudio.Put(pblk, prate, pch);
                PhPlayer.Wake();
                pblocks++;
            }
            PhAudio.Fail("stream ended");
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"blocks\":" + pblocks + "}", "");
            return null;
        }

        if (path == "/ph/info") {
            string pi = PhAudio.Info();
            int pack = (PhAckTick == 0) ? -1 : unchecked(System.Environment.TickCount - PhAckTick);
            pi = pi.Substring(0, pi.Length - 1) +
                 ",\"asked\":" + (PhAsked ? "true" : "false") +
                 ",\"ack\":\"" + Esc(PhAck) + "\",\"ackAgeMs\":" + pack +
                 ",\"player\":" + PhPlayer.Info() + "}";
            SendText(s, "200 OK", "application/json; charset=utf-8", pi, "");
            return null;
        }

        // The mute button. It keeps the stream open, so unmuting is instant.
        if (path == "/ph/mute" && method == "POST") {
            long mlen2 = 0;
            if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out mlen2); }
            string mb = ReadBody(s, leftover, mlen2);
            int mv = (int)JNum(mb, "muted", -1);
            if (mv < 0) { mv = Qi(qs, "muted", -1); }
            if (mv == 0 || mv == 1) {
                PhMuted = (mv == 1);
                PhAudio.SetMuted(PhMuted);
                // the PC goes quiet at once by playing zeros; A 2 saves the phone's battery and
                // its data by not sending what will not be heard
                if (PhOn && PhPhoneMuted != PhMuted) {
                    try { AskPh(2); PhPhoneMuted = PhMuted; } catch { }
                }
            }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"muted\":" + (PhMuted ? "true" : "false") + "}", "");
            return null;
        }

        if (path == "/ph/stop" && method == "POST") {
            PhAudio.Clear();
            try { PhPlayer.Stop(); } catch { }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        // The phone's folder button on a finished row sends a file name, not a path. It is
        // looked up in the share folder first, then in the recordings folder, and the name
        // is cut to its last segment so it can never point outside them.
        if (path == "/files/open" && method == "POST") {
            string fb = ReadBodyText(s, leftover, headers, 8192);
            string fn = JStr(fb, "name");
            if (fn == null || fn.Trim().Length == 0) { fn = Qd(qs, "name"); }
            fn = (fn == null) ? "" : fn.Trim();
            if (fn.Length == 0) {
                SendText(s, "200 OK", "application/json; charset=utf-8", ErrJson("\u0627\u0643\u062a\u0628 \u0627\u0633\u0645 \u0627\u0644\u0645\u0644\u0641"), "");
                return null;
            }
            string just = Path.GetFileName(fn);
            string found = "";
            try {
                string a1 = Path.Combine(ShareDir, just);
                if (File.Exists(a1)) { found = a1; }
                if (found.Length == 0) {
                    string a0 = OutFull(just);
                    if (a0 != null && File.Exists(a0)) { found = a0; }
                }
                if (found.Length == 0) {
                    RecMgr.Root = Root;
                    string a2 = Path.Combine(RecMgr.Dir(), just);
                    if (File.Exists(a2)) { found = a2; }
                }
            } catch { }
            if (found.Length == 0) {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    ErrJson("\u0627\u0644\u0645\u0644\u0641 \u0645\u0634 \u0645\u0648\u062c\u0648\u062f \u0641\u064a \u0645\u062c\u0644\u062f \u0627\u0644\u0645\u0634\u0627\u0631\u0643\u0629 \u0648\u0644\u0627 \u0641\u064a \u0645\u062c\u0644\u062f \u0627\u0644\u062a\u0633\u062c\u064a\u0644\u0627\u062a"), "");
                return null;
            }
            bool okfo = false;
            try { okfo = ShowInFolder(found); } catch { okfo = false; }
            if (!okfo) {
                SendText(s, "200 OK", "application/json; charset=utf-8", ErrJson("\u0645\u0642\u062f\u0631\u062a\u0634 \u0623\u0641\u062a\u062d \u0627\u0644\u0641\u0648\u0644\u062f\u0631 \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631"), "");
                return null;
            }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"name\":\"" + Esc(just) + "\",\"path\":\"" + Esc(found) + "\"}", "");
            return null;
        }

        // Opens Explorer with the file selected, or its folder when the file is gone.
        // The phone's folder button on a finished row sends the file path here.
        // the page draws the window buttons the design shows; they do the real thing
        if ((path == "/win/min" || path == "/win/max" || path == "/win/close") && method == "POST") {
            bool oks = true;
            try {
                if (path == "/win/min") { if (Program.MinMain != null) { Program.MinMain(); } else { oks = false; } }
                else if (path == "/win/max") { if (Program.MaxMain != null) { Program.MaxMain(); } else { oks = false; } }
                else { if (Program.CloseMain != null) { Program.CloseMain(); } else { oks = false; } }
            } catch { oks = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + (oks ? "true" : "false") + "}", "");
            return null;
        }

        // real update check: only claims "latest" when a feed is configured and answered
        if (path == "/update/check" && method == "POST") {
            string cur = Program.Ver;
            string url = Program.UpdateUrl;
            string body;
            if (string.IsNullOrEmpty(url)) {
                body = "{\"ok\":true,\"configured\":false,\"version\":\"" + cur + "\",\"update\":false}";
            } else {
                try {
                    using (var wc = new System.Net.WebClient()) {
                        wc.Encoding = System.Text.Encoding.UTF8;
                        string latest = wc.DownloadString(url).Trim();
                        bool newer = string.Compare(latest, cur, System.StringComparison.OrdinalIgnoreCase) > 0;
                        body = "{\"ok\":true,\"configured\":true,\"version\":\"" + cur +
                               "\",\"latest\":\"" + latest.Replace("\"", "'") + "\",\"update\":" + (newer ? "true" : "false") + "}";
                    }
                } catch (System.Exception ex) {
                    body = "{\"ok\":false,\"configured\":true,\"version\":\"" + cur +
                           "\",\"update\":false,\"err\":\"" + ex.Message.Replace("\"", "'") + "\"}";
                }
            }
            SendText(s, "200 OK", "application/json; charset=utf-8", body, "");
            return null;
        }

        if (path == "/fwopen" && method == "POST") {
            bool okf = false;
            try { System.Diagnostics.Process.Start("control.exe", "/name Microsoft.WindowsFirewall"); okf = true; }
            catch { okf = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + (okf ? "true" : "false") + "}", "");
            return null;
        }

        // ---------- firewall ----------
        // real, not decoration: the state shown is read back from the rule itself
        if (path == "/fw") {
            string st = "unknown", why = "";
            try { st = Firewall.Status(Port, out why); } catch (System.Exception ex) { st = "unknown"; why = ex.GetType().Name; }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"state\":\"" + Esc(st) + "\",\"port\":" + Port + ",\"why\":\"" + Esc(why == null ? "" : why) + "\"" +
                NetJson() + "}", "");
            return null;
        }

        // one UAC prompt, then the same check the page reads: what it shows is what happened
        if (path == "/fwadd" && method == "POST") {
            string st = "unknown", why = "";
            try { st = Firewall.Allow(Port, out why); } catch (System.Exception ex) { st = "unknown"; why = ex.GetType().Name; }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"state\":\"" + Esc(st) + "\",\"port\":" + Port + ",\"why\":\"" + Esc(why == null ? "" : why) + "\"" +
                NetJson() + "}", "");
            return null;
        }

        if (path == "/net") {
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true" + NetJson() + "}", "");
            return null;
        }

        if (path == "/openfolder" && method == "POST") {
            string ob = ReadBodyText(s, leftover, headers, 8192);
            string op = JStr(ob, "path");
            if (op == null || op.Length == 0) { op = Qd(qs, "path"); }
            if (op == null || op.Length == 0) { op = JStr(ob, "id"); }
            if (op == null || op.Length == 0) { op = Qd(qs, "id"); }
            if (op == null) { op = ""; }
            op = op.Trim();
            // the header button sends no path at all: it means the folder files arrive in.
            // Without this the empty string went straight to ShowInFolder, which refused it,
            // and the button failed every time while the recordings one (which does send a
            // real folder) worked.
            if (op.Length == 0) { op = ShareDir; }
            bool okf = false;
            try { okf = ShowInFolder(op); } catch { okf = false; }
            if (!okf) {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    ErrJson("\u0645\u0642\u062f\u0631\u062a\u0634 \u0623\u0641\u062a\u062d \u0627\u0644\u0641\u0648\u0644\u062f\u0631 \u0639\u0644\u0649 \u0627\u0644\u0643\u0645\u0628\u064a\u0648\u062a\u0631: " + op), "");
                return null;
            }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"path\":\"" + Esc(op == null ? "" : op) + "\"}", "");
            return null;
        }

        // ---------- phone status ----------

        if (path == "/phone/info" && method == "POST") {
            string pb = ReadBodyText(s, leftover, headers, 4096);
            int bat = (int)JNum(pb, "battery", -1);
            if (bat >= 0 || pb.IndexOf("battery") >= 0) { PhoneBattery = (bat < 0) ? -1 : (bat > 100 ? 100 : bat); }
            string chRaw = JRaw(pb, "charging");
            if (chRaw != null) { string v = chRaw.Trim().ToLowerInvariant(); PhoneCharging = (v == "true" || v == "1"); }
            string net = JStr(pb, "network");
            if (net != null) { PhoneNetwork = net; }
            int rs = (int)JNum(pb, "rssi", 0);
            if (pb.IndexOf("rssi") >= 0) { PhoneRssi = rs; }
            PhoneTick = System.Environment.TickCount;
            // the switch says "ask for the sound as soon as the phone connects": this is
            // that moment, once per connection, not once per heartbeat
            if (MicAuto && !MicAsked) { try { AskMic(true); } catch { } }
            if (PhOn && !PhAsked) { try { AskPh(1); } catch { } }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        if (path == "/phone/info") {
            SendText(s, "200 OK", "application/json; charset=utf-8", PhoneInfoJson(), "");
            return null;
        }

        // ---------- clipboard mirror ----------

        if (path == "/clip/history") {
            SendText(s, "200 OK", "application/json; charset=utf-8", ClipStore.HistoryJson(), "");
            return null;
        }

        if (path == "/clip/get") {
            int cid = Qi(qs, "id", 0);
            SendText(s, "200 OK", "application/json; charset=utf-8", ClipStore.GetJson(cid), "");
            return null;
        }

        if (path == "/clip/push" && method == "POST") {
            string cb = ReadBodyText(s, leftover, headers, 262144);
            string ctext = JStr(cb, "text");
            if (ctext == null) { ctext = Qd(qs, "text"); }
            if (ctext == null) { ctext = ""; }
            int nid = ClipStore.Push(ctext);
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":" + ((nid > 0) ? "true" : "false") + ",\"id\":" + nid + ",\"chars\":" + ctext.Length + "}", "");
            return null;
        }

        if (path == "/clip/mirror" && method == "POST") {
            string mb = ReadBodyText(s, leftover, headers, 4096);
            string onRaw2 = JRaw(mb, "on");
            bool on = false;
            if (onRaw2 != null) { string v2 = onRaw2.Trim().ToLowerInvariant(); on = (v2 == "true" || v2 == "1"); }
            else { string q2 = Q(qs, "on", ""); on = (q2 == "true" || q2 == "1"); }
            ClipStore.SetMirror(on);
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"mirror\":" + (ClipStore.MirrorOn() ? "true" : "false") + "}", "");
            return null;
        }

        if (path == "/clip/clear" && method == "POST") {
            ClipStore.Clear();
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        // ---------- recording ----------

        if (path == "/rec/start" && method == "POST") {
            string rbody = ReadBodyText(s, leftover, headers, 4096);
            string src = JStr(rbody, "source");
            if (src == null || src.Length == 0) { src = Q(qs, "source", "screen"); }
            string nm = JStr(rbody, "name");
            if (nm == null) { nm = Q(qs, "name", ""); }
            RecMgr.Root = Root;
            SendText(s, "200 OK", "application/json; charset=utf-8", RecMgr.Start(src, nm), "");
            return null;
        }

        if (path == "/rec/stop" && method == "POST") {
            RecMgr.Root = Root;
            SendText(s, "200 OK", "application/json; charset=utf-8", RecMgr.Stop(), "");
            return null;
        }

        if (path == "/rec/status") {
            RecMgr.Root = Root;
            SendText(s, "200 OK", "application/json; charset=utf-8", RecMgr.Status(), "");
            return null;
        }

        if (path == "/rec/list") {
            RecMgr.Root = Root;
            SendText(s, "200 OK", "application/json; charset=utf-8", RecMgr.ListJson(40), "");
            return null;
        }

        if (path == "/rec/open" && method == "POST") {
            string obody = ReadBodyText(s, leftover, headers, 4096);
            string onRaw = JRaw(obody, "folder");
            bool folder = false;
            if (onRaw != null) { string v = onRaw.Trim().ToLowerInvariant(); folder = (v == "true" || v == "1"); }
            string wid = JStr(obody, "id");
            RecMgr.Root = Root;
            bool okOpen = false;
            try {
                if (folder || wid == null || wid.Length == 0) {
                    System.Diagnostics.Process.Start("explorer.exe", "\"" + RecMgr.Dir() + "\"");
                    okOpen = true;
                } else {
                    string rp = RecMgr.PathOf(wid);
                    if (rp.Length > 0) {
                        System.Diagnostics.Process.Start("explorer.exe", "/select,\"" + rp + "\"");
                        okOpen = true;
                    }
                }
            } catch { okOpen = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + (okOpen ? "true" : "false") + ",\"dir\":\"" + RecMgr.Dir().Replace("\\", "\\\\") + "\"}", "");
            return null;
        }

        // play it here, on the PC, with whatever player is installed
        if (path == "/rec/play" && method == "POST") {
            string pbody = ReadBodyText(s, leftover, headers, 4096);
            string pid = JStr(pbody, "id");
            RecMgr.Root = Root;
            bool okPlay = false;
            try {
                string rp = RecMgr.PathOf(pid);
                if (rp.Length > 0) { System.Diagnostics.Process.Start(rp); okPlay = true; }
            } catch { okPlay = false; }
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":" + (okPlay ? "true" : "false") + "}", "");
            return null;
        }

        if (path == "/rec/get") {
            RecMgr.Root = Root;
            string gid = Qd(qs, "id");
            string gp2 = RecMgr.PathOf(gid);
            if (gp2.Length > 0) { SendFileStream(s, gp2, "video/x-msvideo", Path.GetFileName(gp2)); }
            else { SendText(s, "404 Not Found", "text/plain; charset=utf-8", "not found", ""); }
            return null;
        }

        if (path == "/qr.png") {
            // the code for the address this program is on right now, drawn inside the
            // program: no internet, nothing fetched, and it changes when the code does
            string qurl = LanUrl;
            if (qurl == null || qurl.Length == 0) {
                if (LanIps.Count > 0) { qurl = "http://" + LanIps[0] + ":" + Port + "/" + Token; }
            }
            if (qurl == null || qurl.Length == 0) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no address yet", "");
                return null;
            }
            if (QrPng == null || QrPngFor != qurl) {
                byte[] made = null;
                try { made = Qr.Png(qurl, 300); } catch { made = null; }
                if (made != null) { QrPng = made; QrPngFor = qurl; }
            }
            if (QrPng == null) {
                SendText(s, "500 Internal Server Error", "text/plain; charset=utf-8", "qr failed", "");
            } else {
                SendBytes(s, "200 OK", "image/png", QrPng, "Cache-Control: no-store\r\n");
            }
            return null;
        }

        if (path == "/icon.png") {
            // the mark in the sidebar follows the colour picked for the program icon
            byte[] ownIcon = AppIcons.Png(Acc);
            if (ownIcon == null) { ownIcon = AppIcons.Plain(); }
            if (ownIcon != null) {
                SendBytes(s, "200 OK", "image/png", ownIcon, "Cache-Control: no-store\r\n");
            } else {
                string ip2 = Path.Combine(Root, "icon.png");
                if (File.Exists(ip2)) {
                    SendBytes(s, "200 OK", "image/png", File.ReadAllBytes(ip2), "Cache-Control: max-age=86400\r\n");
                } else {
                    SendText(s, "404 Not Found", "text/plain; charset=utf-8", "no icon", "");
                }
            }
            return null;
        }

        if (path == "/favicon.png" || path == "/favicon.ico") {
            string fp = Path.Combine(Root, "favicon.png");
            if (File.Exists(fp)) {
                SendBytes(s, "200 OK", "image/png", File.ReadAllBytes(fp), "Cache-Control: max-age=86400\r\n");
            } else {
                SendText(s, "404 Not Found", "text/plain; charset=utf-8", "no icon", "");
            }
            return null;
        }

        if (path == "/ping") {
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"port\":" + Port + ",\"v\":\"" + Version + "\"}", "");
            return null;
        }

        if (path == "/phone/params" && method == "GET") {
            // the decoder's configuration, on demand: after a reconnect the page may be
            // getting frames it cannot decode, and this is how it rebuilds without waiting
            // for the phone to decide to send another keyframe
            byte[] sp = PhoneCast.SpsFrame();
            byte[] pp = PhoneCast.PpsFrame();
            byte[] kf = PhoneCast.KeyFrame();
            System.IO.MemoryStream ms = new System.IO.MemoryStream();
            byte[][] parts = new byte[][] { sp, pp, kf };
            for (int i = 0; i < parts.Length; i++) {
                byte[] b = parts[i];
                if (b == null || b.Length == 0) { continue; }
                byte[] h = new byte[4];
                h[0] = (byte)(b.Length & 0xFF); h[1] = (byte)((b.Length >> 8) & 0xFF);
                h[2] = (byte)((b.Length >> 16) & 0xFF); h[3] = (byte)((b.Length >> 24) & 0xFF);
                ms.Write(h, 0, 4);
                ms.Write(b, 0, b.Length);
            }
            byte[] body = ms.ToArray();
            if (body.Length == 0) {
                SendText(s, "204 No Content", "text/plain; charset=utf-8", "", "Cache-Control: no-store\r\n");
            } else {
                SendBytes(s, "200 OK", "application/octet-stream", body, "Cache-Control: no-store, no-cache\r\n");
            }
            return null;
        }

        if (path == "/diag" && method == "POST") {
            string body = ReadBodyText(s, leftover, headers, 2048);
            string hw = JStr(body, "hw");
            if (hw == "hw" || hw == "sw") { DiagHw = hw; }
            string en = JStr(body, "end");
            if (en != null) { DiagEnd = en; }
            DiagTick = System.Environment.TickCount;
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true}", "");
            return null;
        }

        if (path == "/phonecmd" && method == "POST") {
            string line = ReadBodyText(s, leftover, headers, 2048).Trim();
            bool good = (line.StartsWith("G ") && line.Length <= 512);
            bool sent = false;
            int qid = 0;
            if (good && !TestMode) { try { sent = CtlCast.Send(line); } catch { sent = false; } }
            if (good && !sent) { qid = PhoneQueue(line); }
            if (!good) {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"bad_line\",\"sent\":false,\"queued\":false,\"waiting\":" + PhoneWaiting() + "}", "");
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"sent\":" + (sent ? "true" : "false") +
                    ",\"queued\":" + (qid > 0 ? "true" : "false") +
                    ",\"waiting\":" + PhoneWaiting() + "}", "");
            }
            return null;
        }

        if (path == "/phonecmd" && method == "GET") {
            string parts = "";
            int last = 0;
            lock (phoneOutSync) {
                last = phoneOutId;
                for (int i = 0; i < phoneOut.Count; i++) {
                    PhoneOutItem q = phoneOut[i];
                    if (i > 0) { parts += ","; }
                    parts += "{\"id\":" + q.Id + ",\"line\":\"" + Esc(q.Line) + "\"}";
                }
                // handing them out clears them: a line must never be typed twice on the phone
                phoneOut.Clear();
            }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"last\":" + last + ",\"lines\":[" + parts + "]}", "");
            return null;
        }

        if (path == "/mode" && method == "POST") {
            string body = ReadBodyText(s, leftover, headers, 4096);
            string m = JStr(body, "mode");
            if (m != "saved" && m != "session") {
                SendText(s, "400 Bad Request", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"mode\"}", "");
            } else {
                Mode = m;
                SaveState();
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"mode\":\"" + Mode + "\"}", "");
            }
            return null;
        }

        if (path == "/rotate" && method == "POST") {
            string prevRot = Token;
            Token = Guid.NewGuid().ToString("N").Substring(0, 10);
            Retire(prevRot);
            DropSessions("rotate");
            if (LanIps.Count > 0) { LanUrl = "http://" + LanIps[0] + ":" + Port + "/" + Token; }
            if (!TestMode) { try { CtlCast.SetCode(Token); } catch { } try { PhoneCast.SetCode(Token); } catch { } try { Beacon.SetCode(Token); } catch { } }
            SaveState();
            SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"token\":\"" + Token + "\"}", "");
            return null;
        }

        if (path == "/lang") {
            if (method == "POST") {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                string l = JStr(body, "lang");
                if (l != "ar" && l != "en") {
                    SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"lang\",\"lang\":\"" + LangCode + "\"}", "");
                } else {
                    LangCode = l;
                    Lang.Code = l;
                    if (OnLangChange != null) { try { OnLangChange(); } catch { } }
                    bool saved = SaveState();
                    SendText(s, "200 OK", "application/json; charset=utf-8",
                        "{\"ok\":true,\"saved\":" + (saved ? "true" : "false") + ",\"lang\":\"" + LangCode + "\"}", "");
                }
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"lang\":\"" + LangCode + "\"}", "");
            }
            return null;
        }

        if (path == "/quality") {
            if (method == "POST" || method == "GET") {
                long ql = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out ql); }
                string qb = (method == "POST") ? ReadBody(s, leftover, ql) : "{}";
                int w = (int)JNum(qb, "w", 0);
                int q = (int)JNum(qb, "q", 0);
                int f = (int)JNum(qb, "fps", 0);
                // GET ?w=&q=&fps= so the size can be changed from a browser without a rebuild
                if (w == 0 && qs.ContainsKey("w")) { int.TryParse(qs["w"], out w); }
                if (q == 0 && qs.ContainsKey("q")) { int.TryParse(qs["q"], out q); }
                if (f == 0 && qs.ContainsKey("fps")) { int.TryParse(qs["fps"], out f); }
                if (w > 0 || q > 0 || f > 0) { QUserSet = true; }
                if (w >= 320 && w <= 3840) { QWidth = w; }
                if (q >= 20 && q <= 95) { QLevel = q; }
                if (f >= 5 && f <= 60) { QFps = f; }
                if (!TestMode) {
                    try { CaptureService.SetQuality(QWidth, QLevel); } catch { }
                    try { CaptureService.SetFps(QFps); } catch { }
                }
                bool qsaved = SaveState();
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"saved\":" + (qsaved ? "true" : "false") + ",\"w\":" + QWidth + ",\"q\":" + QLevel + ",\"fps\":" + QFps + "}", "");
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"w\":" + QWidth + ",\"q\":" + QLevel + ",\"fps\":" + QFps + "}", "");
            }
            return null;
        }

        if (path == "/settings") {
            if (method == "POST") {
                long len2 = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len2); }
                string body2 = ReadBody(s, leftover, len2);
                string q = JStr(body2, "q");
                if (q == "high" || q == "mid" || q == "low") { Qual = q; }
                int mp = (int)JNum(body2, "mon", -1);
                // 0 is the combined desktop: every screen as one wide picture
                if (mp >= 0 && mp <= 16) { MonPref = mp; }
                int au = (int)JNum(body2, "auto", -1);
                if (au == 0 || au == 1) { Auto = (au == 1); if (!Auto) { Hidden = false; } }
                int cu = (int)JNum(body2, "cursor", -1);
                if (cu == 0 || cu == 1) { CursorOn = (cu == 1); }
                int ma = (int)JNum(body2, "micauto", -1);
                if (ma == 0 || ma == 1) {
                    bool micWas = MicAuto;
                    MicAuto = (ma == 1);
                    // the switch is a request to the phone, not a local preference
                    if (MicAuto != micWas) { try { AskMic(MicAuto); } catch { } }
                }
                int phs = (int)JNum(body2, "phaudio", -1);
                if (phs == 0 || phs == 1) {
                    bool phWas = PhOn;
                    PhOn = (phs == 1);
                    PhAudio.SetWanted(PhOn);
                    if (PhOn != phWas) { PhPhoneMuted = false; try { AskPh(PhOn ? 1 : 0); } catch { } }
                    if (!PhOn) { try { PhPlayer.Stop(); } catch { } }
                }
                int ppn = (int)JNum(body2, "port", 0);
                if (ppn >= 1024 && ppn <= 65535) { PortPref = ppn; }
                int co = (int)JNum(body2, "camon", -1);
                if (co == 0 || co == 1) { CamOn = (co == 1); }
                int qf2 = (int)JNum(body2, "qfps", 0);
                if (qf2 >= 5 && qf2 <= 60) { QFps = qf2; }
                int rw2 = (int)JNum(body2, "recw", -1);
                if (rw2 == 0 || (rw2 >= 640 && rw2 <= 3840)) { RecW = rw2; }
                int rc2 = (int)JNum(body2, "reccursor", -1); if (rc2 >= 0) { RecCursor = (rc2 == 1); }
                int rq2 = (int)JNum(body2, "recq", -1);
                if (rq2 >= 50 && rq2 <= 95) { RecQ = rq2; }
                int rf2 = (int)JNum(body2, "recfps", -1);
                if (rf2 >= 15 && rf2 <= 60) { RecFps = rf2; }
                try { CaptureService.RecTargetW = RecW; CaptureService.RecQ = RecQ; CaptureService.RecFps = RecFps; CaptureService.RecCursorOn = RecCursor; } catch { }
                int hi = (int)JNum(body2, "hidden", -1);
                if (hi == 0 || hi == 1) { Hidden = (hi == 1 && Auto); }
                string th = JStr(body2, "theme");
                if (th == "dark" || th == "light") { Theme = th; }
                string ac = JStr(body2, "acc");
                if (ac == "amber" || ac == "blue" || ac == "green" || ac == "violet" || ac == "pink" || ac == "cyan" || ac == "red" || ac == "slate") { Acc = ac; }
                string dir = JStr(body2, "dir");
                bool dirOk = true;
                bool fell = false;
                if (dir != null && dir.Trim().Length > 0) {
                    string want = dir.Trim();
                    // a folder that cannot hold a file would swallow everything he sends,
                    // so try it for real and keep the old one if it says no
                    if (!Writable(want)) { dirOk = false; fell = true; }
                    else { ShareDir = want; }
                }
                bool saved2 = SaveState();
                if (OnSettingsChange != null) { try { OnSettingsChange(); } catch { } }
                SendText(s, "200 OK", "application/json; charset=utf-8", SettingsJson(saved2, dirOk, fell), "");
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8", SettingsJson(true, true, false), "");
            }
            return null;
        }

        if (path == "/pair") {
            string k = Q(qs, "key", "");
            bool okp = false;
            if (PairKey.Length > 0 && k.Length == PairKey.Length) {
                int d = 0;
                for (int i = 0; i < PairKey.Length; i++) { d |= (int)k[i] ^ (int)PairKey[i]; }
                okp = (d == 0);
            }
            if (okp) {
                string nm = "PC";
                try { nm = Environment.MachineName; } catch { }
                nm = nm.Replace("\\", "/").Replace("\"", "'");
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":true,\"app\":\"ScreenLink\",\"v\":\"" + Version + "\",\"name\":\"" + nm + "\",\"port\":" + Port + ",\"code\":\"" + Token + "\"}", "");
            } else {
                Thread.Sleep(250);
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"bad_key\"}", "");
            }
            return null;
        }

        if (path == "/code/rotate" && method == "POST") {
            string prev = RotateCode();
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"code\":\"" + Token + "\",\"prev\":\"" + prev + "\",\"mode\":\"" + CodeMode + "\",\"url\":\"" + LanUrl + "\"}", "");
            return null;
        }

        if (path == "/code/mode" && method == "POST") {
            string body = ReadBodyText(s, leftover, headers, 4096);
            string m = JStr(body, "mode");
            if (m == "rotating" || m == "fixed") {
                CodeMode = m;
                bool ok = SaveState();
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":" + (ok ? "true" : "false") + (ok ? "" : ",\"saved\":false,\"error\":\"not_saved\"") +
                    ",\"mode\":\"" + CodeMode + "\",\"code\":\"" + Token + "\"}", "");
            } else {
                SendText(s, "200 OK", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"bad_mode\",\"mode\":\"" + CodeMode + "\"}", "");
            }
            return null;
        }

        if (path == "/setcode" && method == "POST") {
            string body = ReadBodyText(s, leftover, headers, 4096);
            string c = JStr(body, "code");
            if (c == null) { c = ""; }
            c = c.Trim();
            string err = "";
            if (c.Length < 4) { err = "too_short"; }
            else if (c.Length > 32) { err = "too_long"; }
            else {
                for (int i = 0; i < c.Length; i++) {
                    char ch = c[i];
                    bool okc = (ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9');
                    if (!okc) { err = "bad_chars"; break; }
                }
            }
            if (err.Length > 0) {
                SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":false,\"error\":\"" + err + "\",\"code\":\"" + Token + "\"}", "");
            } else {
                string prevCode = Token;
                Token = c;
                Mode = "saved";
                if (LanIps.Count > 0) { LanUrl = "http://" + LanIps[0] + ":" + Port + "/" + Token; }
                if (!TestMode) { try { CtlCast.SetCode(Token); } catch { } try { PhoneCast.SetCode(Token); } catch { } try { Beacon.SetCode(Token); } catch { } }
                bool saved = SaveState();
                Retire(prevCode);
                DropSessions("setcode");
                // the code HAS changed by now, whatever the save did. Saying ok:false here
                // made the page keep showing the old code while the server refused it, which
                // is the "the code is wrong" with the right code on screen. The change is
                // reported as done, and a save that failed is reported as what it is.
                if (saved) {
                    SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"saved\":true,\"code\":\"" + Token + "\",\"url\":\"" + LanUrl + "\"}", "");
                } else {
                    SendText(s, "200 OK", "application/json; charset=utf-8", "{\"ok\":true,\"saved\":false,\"warn\":\"not_saved\",\"code\":\"" + Token + "\",\"url\":\"" + LanUrl + "\"}", "");
                }
            }
            return null;
        }

        if (path == "/view") {
            string vp = Path.Combine(Root, "view.html");
            if (File.Exists(vp)) { SendBytes(s, "200 OK", "text/html; charset=utf-8", File.ReadAllBytes(vp), ""); }
            else { SendText(s, "404 Not Found", "text/plain; charset=utf-8", "missing view", ""); }
            return null;
        }

        if (path == "/status") {
            double fps = 0, cpu = 0, skip = 0;
            int w = 0, h = 0, mon = 0;
            string mons = "[]";
            string frameAt = "null", frameAge = "null";
            int monActual = 0;
            string monOk = "true";
            if (!TestMode) {
                try {
                    string st = CaptureService.Stats();
                    fps = JNum(st, "capfps", 0);
                    cpu = JNum(st, "cpu", 0);
                    skip = JNum(st, "skip", 0);
                    mon = (int)JNum(st, "mon", 0);
                    double capw = JNum(st, "capw", 0);
                    double srcw = JNum(st, "srcw", 0);
                    if (capw > 0) { w = (int)capw; h = (int)JNum(st, "caph", 0); }
                    if (srcw > 0) { w = (int)srcw; h = (int)JNum(st, "srch", 0); }
                    mons = CaptureService.MonitorsJson();
                    monActual = (int)JNum(st, "monActual", 0);
                    if (JNum(st, "monOk", 1) < 0.5) { monOk = "false"; }
                    double fa = JNum(st, "frameAgeMs", -1);
                    if (fa >= 0) {
                        frameAge = ((long)fa).ToString();
                        string fas = JStr(st, "frameAt");
                        if (fas != null && fas.Length > 0) { frameAt = "\"" + fas + "\""; }
                    }
                } catch { }
            }
            string capturing = "false";
            int clients = 0;
            if (!TestMode) {
                try { if (CaptureService.Capturing()) { capturing = "true"; } } catch { }
                try { clients = Streamer.Active(); } catch { }
            }
            int up = (int)(DateTime.UtcNow - t0).TotalSeconds;
            string clipInfo = "";
            if (!TestMode) { try { clipInfo = ClipWatch.Info(); } catch { } }
            clipInfo = (clipInfo == null ? "" : clipInfo).Replace("\"", "'");
            string lkf = "\"lock\":false,\"lockAt\":0,\"lockInfo\":\"test\"";
            if (!TestMode) { try { lkf = SessionLock.Fields(); } catch { } }
            string displays = "[]";
            if (!TestMode) { try { displays = CaptureService.DisplaysJson(); } catch { } }
            string ctlS = CtlUp ? "true" : "false";
            string beaconS = BeaconUp ? "true" : "false";
            string phoneS = "false";
            if (TestMode) { phoneS = "true"; }
            else {
                try {
                    // Up() only says the phone-to-PC port is listening, which is true from the
                    // moment the program starts. Reporting that as "a phone is connected" is why
                    // the indicator sat green with nothing attached. Connected means a live
                    // connection or a frame that arrived in the last five seconds.
                    int fa = PhoneCast.FrameAgeMs();
                    bool live = PhoneCast.Conns() > 0 || (fa >= 0 && fa < 5000);
                    phoneS = live ? "true" : "false";
                } catch { phoneS = "false"; }
            }
            string json = "{\"ok\":true,\"source\":\"pc\",\"broadcast\":\"screen\",\"capturing\":" + capturing +
                          ",\"clients\":" + clients +
                          ",\"fps\":" + Num(fps) + ",\"w\":" + w + ",\"h\":" + h + ",\"mon\":" + mon +
                          ",\"monitors\":" + mons + ",\"port\":" + Port + ",\"url\":\"" + Esc(LanUrl) + "\"" + ",\"lan\":" + lanSeen + ",\"refused\":" + codeRefused +
                          ",\"up\":" + up + ",\"cpu\":" + Num(cpu) + ",\"skip\":" + Num(skip) +
                          ",\"frameAt\":" + frameAt + ",\"frameAgeMs\":" + frameAge +
                          ",\"monActual\":" + monActual + ",\"monOk\":" + monOk +
                          ",\"state\":\"" + (StateOk ? "ok" : "not_saved") + "\"" +
                          ",\"ctl\":" + ctlS + ",\"phone\":" + phoneS + ",\"beacon\":" + beaconS +
                          ",\"phoneConns\":" + PhoneCast.Conns() + ",\"phoneAgeMs\":" + PhoneCast.FrameAgeMs() +
                          ",\"phoneFrames\":" + PhoneCast.Frames() +
                          ",\"ctlSeen\":" + CtlSeen + ",\"lastCtl\":\"" + Esc(LastCtl) + "\",\"lastCtlWhy\":\"" + Esc(LastCtlWhy) + "\"" +
                          ",\"battery\":" + PhoneBattery + ",\"charging\":" + (PhoneCharging ? "true" : "false") +
                          ",\"network\":\"" + Esc(PhoneNetwork) + "\",\"rssi\":" + PhoneRssi +
                          ",\"phoneAgeMs\":" + ((PhoneTick == 0) ? -1 : unchecked(System.Environment.TickCount - PhoneTick)) +
                          ",\"share\":" + (TestMode ? "true" : (ShareOn() ? "true" : "false")) +
                          ",\"control\":" + ((TestMode || GateForceOn) ? "true" : (ControlOk() ? "true" : "false")) +
                          ",\"watching\":" + (WatchOn ? "true" : "false") +
                          ",\"swapButton\":" + ((TestMode) ? "false" : (Input.SwapButtons() ? "true" : "false")) +
                          ",\"micAuto\":" + (MicAuto ? "true" : "false") + ",\"cursor\":" + (CursorOn ? "true" : "false") +
                          ",\"viewers\":" + (TestMode ? 0 : Streamer.Active()) +
                          ",\"framesSent\":" + (TestMode ? 0 : Streamer.FramesSent()) +
                          ",\"capfps\":" + (TestMode ? 0 : CaptureService.CapFps()) +
                          ",\"capms\":" + (TestMode ? 0 : CaptureService.CapMsValue()) +
                          ",\"captureMs\":" + (TestMode ? 0 : CaptureService.CapMsValue()) +
                          ",\"encodeMs\":" + (TestMode ? 0 : CaptureService.EncMsNow()) +
                          ",\"sendMs\":" + (TestMode ? 0 : Streamer.TxMsValue()) +
                          ",\"capBudgetMs\":" + (TestMode ? 0 : CaptureService.BudgetMs()) +
                          ",\"capPeriodMs\":" + (TestMode ? 0 : CaptureService.PeriodMs()) +
                          ",\"skip\":" + (TestMode ? 0 : CaptureService.SkipCount()) +
                          ",\"adapt\":\"" + (TestMode ? "test" : Esc(CaptureService.AdaptNote())) + "\"" +
                          ",\"quality\":" + (TestMode ? 55 : CaptureService.Quality()) +
                          ",\"qw\":" + (TestMode ? 960 : CaptureService.WidthNow()) +
                          ",\"hw\":\"" + Esc(DiagHw) + "\",\"pageEnd\":\"" + Esc(DiagEnd) + "\"" +
                          ",\"audioRun\":" + (TestMode ? "false" : (AudioTap.Running() ? "true" : "false")) +
                          ",\"audioClients\":" + (TestMode ? 0 : AudioTap.Clients()) +
                          ",\"phoneSps\":" + (TestMode ? "false" : (PhoneCast.SpsFrame().Length > 0 ? "true" : "false")) +
                          ",\"phoneKf\":" + (TestMode ? "false" : (PhoneCast.KeyFrame().Length > 0 ? "true" : "false")) +
                          ",\"mirrorEnd\":\"" + Esc(PhoneStreamer.EndReason()) + "\",\"mirrorEndAgeMs\":" + PhoneStreamer.EndAgeMs() +
                          ",\"codeMode\":\"" + CodeMode + "\"" +
                          ",\"audioOn\":" + (AudioTap.On() ? "true" : "false") +
                          ",\"audioPktAgeMs\":" + AudioTap.PktAgeMs() +
                          ",\"volLevel\":" + (TestMode ? 0 : Vol.LastPct()) +
                          ",\"volMuted\":" + ((!TestMode && Vol.LastMute()) ? "true" : "false") +
                          ",\"fpsCap\":" + (TestMode ? 30 : CaptureService.FpsCap()) +
                          ",\"fpsNow\":" + (TestMode ? 30 : CaptureService.FpsNow()) +
                          ",\"lanChanged\":" + LanChanged + "," + Streamer.TxJson() +
                          ",\"net\":\"" + NetProfile + "\",\"clip\":\"" + clipInfo + "\"," + lkf +
                          ",\"displays\":" + displays +
                          ",\"v\":\"" + Version + "\"}";
            SendText(s, "200 OK", "application/json; charset=utf-8", json, "");
            return null;
        }

        if (path == "/monitor") {
            if (method != "POST") {
                SendText(s, "405 Method Not Allowed", "application/json", "{\"ok\":false,\"error\":\"POST only\"}", "");
            } else {
                long len = 0;
                if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
                string body = ReadBody(s, leftover, len);
                try {
                    int idx = (int)JNum(body, "index", -1);
                    if (idx < 0) { idx = (int)JNum(body, "mon", -1); }
                    int cnt = TestMode ? 2 : CaptureService.MonitorCount();
                    if (idx < 0 || (cnt > 0 && idx > cnt)) {
                        SendText(s, "200 OK", "application/json; charset=utf-8",
                            "{\"ok\":false,\"error\":\"no such monitor\",\"count\":" + cnt + ",\"mon\":" + idx +
                            ",\"max\":" + cnt + ",\"all\":" + (MonPref == 0 ? "true" : "false") + "}", "");
                    } else {
                        // the phone's choice is the PC's choice: saved, applied, and shown on the
                        // PC page too, so the two can never disagree about what is being sent
                        MonPref = idx;
                        SaveState();
                        if (!TestMode) { CaptureService.SetMonitor(idx); }
                        SendText(s, "200 OK", "application/json; charset=utf-8",
                            "{\"ok\":true,\"mon\":" + idx + ",\"count\":" + cnt + ",\"all\":" + (idx == 0 ? "true" : "false") + "}", "");
                    }
                } catch { SendText(s, "200 OK", "application/json", "{\"ok\":false,\"error\":\"bad request\"}", ""); }
            }
            return null;
        }

        if (path == "/monitors") {
            string j = "[{\"i\":1,\"x\":0,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":true},{\"i\":2,\"x\":1920,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":false}]";
            if (!TestMode) { try { j = CaptureService.MonitorsJson(); } catch { } }
            SendText(s, "200 OK", "application/json; charset=utf-8", j, "");
            return null;
        }

        if (path == "/setmon") {
            int mi = Qi(qs, "i", -1);
            int cnt = TestMode ? 2 : CaptureService.MonitorCount();
            if (mi < 0 || (cnt > 0 && mi > cnt)) {
                SendText(s, "200 OK", "application/json",
                    "{\"ok\":false,\"error\":\"no such monitor\",\"count\":" + cnt + ",\"mon\":" + mi + "}", "");
            } else {
                MonPref = mi;
                SaveState();
                if (!TestMode) { CaptureService.SetMonitor(mi); }
                SendText(s, "200 OK", "application/json", "{\"ok\":true,\"mon\":" + mi + ",\"count\":" + cnt + "}", "");
            }
            return null;
        }

        if (path == "/audio/info") {
            // the same call in test mode: the harness stubs the capture, the shape is real
            string j = AudioTap.Info();
            SendText(s, "200 OK", "application/json; charset=utf-8", j, "");
            return null;
        }

        if (path == "/audio.pcm") {
            if (TestMode) {
                SendText(s, "503 Service Unavailable", "text/plain; charset=utf-8", "no audio in test mode", "");
            } else {
                AudioStreamer.ServeAsync(s);
                handed = true;
            }
            return null;
        }

        if (path == "/files") {
            StringBuilder sb = new StringBuilder();
            sb.Append("{\"dir\":");
            sb.Append(JsonStr(ShareDir));
            sb.Append(",\"freeBytes\":");
            sb.Append(FreeBytes(ShareDir));
            sb.Append(",\"count\":");
            List<KeyValuePair<FileInfo, bool>> list = new List<KeyValuePair<FileInfo, bool>>();
            try {
                string[] fs = Directory.GetFiles(ShareDir);
                for (int i = 0; i < fs.Length; i++) {
                    if (fs[i].IndexOf(".part-") >= 0) { continue; }
                    list.Add(new KeyValuePair<FileInfo, bool>(new FileInfo(fs[i]), false));
                }
            } catch { }
            list.Sort(delegate(KeyValuePair<FileInfo, bool> a, KeyValuePair<FileInfo, bool> b) {
                return b.Key.LastWriteTime.CompareTo(a.Key.LastWriteTime);
            });
            sb.Append(list.Count);
            sb.Append(",\"files\":[");
            for (int i = 0; i < list.Count; i++) {
                if (i > 0) { sb.Append(","); }
                sb.Append("{\"name\":");
                sb.Append(JsonStr(list[i].Key.Name));
                sb.Append(",\"size\":");
                sb.Append(list[i].Key.Length);
                sb.Append(",\"time\":\"");
                sb.Append(list[i].Key.LastWriteTime.ToString("yyyy-MM-dd HH:mm"));
                sb.Append("\",\"out\":");
                sb.Append(list[i].Value ? "true" : "false");
                sb.Append("}");
            }
            sb.Append("]}");
            SendText(s, "200 OK", "application/json; charset=utf-8", sb.ToString(), "");
            return null;
        }

        if (path == "/up" && (method == "PUT" || method == "POST")) {
            string name = CleanName(Q(qs, "name", "file"));
            long len = 0;
            if (headers.ContainsKey("content-length")) { long.TryParse(headers["content-length"], out len); }
            if (len <= 0) {
                // without a declared length there is nothing to check the file against
                SendText(s, "411 Length Required", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"no_length\",\"name\":" + JsonStr(name) + "}", "");
                return null;
            }
            bool forPhone = (Q(qs, "to", "") == "phone");
            if (forPhone) { OutReady(); }
            string target = forPhone ? OutDir : ShareDir;
            if (forPhone && (target == null || target.Length == 0)) { target = ShareDir; forPhone = false; }
            string name2 = FreeName(target, name);
            string dest = Path.Combine(target, name2);
            // write beside the target and only give it the real name once every byte is
            // there: a broken transfer must never leave a half file that looks complete
            string temp = dest + ".part-" + Guid.NewGuid().ToString("N").Substring(0, 8);
            string why = "";
            long got = ReceiveToFile(s, leftover, len, temp, out why);
            long onDisk = -1;
            try { FileInfo fi = new FileInfo(temp); if (fi.Exists) { onDisk = fi.Length; } } catch { }
            if (got != len || onDisk != len) {
                try { if (File.Exists(temp)) { File.Delete(temp); } } catch { }
                string e = (why != null && why.Length > 0) ? why : "short";
                SendText(s, "500 Internal Server Error", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":" + JsonStr(e) + ",\"name\":" + JsonStr(name2) +
                    ",\"got\":" + (onDisk >= 0 ? onDisk : got) + ",\"want\":" + len + "}", "");
                return null;
            }
            try { File.Move(temp, dest); }
            catch {
                try { if (File.Exists(temp)) { File.Delete(temp); } } catch { }
                SendText(s, "500 Internal Server Error", "application/json; charset=utf-8",
                    "{\"ok\":false,\"error\":\"rename\",\"name\":" + JsonStr(name2) + ",\"got\":0,\"want\":" + len + "}", "");
                return null;
            }
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"name\":" + JsonStr(name2) + ",\"size\":" + len +
                ",\"to\":\"" + (forPhone ? "phone" : "pc") + "\"}", "");
            return null;
        }

        // one file, handed to the phone: the PC tells it what to fetch and the phone
        // pulls it with /get. The line is "F <bytes> <name>": the name comes last so a
        // name with spaces survives, and the size lets the phone check what it received.
        if (path == "/files/send" && method == "POST") {
            string fbody = ReadBodyText(s, leftover, headers, 8192);
            string fnm = CleanName(JStr(fbody, "name"));
            if (fnm == null) { fnm = ""; }
            bool fexists = false;
            long fsize = 0;
            try {
                string sf = ShareFull(fnm);
                if (sf != null && File.Exists(sf)) { FileInfo ffi = new FileInfo(sf); fexists = true; fsize = ffi.Length; }
                else {
                    string of = OutFull(fnm);
                    if (of != null && File.Exists(of)) { FileInfo ffi2 = new FileInfo(of); fexists = true; fsize = ffi2.Length; }
                }
            } catch { }
            string fres = "none";
            if (fexists) { fres = PushToPhone("F " + fsize + " " + fnm); }
            bool fsent = (fres == "sent");
            bool fqueued = (fres == "queued");
            bool fhere = fsent || fqueued || PhoneHere();
            SendText(s, "200 OK", "application/json; charset=utf-8",
                "{\"ok\":" + ((fsent || fqueued) ? "true" : "false") +
                ",\"sent\":" + (fsent ? "true" : "false") +
                ",\"queued\":" + (fqueued ? "true" : "false") +
                ",\"phone\":" + (fhere ? "true" : "false") +
                ",\"exists\":" + (fexists ? "true" : "false") +
                ",\"name\":" + JsonStr(fnm) + ",\"size\":" + fsize + "}", "");
            return null;
        }

        if (path == "/get") {
            string name = CleanName(Q(qs, "name", "file"));
            string full = ShareFull(name);
            bool fromOut = false;
            if (full == null || !File.Exists(full)) {
                full = OutFull(name);
                fromOut = (full != null && File.Exists(full));
            }
            if (full == null || !File.Exists(full)) {
                SendText(s, "404 Not Found", "text/plain; charset=utf-8", "not found", "");
            } else {
                SendFileStream(s, full, Mime(name), name);
                // the phone has the whole file now: the copy that was only ever a hand-off
                // does not stay behind
                if (fromOut) { try { File.Delete(full); } catch { } }
            }
            return null;
        }

        if (path == "/del") {
            string name = CleanName(Q(qs, "name", "file"));
            string full = ShareFull(name);
            try { if (full != null && File.Exists(full)) { File.Delete(full); } } catch { }
            string outFull = OutFull(name);
            try { if (outFull != null && File.Exists(outFull)) { File.Delete(outFull); } } catch { }
            SendText(s, "200 OK", "application/json", "{\"ok\":true}", "");
            return null;
        }

        return null;
    }

    // ---------- request body, however the client framed it ----------

    static bool IsChunked(Dictionary<string, string> headers) {
        string te = "";
        if (headers != null && headers.ContainsKey("transfer-encoding")) { te = headers["transfer-encoding"]; }
        return te != null && te.ToLower().IndexOf("chunked") >= 0;
    }

    // One body, whichever way it was framed: a declared length, a connection that closes at
    // the end, or chunked transfer encoding. The phone's HTTP client picks the framing, so a
    // camera frame must not depend on that choice.
    class BodyIn {
        readonly NetworkStream s;
        byte[] pre; int prePos;
        long left;
        readonly bool chunked;
        long chunkLeft = 0;
        bool done = false;
        readonly byte[] one = new byte[1];

        public BodyIn(NetworkStream stream, byte[] leftover, long contentLeft, bool isChunked) {
            s = stream; pre = leftover; prePos = 0; left = contentLeft; chunked = isChunked;
        }

        int Raw(byte[] buf, int off, int want) {
            if (want <= 0) { return 0; }
            if (pre != null && prePos < pre.Length) {
                int r = Math.Min(want, pre.Length - prePos);
                Buffer.BlockCopy(pre, prePos, buf, off, r);
                prePos += r;
                return r;
            }
            return s.Read(buf, off, want);
        }

        int Byte() {
            int r = Raw(one, 0, 1);
            return (r == 1) ? one[0] : -1;
        }

        string Line() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 256; i++) {
                int c = Byte();
                if (c < 0) { return null; }
                if (c == 10) { return sb.ToString(); }
                if (c != 13) { sb.Append((char)c); }
            }
            return sb.ToString();
        }

        public int Read(byte[] buf, int off, int want) {
            if (want <= 0 || done) { return 0; }
            if (!chunked) {
                if (left >= 0) {
                    if (left <= 0) { return 0; }
                    if (want > left) { want = (int)left; }
                }
                int r = Raw(buf, off, want);
                if (r > 0 && left > 0) { left -= r; }
                return r;
            }
            while (chunkLeft <= 0) {
                string ln = Line();
                if (ln == null) { done = true; return 0; }
                ln = ln.Trim();
                int sc = ln.IndexOf(';');
                if (sc >= 0) { ln = ln.Substring(0, sc); }
                long cn = 0;
                bool okn = long.TryParse(ln, System.Globalization.NumberStyles.HexNumber,
                                         System.Globalization.CultureInfo.InvariantCulture, out cn);
                if (!okn || cn <= 0) { done = true; return 0; }
                chunkLeft = cn;
            }
            if (want > chunkLeft) { want = (int)chunkLeft; }
            int got = Raw(buf, off, want);
            if (got <= 0) { done = true; return 0; }
            chunkLeft -= got;
            if (chunkLeft == 0) { Line(); }
            return got;
        }

        public bool ReadExact(byte[] buf, int n) {
            int got = 0;
            while (got < n) {
                int r = Read(buf, got, n - got);
                if (r <= 0) { return false; }
                got += r;
            }
            return true;
        }

        public byte[] ReadAll(int cap) {
            MemoryStream ms = new MemoryStream();
            byte[] b = new byte[65536];
            while (true) {
                int r = Read(b, 0, b.Length);
                if (r <= 0) { break; }
                ms.Write(b, 0, r);
                if (ms.Length > cap) { break; }
            }
            return ms.ToArray();
        }
    }

    // ---------- json ----------

    static string Num(double d) {
        if (d == Math.Floor(d) && Math.Abs(d) < 1e15) { return ((long)d).ToString(); }
        return d.ToString("0.##", System.Globalization.CultureInfo.InvariantCulture);
    }

    // the installed OBS version, read from the uninstall key: the card reports it instead
    // of asking him which version he has
    static string ObsVersion() {
        string v = "";
        string[] keys = new string[] {
            @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\OBS Studio",
            @"SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\OBS Studio"
        };
        for (int i = 0; i < keys.Length && v.Length == 0; i++) {
            try {
                Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(keys[i]);
                if (k != null) {
                    object o = k.GetValue("DisplayVersion");
                    if (o != null) { v = o.ToString(); }
                    k.Close();
                }
            } catch { }
        }
        return v;
    }

    static string ObsExe() {
        string dir = "";
        try {
            Microsoft.Win32.RegistryKey k = Microsoft.Win32.Registry.LocalMachine.OpenSubKey(
                @"SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\OBS Studio");
            if (k != null) {
                object o = k.GetValue("InstallLocation");
                if (o != null) { dir = o.ToString(); }
                k.Close();
            }
        } catch { }
        if (dir != null && dir.Length > 0) {
            string p = Path.Combine(Path.Combine(Path.Combine(dir, "bin"), "64bit"), "obs64.exe");
            try { if (File.Exists(p)) { return p; } } catch { }
        }
        string[] guess = new string[] {
            @"C:\Program Files\obs-studio\bin\64bit\obs64.exe",
            @"C:\Program Files (x86)\obs-studio\bin\64bit\obs64.exe"
        };
        for (int i = 0; i < guess.Length; i++) {
            try { if (File.Exists(guess[i])) { return guess[i]; } } catch { }
        }
        return "";
    }

    static bool OpenObs() {
        try {
            string exe = ObsExe();
            if (exe.Length == 0) { return false; }
            System.Diagnostics.ProcessStartInfo si = new System.Diagnostics.ProcessStartInfo(exe);
            try { si.WorkingDirectory = Path.GetDirectoryName(exe); } catch { }
            System.Diagnostics.Process.Start(si);
            return true;
        } catch { return false; }
    }

    public static string JsonStr(string t) {
        if (t == null) { return "\"\""; }
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < t.Length; i++) {
            char c = t[i];
            switch (c) {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    if (c < 32) { sb.Append("\\u").Append(((int)c).ToString("x4")); }
                    else { sb.Append(c); }
                    break;
            }
        }
        sb.Append("\"");
        return sb.ToString();
    }

    // ---------- state ----------

    public bool StateOk = true;

    // the language every surface the user reads is drawn in. Arabic is the default.
    public string LangCode = "ar";

    // the three auxiliary listeners report whether they actually came up
    public bool CtlUp = true;
    public bool BeaconUp = true;

    // set by the host so a changed address lands in the log the user can read
    public System.Action<string> Log = null;

    // called when the language changes, so the window chrome can redraw itself
    public System.Action OnLangChange = null;
    public System.Action OnSettingsChange = null;

    public int LanChanged = 0;
    long lanCheckTick = 0;

    string RouteIp() {
        try {
            System.Net.Sockets.Socket so = new System.Net.Sockets.Socket(
                System.Net.Sockets.AddressFamily.InterNetwork,
                System.Net.Sockets.SocketType.Dgram,
                System.Net.Sockets.ProtocolType.Udp);
            so.Connect("8.8.8.8", 53);
            string a = ((IPEndPoint)so.LocalEndPoint).Address.ToString();
            so.Close();
            return a;
        } catch { return ""; }
    }

    // Sleep, wake, a DHCP lease, a different WiFi: the address changes and the QR on
    // screen, the beacon and the tray all go stale while the program looks healthy.
    // Checked at most every 10 s, on any request, so there is no extra thread to keep
    // alive and the PC page picks it up on its own 4 s refresh.
    public void MaybeRedetect() {
        if (TestMode) { return; }
        int now = System.Environment.TickCount;
        if (lanCheckTick != 0 && unchecked(now - (int)lanCheckTick) < 10000) { return; }
        lanCheckTick = now;
        try {
            string ip = RouteIp();
            if (ip.Length == 0) { return; }
            string was = (LanIps.Count > 0) ? LanIps[0] : "";
            if (ip == was) { return; }
            if (LanIps.Count == 0) { LanIps.Add(ip); } else { LanIps[0] = ip; }
            RefreshUrl();
            LanChanged++;
            try { Beacon.SetIp(ip); } catch { }
            string line = "address changed: " + (was.Length == 0 ? "(none)" : was) + " -> " + ip + "  now " + LanUrl;
            if (Log != null) { try { Log(line); } catch { } }
        } catch { }
    }

    bool ShareOn() {
        try { return PhoneCast.Sharing(); } catch { return false; }
    }

    // Control is allowed while he is actually looking at the PC: a live view
    // connection and a picture newer than five seconds. The phone sharing ITS
    // screen to the PC is a different thing and has nothing to do with this.
    // The app tells us it can see the screen. Nothing on the PC can know that: a socket
    // write proves the bytes left, not that anybody looked. So the gate asks the app,
    // and closes by itself when the heartbeats stop.
    public bool WatchOn = false;
    public int WatchTick = 0;

    bool ControlOk() {
        if (GateForceOff) { return false; }
        if (GateForceOn) { return true; }
        if (TestMode) { return true; }
        // the phone must be connected to this PC - watching the picture or sharing its
        // screen. The rule itself lives in Gate, in one place, for both routes.
        return Gate.Open();
    }

    // every control command leaves a line: what arrived and what was done with it
    public static long CtlSeen = 0;
    public static string LastCtl = "";
    public static string LastCtlWhy = "";

    void NoteCtl(string what, string why, string reply) {
        System.Threading.Interlocked.Increment(ref CtlSeen);
        LastCtl = what;
        LastCtlWhy = why;
        string line = "ctl " + what + " -> " + (reply == null || reply.Length == 0 ? why : reply);
        if (what.StartsWith("/mouse move")) { CtlLog.Tick("mouse", line); }
        else { CtlLog.Now(line); }
    }

    // does this folder actually take a file? create one, read it back, remove it
    public static bool Writable(string dir) {
        try {
            if (!Directory.Exists(dir)) { Directory.CreateDirectory(dir); }
            string probe = Path.Combine(dir, ".sl-write-test");
            File.WriteAllText(probe, "ok");
            string back = File.ReadAllText(probe);
            try { File.Delete(probe); } catch { }
            return back == "ok";
        } catch { return false; }
    }

    // the machine name is a real value the settings page shows; a machine without one
    // (or a system call that fails) must not take the page down with it
    public static string SafeMachineName() {
        try {
            string n = Environment.MachineName;
            if (n != null && n.Length > 0) { return n; }
        } catch { }
        return "PC";
    }

    public int RecW = 1280; // recording width, 0 = the screen's own width
    public int RecQ = 80;   // jpeg level the recording frames are encoded at
    public int RecFps = 30; // recording frame ceiling
    public bool RecCursor = true; // paint the mouse pointer into recorded frames

    static string netCache = "";
    static int netCacheTick = 0;
    // Which kind of network Windows has this PC on. Public is the one where an inbound
    // connection is blocked without asking, so it is worth saying out loud.
    public string NetJson() {
        int now = System.Environment.TickCount;
        if (netCache.Length == 0 || unchecked(now - netCacheTick) > 20000) {
            string nm = "";
            string prof = "unknown";
            try { prof = Firewall.NetProfile(out nm); } catch { }
            netCache = ",\"net\":\"" + Esc(prof) + "\",\"netName\":\"" + Esc(nm) + "\"";
            netCacheTick = now;
        }
        return netCache;
    }

    public string SettingsJson(bool saved, bool dirOk, bool fell) {
        return "{\"ok\":true,\"saved\":" + (saved ? "true" : "false") +
               ",\"lang\":\"" + (LangCode == "en" ? "en" : "ar") + "\"" +
               ",\"q\":\"" + Qual + "\"" +
               ",\"mon\":" + MonPref +
               ",\"dir\":\"" + Esc(ShareDir) + "\"" +
               ",\"dirOk\":" + (dirOk ? "true" : "false") +
               ",\"fellBack\":" + (fell ? "true" : "false") +
               ",\"auto\":" + (Auto ? "true" : "false") +
               ",\"hidden\":" + (Hidden ? "true" : "false") +
               ",\"cursor\":" + (CursorOn ? "true" : "false") +
               ",\"micauto\":" + (MicAuto ? "true" : "false") +
               ",\"phaudio\":" + (PhOn ? "true" : "false") +
               ",\"port\":" + Port +
               ",\"portpref\":" + PortPref +
               ",\"portSaved\":" + (saved ? "true" : "false") +
               ",\"camon\":" + (CamOn ? "true" : "false") +
               ",\"theme\":\"" + Theme + "\",\"acc\":\"" + Acc + "\"" +

               ",\"qw\":" + QWidth + ",\"qq\":" + QLevel + ",\"qfps\":" + QFps +
               ",\"recw\":" + RecW + ",\"recq\":" + RecQ + ",\"recfps\":" + RecFps +
               ",\"reccursor\":" + (RecCursor ? "true" : "false") + "}";
    }

    public static string Esc(string v) {
        if (v == null) { return ""; }
        return v.Replace("\\", "\\\\").Replace("\"", "\\\"");
    }

    // one place makes a code live: the token, the pair key when rotating, the URL, the
    // ports that answer on their own, and the saved state. Nothing else writes Token.
    // "The phone is here" for anything the PC hands over: the phone's own heartbeat, not
    // the control socket. The control socket is one connection the app opens for remote
    // control; a phone can be fully connected with it closed, and reading only that socket
    // is what made a connected phone look away.
    public static bool PhoneHere() {
        Srv sv = I;
        if (sv == null) { return false; }
        int t = sv.PhoneTick;
        return (t != 0) && unchecked(System.Environment.TickCount - t) < 90000;
    }

    // sent   = it went now
    // queued = the phone is here but its control socket is not open yet, so the line waits
    //          for that socket instead of being thrown away
    // none   = nobody to send to
    public static string PushToPhone(string line) {
        if (line == null || line.Length == 0) { return "none"; }
        Srv sv = I;
        if (sv != null && sv.TestMode) { return "none"; }
        try { if (CtlCast.Send(line)) { return "sent"; } } catch { }
        if (sv != null && PhoneHere()) {
            try { sv.PhoneQueue(line); return "queued"; } catch { }
        }
        return "none";
    }

    int PhoneQueue(string line) {
        lock (phoneOutSync) {
            int now = System.Environment.TickCount;
            phoneOut.RemoveAll(delegate(PhoneOutItem q) { return unchecked(now - q.T) >= 120000; });
            while (phoneOut.Count >= 10) { phoneOut.RemoveAt(0); }
            phoneOutId++;
            PhoneOutItem it = new PhoneOutItem();
            it.Id = phoneOutId; it.Line = line; it.T = now;
            phoneOut.Add(it);
            return phoneOutId;
        }
    }
    void PhoneFlush() {
        try {
            lock (phoneOutSync) {
                if (phoneOut.Count == 0) { return; }
                if (!CtlCast.HasClient()) { return; }
                int now = System.Environment.TickCount;
                List<PhoneOutItem> left = new List<PhoneOutItem>();
                for (int i = 0; i < phoneOut.Count; i++) {
                    PhoneOutItem q = phoneOut[i];
                    if (unchecked(now - q.T) >= 120000) { continue; }
                    bool ok = false;
                    try { ok = CtlCast.Send(q.Line); } catch { ok = false; }
                    if (!ok) { left.Add(q); }
                }
                phoneOut.Clear();
                phoneOut.AddRange(left);
            }
        } catch { }
    }
    int PhoneWaiting() { lock (phoneOutSync) { return phoneOut.Count; } }

    public static string NewCode() {
        // no 0/O/1/I: he reads this off a screen and types it on a phone
        const string al = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        byte[] r = new byte[8];
        try { using (var rng = System.Security.Cryptography.RandomNumberGenerator.Create()) { rng.GetBytes(r); } }
        catch { for (int i = 0; i < 8; i++) { r[i] = (byte)(System.Environment.TickCount >> (i % 4)); } }
        char[] o = new char[8];
        for (int i = 0; i < 8; i++) { o[i] = al[r[i] % al.Length]; }
        return new string(o);
    }
    public string RotateCode() {
        string prev = Token;
        Token = NewCode();
        Mode = "saved";
        Retire(prev);
        DropSessions("rotate");
        if (CodeMode == "rotating") {
            PairKey = Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N").Substring(0, 8);
        }
        if (LanIps.Count > 0) { LanUrl = "http://" + LanIps[0] + ":" + Port + "/" + Token; }
        if (!TestMode) { try { CtlCast.SetCode(Token); } catch { } try { PhoneCast.SetCode(Token); } catch { } try { Beacon.SetCode(Token); } catch { } }
        lastRotTick = System.Environment.TickCount;
        SaveState();
        return prev;
    }
    // A session is live while the phone is watching, sharing its own screen, or has asked
    // for anything in the last 15 seconds. When it stops being live, rotating mode takes a
    // new code. This runs at the top of every request, before the code is checked, so the
    // first request after the phone goes away is the one that finds the code changed.
    void CheckSession(int now) {
        // lines waiting for the phone go out on the first request after it connects, in
        // either mode. They used to flush only in rotating mode, so in the default mode a
        // queued file or clipboard line waited for ever
        try { PhoneFlush(); } catch { }
        // fixed mode has nothing else to watch, so the rest is one string compare
        if (CodeMode != "rotating") { return; }
        try {
            bool live = false;
            try { if (PhoneCast.Conns() > 0) { live = true; } } catch { }
            try { if (Streamer.Active() > 0) { live = true; } } catch { }
            if (!live && lastLanTick != 0 && unchecked(now - lastLanTick) < 15000) { live = true; }
            if (live) { sessHad = true; return; }
            if (!sessHad) { return; }
            if (CodeMode == "rotating" && (lastRotTick == 0 || unchecked(now - lastRotTick) > 5000)) {
                string prev = RotateCode();
                try { CtlLog.Now("code rotated after a session: " + prev + " -> " + Token); } catch { }
            }
            sessHad = false;
        } catch { }
    }

    // write it, then read it back: a save that quietly failed means the code he set is
    // gone after the next start and the phone is locked out with no explanation
    public bool SaveState() {
        try {
            string t = (Mode == "saved") ? Token : "";
            string o = "{\"mode\":\"" + Mode + "\",\"token\":\"" + t + "\",\"pair\":\"" + PairKey +
                       "\",\"codemode\":\"" + CodeMode +
                       "\",\"lang\":\"" + (LangCode == "en" ? "en" : "ar") +
                       "\",\"q\":\"" + Qual + "\",\"mon\":" + MonPref +
                       ",\"dir\":\"" + Esc(ShareDir) + "\"" +
                       ",\"auto\":" + (Auto ? 1 : 0) + ",\"hidden\":" + (Hidden ? 1 : 0) +
                       ",\"cursor\":" + (CursorOn ? 1 : 0) + ",\"micauto\":" + (MicAuto ? 1 : 0) +
                       ",\"phaudio\":" + (PhOn ? 1 : 0) +
                       ",\"portpref\":" + PortPref +
                       ",\"qset\":" + (QUserSet ? 1 : 0) + ",\"qw\":" + QWidth + ",\"qq\":" + QLevel +
                       ",\"recw\":" + RecW + ",\"recq\":" + RecQ + ",\"recfps\":" + RecFps +
                       ",\"reccursor\":" + (RecCursor ? 1 : 0) + ",\"recver\":1" +
                       ",\"camon\":" + (CamOn ? 1 : 0) + "}";
            File.WriteAllText(StatePath, o, new UTF8Encoding(false));
            string back = File.ReadAllText(StatePath);
            StateOk = (back == o);
            return StateOk;
        } catch {
            StateOk = false;
            return false;
        }
    }

    public void LoadState() {
        Mode = "saved";
        string savedToken = "";
        PairKey = "";
        try {
            if (File.Exists(StatePath)) {
                string st = File.ReadAllText(StatePath);
                string m = JStr(st, "mode");
                if (m == "saved" || m == "session") { Mode = m; }
                savedToken = JStr(st, "token");
                if (savedToken == null) { savedToken = ""; }
                string pk = JStr(st, "pair");
                if (pk != null) { PairKey = pk; }
                string cm = JStr(st, "codemode");
                if (cm == "rotating" || cm == "fixed") { CodeMode = cm; }
                string lg = JStr(st, "lang");
                if (lg == "en") { LangCode = "en"; } else { LangCode = "ar"; }
                string qs2 = JStr(st, "q");
                if (qs2 == "high" || qs2 == "mid" || qs2 == "low") { Qual = qs2; }
                int mp2 = (int)JNum(st, "mon", 1);
                if (mp2 >= 0 && mp2 <= 16) { MonPref = mp2; }
                string dr2 = JStr(st, "dir");
                if (dr2 != null && dr2.Length > 0) { ShareDir = dr2; }
                Auto = JNum(st, "auto", 0) == 1;
                Hidden = JNum(st, "hidden", 0) == 1;
                CursorOn = JNum(st, "cursor", 1) == 1;
                MicAuto = JNum(st, "micauto", 0) == 1;
                PhOn = JNum(st, "phaudio", 0) == 1;
                PhAudio.SetWanted(PhOn);
                int pp = (int)JNum(st, "portpref", 0);
                if (pp >= 1024 && pp <= 65535) { PortPref = pp; }
                CamOn = JNum(st, "camon", 1) != 0;
                string th2 = JStr(st, "theme");
                if (th2 == "dark" || th2 == "light") { Theme = th2; }
                string ac2 = JStr(st, "acc");
                if (ac2 != null && ac2.Length > 0) { Acc = ac2; }
                QUserSet = (JNum(st, "qset", 0) == 1);
                if (QUserSet) {
                    int qw = (int)JNum(st, "qw", 960); if (qw >= 320 && qw <= 3840) { QWidth = qw; }
                    int qq = (int)JNum(st, "qq", 50); if (qq >= 20 && qq <= 95) { QLevel = qq; }
                }
                int qf = (int)JNum(st, "qfps", 30); if (qf >= 5 && qf <= 60) { QFps = qf; }
                int rw = (int)JNum(st, "recw", 1280); if (rw == 0 || (rw >= 640 && rw <= 3840)) { RecW = rw; }
                int rq = (int)JNum(st, "recq", 80); if (rq >= 50 && rq <= 95) { RecQ = rq; }
                int rf = (int)JNum(st, "recfps", 30); if (rf >= 15 && rf <= 60) { RecFps = rf; }
                RecCursor = JNum(st, "reccursor", 1) != 0;
                // a file written before the lighter default was saved with the old one
                // inside it, so a fresh default would never reach a copy that has already
                // run once. Those two numbers were never chosen by anyone, they were ours,
                // so they move once and then the file carries its own version and stops.
                if ((int)JNum(st, "recver", 0) < 1) {
                    if (RecW == 0) { RecW = 1280; }
                    if (RecQ == 92) { RecQ = 80; }
                }
            }
        } catch { }
        try { CamStore.Want = CamOn; } catch { }
        // a saved recording size has to reach the capture loop at startup, not only when
        // the settings page is saved again
        try {
            CaptureService.RecTargetW = RecW; CaptureService.RecQ = RecQ;
            CaptureService.RecFps = RecFps; CaptureService.RecCursorOn = RecCursor;
        } catch { }
        if (Mode == "saved" && savedToken.Length >= 4) { Token = savedToken; }
        else { Token = Guid.NewGuid().ToString("N").Substring(0, 10); }
        if (PairKey.Length < 16) { PairKey = Guid.NewGuid().ToString("N") + Guid.NewGuid().ToString("N").Substring(0, 8); }
        SaveState();
    }

    public void DetectLan() {
        LanIps = new List<string>();
        try {
            System.Net.Sockets.Socket so = new System.Net.Sockets.Socket(
                System.Net.Sockets.AddressFamily.InterNetwork,
                System.Net.Sockets.SocketType.Dgram,
                System.Net.Sockets.ProtocolType.Udp);
            so.Connect("8.8.8.8", 53);
            LanIps.Add(((IPEndPoint)so.LocalEndPoint).Address.ToString());
            so.Close();
        } catch { }
        try {
            IPAddress[] addrs = Dns.GetHostAddresses(Dns.GetHostName());
            for (int i = 0; i < addrs.Length; i++) {
                string a = addrs[i].ToString();
                if (addrs[i].AddressFamily == AddressFamily.InterNetwork && !a.StartsWith("127.") && !a.StartsWith("169.254.") && !LanIps.Contains(a)) {
                    LanIps.Add(a);
                }
            }
        } catch { }
        LanUrl = LanIps.Count > 0 ? ("http://" + LanIps[0] + ":" + Port + "/" + Token) : "";
    }

    public void RefreshUrl() {
        LanUrl = LanIps.Count > 0 ? ("http://" + LanIps[0] + ":" + Port + "/" + Token) : "";
    }

}
}
