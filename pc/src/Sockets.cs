using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

namespace ScreenLink {
public class FrameStore {
    static byte[] latest = new byte[0];
    static long seq = 0;
    static int stamp = 0;
    public static readonly object Sync = new object();

    public static void Publish(byte[] b) {
        lock (Sync) {
            latest = b;
            seq++;
            stamp = System.Environment.TickCount;
            System.Threading.Monitor.PulseAll(Sync);
        }
    }

    // when the picture was captured. The recorder writes its file on a fixed-rate
    // timeline, so it needs this and not the tick it happened to read the frame.
    public static int Stamp() { lock (Sync) { return stamp; } }

    public static void Clear() {
        lock (Sync) {
            latest = new byte[0];
            seq++;
            System.Threading.Monitor.PulseAll(Sync);
        }
    }

    // caller must hold Sync
    public static byte[] Peek(out long s) { s = seq; return latest; }
}

public class Streamer {
    static int active = 0;
    static readonly System.Collections.Generic.List<System.Net.Sockets.NetworkStream> live =
        new System.Collections.Generic.List<System.Net.Sockets.NetworkStream>();
    static readonly object liveSync = new object();

    // The code changed: every stream that was let in with the old one is closed here. A
    // mirror that keeps running on a code that no longer exists is the bug he reported.
    public static void DropAll() {
        System.Collections.Generic.List<System.Net.Sockets.NetworkStream> copy;
        lock (liveSync) { copy = new System.Collections.Generic.List<System.Net.Sockets.NetworkStream>(live); live.Clear(); }
        for (int i = 0; i < copy.Count; i++) { try { copy[i].Close(); } catch { } }
    }
    public static int Active() { return active; }
    public static int FramesSent() { return txCount; }
    public static int Behind() { return txBehind; }

    // What the writer is doing, so the queue can be seen instead of guessed at:
    // txMs     how long the last frame took to hand to the socket (0 means it never blocked)
    // txMax    the worst of the last 30 frames
    // txBehind frames published while the last write was in flight. This is the number that
    //          climbs when the link cannot keep up, and it is the queue depth that matters
    // txKbps   what the stream is actually putting on the wire
    // latMs  capture -> the frame is on the socket: the whole path, not just the write
    // latMax the worst of the last 30 frames
    // latAvg the mean of the last 30 frames
    static volatile int latMs = 0;
    static volatile int latMax = 0;
    static volatile int latAvg = 0;
    static long latSum = 0;
    static int latN = 0;

    static volatile int txMs = 0;
    public static int TxMsValue() { return txMs; }
    static volatile int txMaxMs = 0;
    static volatile int txBehind = 0;
    static volatile int txKbps = 0;
    static long txBytes = 0;
    static int txWin = 0;
    static int txCount = 0;
    static volatile bool txWriting = false;
    static int txStartTick = 0;

    static int encMsNow() { try { return CaptureService.EncMsNow(); } catch { return 0; } }

    public static string TxJson() {
        // txBusy is how long the write in flight has been blocked right now. It is the
        // only one of these that is true while the socket is stuck, so it is the number
        // to watch: 0 means the link is keeping up, hundreds of ms means it is not.
        int busy = 0;
        if (txWriting) { busy = unchecked(System.Environment.TickCount - txStartTick); }
        return "\"txMs\":" + txMs + ",\"txMax\":" + txMaxMs + ",\"txBusy\":" + busy +
               ",\"txBehind\":" + txBehind + ",\"txKbps\":" + txKbps +
               ",\"latMs\":" + latMs + ",\"latMax\":" + latMax + ",\"latAvg\":" + latAvg +
               ",\"encMs\":" + encMsNow();
    }

    public static void ServeAsync(System.Net.Sockets.NetworkStream s) {
        System.Threading.Thread t = new System.Threading.Thread(delegate() { Serve(s); });
        t.IsBackground = true;
        t.Start();
    }

    static void Serve(System.Net.Sockets.NetworkStream s) {
        System.Threading.Interlocked.Increment(ref active);
        lock (liveSync) { live.Add(s); }
        try {
            s.WriteTimeout = 15000;
            byte[] head = System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-store, no-cache\r\nPragma: no-cache\r\nConnection: close\r\n\r\n");
            s.Write(head, 0, head.Length);
            s.Flush();
            // a new viewer gets a fresh frame straight away, not the next one the encoder
            // happens to publish after its duplicate skip
            try { CaptureService.Invalidate(); } catch { }
            long lastSeq = -1;
            int start = System.Environment.TickCount;
            int lastSent = start;
            byte[] lastFrame = null;
            byte[] crlf = new byte[] { 13, 10 };
            while (true) {
                if (SessionLock.Stop()) { break; }
                if (System.Environment.TickCount - start > 3600000) { break; }
                byte[] f;
                long sq;
                lock (FrameStore.Sync) {
                    f = FrameStore.Peek(out sq);
                    if (sq == lastSeq || f.Length == 0) {
                        System.Threading.Monitor.Wait(FrameStore.Sync, 200);
                        f = FrameStore.Peek(out sq);
                    }
                }
                bool resend = false;
                if (sq == lastSeq || f.Length == 0) {
                    if (lastFrame == null) { continue; }
                    if (System.Environment.TickCount - lastSent < 5000) { continue; }
                    f = lastFrame;
                    resend = true;
                }
                if (!resend) { lastSeq = sq; lastFrame = f; }
                lastSent = System.Environment.TickCount;
                byte[] h = System.Text.Encoding.ASCII.GetBytes("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.Length + "\r\n\r\n");
                byte[] one = new byte[h.Length + f.Length + 2];
                System.Buffer.BlockCopy(h, 0, one, 0, h.Length);
                System.Buffer.BlockCopy(f, 0, one, h.Length, f.Length);
                one[one.Length - 2] = 13;
                one[one.Length - 1] = 10;
                txStartTick = System.Environment.TickCount;
                txWriting = true;
                long w0 = System.Diagnostics.Stopwatch.GetTimestamp();
                try {
                    s.Write(one, 0, one.Length);
                    s.Flush();
                    // a frame went out to a viewer: the gate asks this, not the path name
                    try { CapClock.Served(); } catch { }
                } finally { txWriting = false; }
                long w1 = System.Diagnostics.Stopwatch.GetTimestamp();
                int took = (int)((w1 - w0) * 1000L / System.Diagnostics.Stopwatch.Frequency);
                txMs = took;
                // how old the picture already was when it reached the socket
                int capT = 0;
                try { capT = CaptureService.FrameCapTick(); } catch { }
                if (capT != 0) {
                    int lat = unchecked(System.Environment.TickCount - capT);
                    if (lat >= 0 && lat < 60000) {
                        latMs = lat;
                        if (lat > latMax) { latMax = lat; }
                        latSum += lat;
                        latN++;
                        if (latN >= 30) { latAvg = (int)(latSum / latN); latSum = 0; latN = 0; }
                    }
                }
                txCount++;
                if (txCount % 30 == 0) { txMaxMs = took; } else if (took > txMaxMs) { txMaxMs = took; }
                long curSeq;
                lock (FrameStore.Sync) { FrameStore.Peek(out curSeq); }
                long bh = curSeq - sq;
                txBehind = (int)(bh < 0 ? 0 : (bh > 999 ? 999 : bh));
                txBytes += one.Length;
                int tn = System.Environment.TickCount;
                if (txWin == 0) { txWin = tn; txBytes = one.Length; }
                else if (unchecked(tn - txWin) >= 1000) {
                    int span = unchecked(tn - txWin);
                    txKbps = (int)(txBytes * 8 / 1000.0 / (span / 1000.0));
                    txWin = tn;
                    txBytes = 0;
                }
            }
        } catch { }
        finally {
            int left = System.Threading.Interlocked.Decrement(ref active);
            lock (liveSync) { live.Remove(s); }
            txMs = 0;
            txBehind = 0;
            txKbps = 0;
            if (left <= 0) {
                // nobody is watching: drop the held frame, and make sure the next capture is
                // encoded instead of being skipped as a duplicate, so a reconnect is not blank
                try { FrameStore.Clear(); } catch { }
                try { CaptureService.Invalidate(); } catch { }
            }
            try { s.Close(); } catch { }
        }
    }
}

// One line per control event, and one line per second for whatever arrives in a stream.
// The point is that a click which never lands leaves a trace: what arrived, what was done
// with it, and when the gate opened or closed.
public static class CtlLog {
    public static System.Action<string> Sink;

    static readonly object s = new object();
    static readonly System.Collections.Generic.Dictionary<string, int> lastTick =
        new System.Collections.Generic.Dictionary<string, int>();
    static readonly System.Collections.Generic.Dictionary<string, int> skipped =
        new System.Collections.Generic.Dictionary<string, int>();
    static readonly System.Collections.Generic.Dictionary<string, string> lastLine =
        new System.Collections.Generic.Dictionary<string, string>();

    public static void Now(string line) {
        System.Action<string> k = Sink;
        if (k == null) { return; }
        try { k(line); } catch { }
    }

    // a stream of commands: the first one is written at once, then at most one line per
    // second per key, carrying how many came in and the last of them
    public static void Tick(string key, string line) {
        lock (s) {
            int t;
            bool have = lastTick.TryGetValue(key, out t);
            int now = System.Environment.TickCount;
            int c;
            skipped.TryGetValue(key, out c);
            if (!have) {
                lastTick[key] = now;
                skipped[key] = 0;
                lastLine[key] = line;
                Now(line);
                return;
            }
            if (unchecked(now - t) < 1000) {
                skipped[key] = c + 1;
                lastLine[key] = line;
                return;
            }
            string tl;
            lastLine.TryGetValue(key, out tl);
            string outLine = line;
            if (c > 0 && tl != null) { outLine = line + "   [+" + c + " more, last: " + tl + "]"; }
            lastTick[key] = now;
            skipped[key] = 0;
            lastLine[key] = line;
            Now(outLine);
        }
    }
}

// ONE place decides whether control is obeyed, and ONE line changes the rule.
// Today: the phone must be connected to this PC - watching the picture (a live viewer on
// the stream) or sharing its own screen (a live connection on the phone-cast port).
// ShareOnly = true goes back to the older rule, where only the phone-screen share counts.
public static class Gate {
    public static bool ShareOnly = false;

    public static bool Open() {
        try {
            if (ShareOnly) { return PhoneCast.Sharing(); }
            if (PhoneCast.Conns() > 0) { return true; }
            if (Streamer.Active() > 0) { return true; }
        } catch { }
        return false;
    }

    public static string Why() {
        return (ShareOnly ? "shareOnly " : "") + "conns=" + PhoneCast.Conns() +
               " frameAge=" + PhoneCast.FrameAgeMs() + " viewers=" + Streamer.Active();
    }
}

public class AudioStreamer {
    public static void ServeAsync(System.Net.Sockets.NetworkStream s) {
        System.Threading.Thread t = new System.Threading.Thread(delegate() { Serve(s); });
        t.IsBackground = true;
        t.Start();
    }

    static void Serve(System.Net.Sockets.NetworkStream s) {
        AudioTap.ClientUp();
        try {
            s.WriteTimeout = 15000;
            // the header carries the format the capture is really running at. A header that
            // disagrees with the bytes is a phone that plays noise, or nothing at all.
            int rate = 48000, ch = 2;
            try { rate = AudioTap.Rate(); ch = AudioTap.Channels(); } catch { }
            if (rate <= 0) { rate = 48000; }
            if (ch <= 0) { ch = 2; }
            string dev = "";
            try { dev = AudioTap.DeviceName(); } catch { }
            CtlLog.Now("audio client up: rate=" + rate + " ch=" + ch + " bits=" + AudioTap.Bits() + " device=" + dev);
            byte[] head = System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: audio/L16;rate=" + rate + ";channels=" + ch + "\r\nCache-Control: no-store, no-cache\r\nConnection: close\r\n\r\n");
            s.Write(head, 0, head.Length);
            s.Flush();
            byte[] buf = new byte[8192];
            int idle = 0;
            int logTick = System.Environment.TickCount;
            long logPkts = AudioTap.Pkts();
            long logBytes = AudioTap.Bytes();
            long sent = 0;
            while (true) {
                int n = AudioTap.Read(buf, buf.Length);
                if (n > 0) { s.Write(buf, 0, n); s.Flush(); sent += n; idle = 0; }
                else {
                    System.Threading.Thread.Sleep(10);
                    idle += 10;
                    if (idle > 60000) { break; }
                }
                int now = System.Environment.TickCount;
                if (unchecked(now - logTick) >= 1000) {
                    // a capture thread that died or delivers nothing is restarted here, not
                    // left reading "on" while the phone hears silence
                    try { AudioTap.Ensure(); } catch { }
                    long p = AudioTap.Pkts();
                    long b = AudioTap.Bytes();
                    CtlLog.Now("audio pkts +" + (p - logPkts) + " bytes +" + (b - logBytes) +
                               " sent +" + sent + " age=" + AudioTap.PktAgeMs() + "ms on=" +
                               (AudioTap.On() ? 1 : 0) + " run=" + (AudioTap.Running() ? 1 : 0) +
                               " stall=" + (AudioTap.Stalled() ? 1 : 0) +
                               " device=" + dev + " err=" + AudioTap.Error());
                    logPkts = p; logBytes = b; sent = 0; logTick = now;
                }
            }
        } catch { }
        finally {
            AudioTap.ClientDown();
            CtlLog.Now("audio client down");
            try { s.Close(); } catch { }
        }
    }
}

public class PhoneCast {
    static System.Threading.Thread th;
    static volatile bool running = false;
    static System.Net.Sockets.TcpListener listener = null;
    static int conns = 0;
    static int lastFrameTick = 0;
    static int connSeq = 0;
    static volatile int activeConn = 0;
    static int cw = 0, ch = 0;
    static int port = 8732;
    static byte[] latest = new byte[0];
    static long seq = 0;
    static long frameNo = 0;
    static string lastError = "";
    static double fps = 0;
    static int winCount = 0;
    static long winStart = 0;
    public static readonly object Sync = new object();
    static System.Collections.Generic.Queue<byte[]> q = new System.Collections.Generic.Queue<byte[]>();
    static volatile bool cleared = false;
    static volatile string code = "";
    static byte[] keyFrame = new byte[0];
    static byte[] spsFrame = new byte[0];
    static byte[] ppsFrame = new byte[0];

    // false means the phone-to-PC port never bound, so nothing can arrive
    public static bool Up() { return listener != null; }

    // what the gate and /status need: is a phone connected right now, how old is its last
    // frame, and how many frames has it sent since it connected
    public static int Conns() { return System.Threading.Interlocked.CompareExchange(ref conns, 0, 0); }
    public static int FrameAgeMs() {
        int lf;
        lock (Sync) { lf = lastFrameTick; }
        if (lf == 0) { return -1; }
        return unchecked(System.Environment.TickCount - lf);
    }
    public static long Frames() { lock (Sync) { return frameNo; } }

    public static byte[] KeyFrame() { lock (Sync) { return keyFrame; } }
    public static byte[] SpsFrame() { lock (Sync) { return spsFrame; } }
    public static byte[] PpsFrame() { lock (Sync) { return ppsFrame; } }

    static int NalTypeAt(byte[] b, int off) {
        if (b == null || off + 1 > b.Length) { return 0; }
        return b[off] & 0x1f;
    }

    static bool HasNal(byte[] b, int want1, int want2) {
        if (b == null || b.Length < 5) { return false; }
        bool sawStart = false;
        for (int i = 0; i + 3 < b.Length; i++) {
            if (b[i] == 0 && b[i + 1] == 0 && b[i + 2] == 1) {
                sawStart = true;
                int t = b[i + 3] & 0x1f;
                if (t == want1 || (want2 > 0 && t == want2)) { return true; }
            }
        }
        if (!sawStart) {
            int t2 = NalTypeAt(b, 4);
            if (t2 == want1 || (want2 > 0 && t2 == want2)) { return true; }
        }
        return false;
    }

    public static void SetCode(string c) { code = (c == null) ? "" : c; }

    static readonly System.Collections.Generic.List<System.Net.Sockets.NetworkStream> actives =
        new System.Collections.Generic.List<System.Net.Sockets.NetworkStream>();
    static readonly object activesSync = new object();

    // the code changed: the phone's screen feed goes with it
    public static void DropAll() {
        System.Collections.Generic.List<System.Net.Sockets.NetworkStream> copy;
        lock (activesSync) { copy = new System.Collections.Generic.List<System.Net.Sockets.NetworkStream>(actives); actives.Clear(); }
        for (int i = 0; i < copy.Count; i++) { try { copy[i].Close(); } catch { } }
    }

    static bool CodeOk(string given) {
        string c = code;
        if (c == null || c.Length == 0 || given == null) { return false; }
        given = given.Trim();
        if (given.Length != c.Length) { return false; }
        int diff = 0;
        for (int i = 0; i < c.Length; i++) { diff |= (c[i] ^ given[i]); }
        return diff == 0;
    }

    static string ReadLine(System.Net.Sockets.NetworkStream s, int max) {
        System.Text.StringBuilder b = new System.Text.StringBuilder();
        try {
            while (true) {
                int v = s.ReadByte();
                if (v < 0) { break; }
                if (v == 10) { break; }
                if (v != 13) { b.Append((char)v); }
                if (b.Length > max) { break; }
            }
        } catch { }
        return b.ToString().Trim();
    }

    public static void Clear() {
        lock (Sync) {
            latest = new byte[0];
            keyFrame = new byte[0];
            spsFrame = new byte[0];
            ppsFrame = new byte[0];
            q.Clear();
            cleared = true;
            seq++;
            System.Threading.Monitor.PulseAll(Sync);
        }
    }

    public static bool TryDequeue(out byte[] b) {
        b = null;
        lock (Sync) {
            if (q.Count == 0) { return false; }
            b = q.Dequeue();
            return true;
        }
    }

    public static int QueueCount() { lock (Sync) { return q.Count; } }

    // how far behind the page may fall before the oldest pictures are thrown away
    const int QCap = 8;

    // caller holds Sync. Throw away the oldest frames, and when a frame the decoder can
    // start from is in the queue, throw away everything before it so what is left decodes
    // cleanly instead of as artifacts.
    static void CatchUp() {
        if (q.Count <= QCap) { return; }
        byte[][] arr = q.ToArray();
        int lastIdr = -1;
        for (int i = arr.Length - 1; i >= 0; i--) {
            if (HasNal(arr[i], 5, 0)) { lastIdr = i; break; }
        }
        int drop = (lastIdr > 0) ? lastIdr : (arr.Length - QCap);
        if (drop <= 0) { return; }
        for (int i = 0; i < drop && q.Count > 0; i++) { q.Dequeue(); }
    }

    public static void Start(int p) {
        if (running) { return; }
        port = p;
        running = true;
        th = new System.Threading.Thread(Loop);
        th.IsBackground = true;
        th.Start();
    }

    // caller must hold Sync
    public static byte[] Peek(out long s) { s = seq; return latest; }

    // Control is only allowed while a phone screen is actually being shared: a live
    // connection plus a frame that is not stale. The connection drops it the instant the
    // app disconnects; the five-second frame window keeps a hiccup from flickering it off.
    public static bool Sharing() {
        int lf;
        lock (Sync) { lf = lastFrameTick; }
        if (System.Threading.Interlocked.CompareExchange(ref conns, 0, 0) <= 0) { return false; }
        if (lf == 0) { return false; }
        int age = System.Environment.TickCount - lf;
        return (age >= 0 && age < 5000);
    }

    public static string Status() {
        int lf;
        lock (Sync) { lf = lastFrameTick; }
        int age = System.Environment.TickCount - lf;
        bool fresh = (lf != 0 && age >= 0 && age < 5000);
        bool upNow = fresh || (System.Threading.Interlocked.CompareExchange(ref conns, 0, 0) > 0);
        return "{\"port\":" + port + ",\"up\":" + (upNow ? "true" : "false") + ",\"w\":" + cw + ",\"h\":" + ch +
               ",\"frames\":" + frameNo + ",\"fps\":" + fps + ",\"cleared\":" + (cleared ? "true" : "false") +
               ",\"err\":\"" + lastError.Replace("\"", "'") + "\"}";
    }

    static void Loop() {
        while (running && listener == null) {
            try {
                listener = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Any, port);
                listener.Start();
            } catch (System.Exception ex) {
                listener = null;
                lastError = "listen: " + ex.Message;
                System.Threading.Thread.Sleep(2000);
            }
        }
        if (!running) { return; }
        while (running) {
            try {
                System.Net.Sockets.TcpClient c = listener.AcceptTcpClient();
                c.NoDelay = true;
                try { c.SendBufferSize = 65536; } catch { }
                System.Net.Sockets.TcpClient cc = c;
                System.Threading.Thread tc = new System.Threading.Thread(delegate() { try { Handle(cc); } catch { } });
                tc.IsBackground = true;
                tc.Start();
            } catch (System.Exception ex) {
                lastError = ex.Message;
                System.Threading.Thread.Sleep(200);
            }
        }
    }

    static bool ReadExact(System.Net.Sockets.NetworkStream s, byte[] buf, int len) {
        int got = 0;
        while (got < len) {
            int n = s.Read(buf, got, len - got);
            if (n <= 0) { return false; }
            got += n;
        }
        return true;
    }

    static void Handle(System.Net.Sockets.TcpClient c) {
        System.Net.Sockets.NetworkStream s = c.GetStream();
        bool counted = false;
        int myId = 0;
        try {
            s.ReadTimeout = 15000;
            System.Text.StringBuilder sb = new System.Text.StringBuilder();
            while (true) {
                int b = s.ReadByte();
                if (b < 0) { throw new System.Exception("eof before header"); }
                if (b == 10) { break; }
                if (b != 13) { sb.Append((char)b); }
                if (sb.Length > 200) { break; }
            }
            string line = sb.ToString().Trim();
            string[] parts = line.Split(' ');
            int lcw = 0, lch = 0;
            bool okAuth = false;
            if (parts.Length >= 4 && parts[0] == "SLV2") {
                if (CodeOk(parts[1])) {
                    int.TryParse(parts[2], out lcw);
                    int.TryParse(parts[3], out lch);
                    okAuth = (lcw > 0 && lch > 0);
                }
            } else if (parts.Length >= 3 && parts[0] == "SLV1") {
                int.TryParse(parts[1], out lcw);
                int.TryParse(parts[2], out lch);
                try { s.ReadTimeout = 2000; } catch { }
                string l2 = ReadLine(s, 200);
                string[] p2 = l2.Split(' ');
                okAuth = (p2.Length >= 2 && p2[0] == "AUTH" && CodeOk(p2[1]) && lcw > 0 && lch > 0);
            }
            if (!okAuth) {
                if (activeConn == 0) { lastError = "auth required"; }
                try {
                    byte[] no = System.Text.Encoding.ASCII.GetBytes("NOAUTH\n");
                    s.Write(no, 0, no.Length);
                    s.Flush();
                } catch { }
                try { c.Close(); } catch { }
                return;
            }
            try { s.ReadTimeout = 15000; } catch { }
            myId = System.Threading.Interlocked.Increment(ref connSeq);
            activeConn = myId;
            cw = lcw; ch = lch;
            System.Threading.Interlocked.Increment(ref conns);
            counted = true;
            lock (activesSync) { actives.Add(s); }
            frameNo = 0;
            winStart = 0;
            winCount = 0;
            lastError = "";
            // a rebuilt encoder can come back at a different size: parameter sets and the
            // keyframe from the last session would configure the page for the old picture
            spsFrame = new byte[0];
            ppsFrame = new byte[0];
            keyFrame = new byte[0];
            lock (Sync) { q.Clear(); }
            byte[] lenBuf = new byte[4];
            while (running) {
                if (activeConn != myId) { break; }
                if (!ReadExact(s, lenBuf, 4)) { break; }
                int n = (lenBuf[0] << 24) | (lenBuf[1] << 16) | (lenBuf[2] << 8) | lenBuf[3];
                if (n <= 0 || n > 8000000) {
                    int m = (lenBuf[3] << 24) | (lenBuf[2] << 16) | (lenBuf[1] << 8) | lenBuf[0];
                    if (m > 0 && m <= 8000000) { n = m; } else { lastError = "bad length"; break; }
                }
                byte[] frame = new byte[n];
                if (!ReadExact(s, frame, n)) { break; }
                if (HasNal(frame, 7, 0)) { spsFrame = frame; }
                if (HasNal(frame, 8, 0)) { ppsFrame = frame; }
                if (HasNal(frame, 5, 7)) { keyFrame = frame; }
                lock (Sync) {
                    if (activeConn != myId) { break; }
                    latest = frame;
                    lastFrameTick = System.Environment.TickCount;
                    cleared = false;
                    q.Enqueue(frame);
                    // A queue is latency. The mirror must show the newest picture, so a
                    // backlog is dropped, not carried: eight frames is about a quarter of a
                    // second at 30 fps, and the phone's own keyframes are where the decoder
                    // restarts cleanly. Before this the queue held 120 frames, four seconds
                    // of video, and every one of them was a frame the page had to draw
                    // before it caught up.
                    if (q.Count > QCap) { CatchUp(); }
                    seq++;
                    frameNo++;
                    System.Threading.Monitor.PulseAll(Sync);
                }
                int now = System.Environment.TickCount;
                if (winStart == 0) { winStart = now; winCount = 0; }
                winCount++;
                if (now - winStart >= 1000) {
                    fps = System.Math.Round(winCount * 1000.0 / (now - winStart), 1);
                    winStart = now;
                    winCount = 0;
                }
            }
        } catch (System.Exception ex) {
            if (myId == 0 || activeConn == myId) { lastError = ex.GetType().Name + ": " + ex.Message; }
        } finally {
            if (counted) { System.Threading.Interlocked.Decrement(ref conns); }
            lock (activesSync) { actives.Remove(s); }
            if (myId != 0 && activeConn == myId) { activeConn = 0; fps = 0; }
            // the phone stopped sending: say so and drop what nobody will see, so the PC page
            // reads "closed" instead of freezing on the last picture
            if (counted && System.Threading.Interlocked.CompareExchange(ref conns, 0, 0) <= 0) {
                lock (Sync) {
                    // the frames are gone, but SPS/PPS and the last keyframe are the decoder's
                    // configuration, not state: wiping them leaves the next session with
                    // nothing to build a decoder from, and the picture never comes back
                    latest = new byte[0];
                    q.Clear();
                    cleared = true;
                    seq++;
                    System.Threading.Monitor.PulseAll(Sync);
                }
            }
            try { s.Close(); } catch { }
            try { c.Close(); } catch { }
        }
    }
}

public class PhoneStreamer {

    // why the last mirror response ended, and when. The page reconnects on its own, so a
    // cut that repeats every few seconds is invisible from the outside unless we say why.
    static volatile string endReason = "";
    static int endTick = 0;
    public static string EndReason() { return endReason; }
    public static int EndAgeMs() {
        int t = endTick;
        if (t == 0) { return -1; }
        return unchecked(System.Environment.TickCount - t);
    }

    static void WriteFrame(System.Net.Sockets.NetworkStream s, byte[] f) {
        byte[] one = new byte[4 + f.Length];
        one[0] = (byte)(f.Length & 0xFF);
        one[1] = (byte)((f.Length >> 8) & 0xFF);
        one[2] = (byte)((f.Length >> 16) & 0xFF);
        one[3] = (byte)((f.Length >> 24) & 0xFF);
        System.Buffer.BlockCopy(f, 0, one, 4, f.Length);
        s.Write(one, 0, one.Length);
    }

    public static void ServeAsync(System.Net.Sockets.NetworkStream s) {
        System.Threading.Thread t = new System.Threading.Thread(delegate() { Serve(s); });
        t.IsBackground = true;
        t.Start();
    }

    static void Serve(System.Net.Sockets.NetworkStream s) {
        try {
            s.WriteTimeout = 15000;
            // nothing is being shared: answer at once instead of holding the socket open and
            // letting the page keep a picture from five minutes ago
            if (PhoneCast.Conns() <= 0 && PhoneCast.KeyFrame().Length == 0) {
                byte[] none = System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 204 No Content\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n");
                s.Write(none, 0, none.Length);
                s.Flush();
                return;
            }
            byte[] head = System.Text.Encoding.ASCII.GetBytes("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nCache-Control: no-store, no-cache\r\nConnection: close\r\n\r\n");
            s.Write(head, 0, head.Length);
            s.Flush();
            try {
                byte[] sp = PhoneCast.SpsFrame();
                byte[] pp = PhoneCast.PpsFrame();
                byte[] kf = PhoneCast.KeyFrame();
                if (sp != null && sp.Length > 0) { WriteFrame(s, sp); }
                if (pp != null && pp.Length > 0 && !object.ReferenceEquals(pp, sp)) { WriteFrame(s, pp); }
                if (kf != null && kf.Length > 0 && !object.ReferenceEquals(kf, sp) && !object.ReferenceEquals(kf, pp)) { WriteFrame(s, kf); }
                s.Flush();
            } catch { }
            int start = System.Environment.TickCount;
            int lastFrame = start;
            int lastBeat = start;
            while (true) {
                if (System.Environment.TickCount - start > 3600000) { endReason = "hour"; break; }
                byte[] f = null;
                if (!PhoneCast.TryDequeue(out f)) {
                    lock (PhoneCast.Sync) {
                        System.Threading.Monitor.Wait(PhoneCast.Sync, 120);
                    }
                    int nowT = System.Environment.TickCount;
                    // A quiet phone is not a gone phone: a still screen, a pause, a slow
                    // encoder all leave gaps, and ending the response on every two-second gap
                    // is what made the mirror cut out again and again. Twenty seconds is the
                    // point where it is really gone.
                    if (unchecked(nowT - lastFrame) > 20000) { endReason = "no frames 20s"; break; }
                    // a zero-length frame keeps the socket warm and tells the page the
                    // connection is alive while the picture is not changing
                    if (unchecked(nowT - lastBeat) >= 2000) {
                        lastBeat = nowT;
                        try { byte[] hb = new byte[4]; s.Write(hb, 0, 4); s.Flush(); }
                        catch { endReason = "write"; break; }
                    }
                    continue;
                }
                if (f == null || f.Length == 0) { continue; }
                byte[] one = new byte[4 + f.Length];
                one[0] = (byte)(f.Length & 0xFF);
                one[1] = (byte)((f.Length >> 8) & 0xFF);
                one[2] = (byte)((f.Length >> 16) & 0xFF);
                one[3] = (byte)((f.Length >> 24) & 0xFF);
                System.Buffer.BlockCopy(f, 0, one, 4, f.Length);
                s.Write(one, 0, one.Length);
                s.Flush();
                lastFrame = System.Environment.TickCount;
            }
        } catch { if (endReason.Length == 0) { endReason = "write"; } }
        finally {
            endTick = System.Environment.TickCount;
            try { s.Close(); } catch { }
        }
    }

}

public class CtlCast {
    static System.Net.Sockets.TcpListener lsn = null;
    static volatile bool running = false;
    static volatile string code = "";
    static int clients = 0;
    static double lastX = 0.5, lastY = 0.5;
    static System.Net.Sockets.NetworkStream cur = null;
    static readonly object wsync = new object();

    public static int Count() { return clients; }
    public static bool HasClient() { return cur != null; }

    public static bool Send(string line) {
        if (line == null) { return false; }
        line = line.Replace("\r", " ").Replace("\n", " ");
        lock (wsync) {
            System.Net.Sockets.NetworkStream s = cur;
            if (s == null) { return false; }
            try {
                byte[] b = System.Text.Encoding.UTF8.GetBytes(line + "\n");
                s.WriteTimeout = 2000;
                s.Write(b, 0, b.Length);
                s.Flush();
                return true;
            } catch {
                try { s.Close(); } catch { }
                if (cur == s) { cur = null; }
                return false;
            }
        }
    }

    public static void SetCode(string c) { code = (c == null) ? "" : c; }

    // the code changed: the authenticated control socket goes with it
    public static void DropAll() {
        System.Net.Sockets.NetworkStream s;
        lock (wsync) { s = cur; cur = null; }
        if (s != null) { try { s.Close(); } catch { } }
    }

    public static bool Start(int port, string c) {
        if (running) { return true; }
        try {
            lsn = new System.Net.Sockets.TcpListener(System.Net.IPAddress.Any, port);
            lsn.Start();
            SetCode(c);
            running = true;
            System.Threading.Thread t = new System.Threading.Thread(Loop);
            t.IsBackground = true;
            t.Start();
            return true;
        } catch {
            try { if (lsn != null) { lsn.Stop(); } } catch { }
            lsn = null;
            return false;
        }
    }

    static void Loop() {
        while (running) {
            try {
                System.Net.Sockets.TcpClient cl = lsn.AcceptTcpClient();
                System.Threading.Thread th = new System.Threading.Thread(delegate() { Serve(cl); });
                th.IsBackground = true;
                th.Start();
            } catch {
                System.Threading.Thread.Sleep(200);
            }
        }
    }

    static void Serve(System.Net.Sockets.TcpClient cl) {
        clients++;
        System.Net.Sockets.NetworkStream s = null;
        try {
            cl.NoDelay = true;
            s = cl.GetStream();
            s.ReadTimeout = 180000;
            byte[] buf = new byte[16384];
            char[] chars = new char[16384];
            System.Text.Decoder dec = System.Text.Encoding.UTF8.GetDecoder();
            System.Text.StringBuilder sb = new System.Text.StringBuilder();
            bool authed = false;
            while (running) {
                int n;
                try { n = s.Read(buf, 0, buf.Length); } catch { break; }
                if (n <= 0) { break; }
                int cn = dec.GetChars(buf, 0, n, chars, 0);
                if (cn > 0) { sb.Append(chars, 0, cn); }
                if (sb.Length > 131072) { sb.Length = 0; }
                System.Collections.Generic.List<string> batch = new System.Collections.Generic.List<string>();
                while (true) {
                    string all = sb.ToString();
                    int nl = all.IndexOf('\n');
                    if (nl < 0) { break; }
                    batch.Add(all.Substring(0, nl));
                    sb.Remove(0, nl + 1);
                }
                if (batch.Count == 0) {
                    // A client that sends its handshake without a newline used to wait here
                    // for ever: no reply, no error, and from the phone it looks exactly like
                    // "the direct connection does not work". Decide as soon as the bytes we
                    // need are in, and never leave the client hanging.
                    if (!authed && sb.Length >= 5 + Math.Max(1, code.Length)) {
                        string partial = sb.ToString().Trim();
                        if (partial.StartsWith("CTL1 ")) {
                            string given = partial.Substring(5).Trim();
                            if (code.Length > 0 && given == code) {
                                authed = true;
                                lock (wsync) { cur = s; }
                                Reply(s, "OK\n");
                                sb.Length = 0;
                                continue;
                            }
                            Reply(s, "NO\n");
                            break;
                        }
                    }
                    continue;
                }
                if (!authed) {
                    string first = batch[0].Trim();
                    batch.RemoveAt(0);
                    if (code.Length > 0 && first.StartsWith("CTL1 ") && first.Substring(5).Trim() == code) {
                        authed = true;
                        lock (wsync) { cur = s; }
                        Reply(s, "OK\n");
                    } else {
                        Reply(s, "NO\n");
                        break;
                    }
                }
                string pendingM = null;
                for (int i = 0; i < batch.Count; i++) {
                    string ln = batch[i].Trim();
                    if (ln.Length == 0) { continue; }
                    if (ln.Length > 512) { ln = ln.Substring(0, 512); }
                    if (ln[0] == 'm' && (ln.Length == 1 || ln[1] == ' ')) { pendingM = ln; continue; }
                    if (pendingM != null) { Apply(s, pendingM); pendingM = null; }
                    Apply(s, ln);
                }
                if (pendingM != null) { Apply(s, pendingM); }
            }
        } catch { }
        finally {
            clients--;
            lock (wsync) { if (s != null && cur == s) { cur = null; } }
            try { if (s != null) { s.Close(); } } catch { }
            try { cl.Close(); } catch { }
        }
    }

    static void Reply(System.Net.Sockets.NetworkStream s, string t) {
        try {
            byte[] b = System.Text.Encoding.ASCII.GetBytes(t);
            s.Write(b, 0, b.Length);
            s.Flush();
        } catch { }
    }

    static void Apply(System.Net.Sockets.NetworkStream s, string ln) {
        try {
            if (ln == "p") { return; }
            char c = ln[0];
            // the phone's answer to the microphone request: "M ok 1" / "M no <why>"
            if (c == 'M') {
                Srv sv = Srv.I;
                if (sv != null) {
                    sv.MicAck = (ln.Length > 1) ? ln.Substring(1).Trim() : "";
                    sv.MicAckTick = System.Environment.TickCount;
                }
                CtlLog.Now("mic ack: " + ln);
                return;
            }
            // the phone's answer to the sound request: "A ok ..." / "A no <why>"
            if (c == 'A') {
                Srv sv2 = Srv.I;
                if (sv2 != null) {
                    sv2.PhAck = (ln.Length > 1) ? ln.Substring(1).Trim() : "";
                    sv2.PhAckTick = System.Environment.TickCount;
                }
                CtlLog.Now("phone audio ack: " + ln);
                return;
            }
            string rest = "";
            if (ln.Length > 1) { rest = ln.Substring(1).Trim(); }
            // driving the desktop needs the phone to be connected. The rule lives in Gate,
            // so this socket and the HTTP routes can never disagree about it.
            bool drives = (c == 'm' || c == 'b' || c == 'w' || c == 'k' || c == 't' || c == 'c');
            if (drives && !Gate.Open()) {
                string why = " REFUSED gate " + Gate.Why();
                if (c == 'm') { CtlLog.Tick("move", "ctl m " + rest + why); }
                else { CtlLog.Now("ctl " + ln + why); }
                Reply(s, "ERR no_share\n");
                return;
            }
            if (drives) {
                if (c == 'm') { CtlLog.Tick("move", "ctl m " + rest); }
                else { CtlLog.Now("ctl " + ln); }
            }
            if (c == 'm') {
                string[] p = rest.Split(new char[] { ' ' }, System.StringSplitOptions.RemoveEmptyEntries);
                if (p.Length < 2) { return; }
                double fx, fy;
                if (!double.TryParse(p[0], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fx)) { return; }
                if (!double.TryParse(p[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out fy)) { return; }
                if (fx < 0) { fx = 0; }
                if (fx > 1) { fx = 1; }
                if (fy < 0) { fy = 0; }
                if (fy > 1) { fy = 1; }
                lastX = fx; lastY = fy;
                int[] b = CaptureService.SelBounds();
                Input.Move(fx, fy, b[0], b[1], b[2], b[3]);
            } else if (c == 'b') {
                string[] p = rest.Split(new char[] { ' ' }, System.StringSplitOptions.RemoveEmptyEntries);
                string btn = "left";
                string act = "";
                if (p.Length == 1) { act = p[0]; }
                else if (p.Length >= 2) { btn = p[0]; act = p[1]; }
                if (act != "down" && act != "up") { CtlLog.Now("ctl b " + rest + " ERR button"); Reply(s, "ERR button\n"); return; }
                string nb = Input.NormButton(btn);
                if (nb == null) { CtlLog.Now("ctl b " + rest + " ERR button " + btn); Reply(s, "ERR button " + btn + "\n"); return; }
                int[] b = CaptureService.SelBounds();
                Input.Button(lastX, lastY, b[0], b[1], b[2], b[3], nb, act == "down");
            } else if (c == 'w') {
                int k;
                if (!int.TryParse(rest, System.Globalization.NumberStyles.Integer, System.Globalization.CultureInfo.InvariantCulture, out k)) { return; }
                if (k > 50) { k = 50; }
                if (k < -50) { k = -50; }
                Input.Wheel(k);
            } else if (c == 'k') {
                if (rest.Length > 0) { Input.Key(rest); }
            } else if (c == 't') {
                if (rest.Length > 0) { Input.TypeText(rest); }
            } else if (c == 'c') {
                if (rest.Length > 0) {
                    string txt = ClipWatch.Unescape(rest);
                    ClipWatch.Note(txt);
                    Clip.SetText(txt);
                }
            } else if (c == 'v') {
                string sub = rest.ToLowerInvariant();
                if (sub != "up" && sub != "down" && sub != "mute") { CtlLog.Now("ctl v " + rest + " ERR volume"); Reply(s, "ERR volume " + sub + "\n"); return; }
                string v = Input.Volume(sub);
                Reply(s, "V {" + v + "}\n");
            } else if (c == 'G') {
                // the same function the HTTP route uses, so the two can never disagree
                string sub = rest.ToLowerInvariant();
                string act = null;
                if (sub == "k" || sub == "lock") { act = "lock"; }
                else if (sub == "r" || sub == "restart") { act = "restart"; }
                else if (sub == "o" || sub == "off" || sub == "shutdown") { act = "shutdown"; }
                if (act == null) {
                    CtlLog.Now("ctl G " + rest + " ERR power");
                    Reply(s, "ERR power " + sub + "\n");
                    return;
                }
                string res = "fail:exec";
                try { res = Power.Run(act, 1200); } catch { }
                CtlLog.Now("ctl G " + act + " -> " + res);
                Reply(s, "P " + res + "\n");
            } else {
                // an unknown verb used to fall through and vanish. That silence is why we
                // spent an hour tonight unable to tell whether his buttons reached us.
                CtlLog.Now("ctl " + ln + " ERR unknown");
                Reply(s, "ERR unknown " + c + "\n");
            }
        } catch { }
    }
}

// The beacon is how the phone finds this PC without being told an address: one small UDP
// packet a second, on every network the PC is on, carrying the address that is valid on
// that network and the code that is needed to connect.
public class Beacon {
    static volatile bool running = false;
    static string nm = "";
    static string code = "";
    static string ip = "";
    static int port = 8734;
    static int httpPort = 8731;
    public static int sent = 0;
    public static string lastError = "";
    static int lastLogTick = 0;

    public static bool Up() { return running; }

    public static void SetCode(string c) { code = (c == null) ? "" : c; }

    // the address can change under a running program (sleep, DHCP, a different WiFi).
    // The packet no longer depends on it: it is rebuilt from the live interfaces every
    // tick. Kept so the rest of the program can still say what it thinks the address is.
    public static void SetIp(string v) { if (v != null) { ip = v.Trim(); } }

    public static bool Start(int p, string name, int hp) {
        try {
            port = p;
            nm = (name == null) ? "" : name;
            httpPort = hp;
            running = true;
            System.Threading.Thread t = new System.Threading.Thread(Loop);
            t.IsBackground = true;
            t.Start();
            return true;
        } catch { return false; }
    }

    public static void Stop() { running = false; }

    static string Esc(string v) {
        if (v == null) { return ""; }
        return v.Replace("\\", "/").Replace("\"", "'");
    }

    // the code can be rotated while the program runs, and the packet has to carry the new
    // one on its next tick: a phone that hears the old code cannot connect
    static string CodeNow() {
        string c = code;
        try { if (Srv.I != null && Srv.I.Token != null && Srv.I.Token.Length > 0) { c = Srv.I.Token; } } catch { }
        return c;
    }

    static string Payload(string oneIp) {
        return "{\"app\":\"ScreenLink\",\"name\":\"" + Esc(nm) + "\",\"ip\":\"" + Esc(oneIp) +
               "\",\"port\":" + httpPort + ",\"code\":\"" + Esc(CodeNow()) + "\"}";
    }

    // every IPv4 address the PC has, with the broadcast address that belongs to it: a
    // phone on the wifi needs the wifi one, and a phone on the ethernet needs that one
    public static System.Collections.Generic.List<string[]> Nets() {
        System.Collections.Generic.List<string[]> list = new System.Collections.Generic.List<string[]>();
        try {
            foreach (System.Net.NetworkInformation.NetworkInterface ni in System.Net.NetworkInformation.NetworkInterface.GetAllNetworkInterfaces()) {
                try {
                    if (ni.OperationalStatus != System.Net.NetworkInformation.OperationalStatus.Up) { continue; }
                    if (ni.NetworkInterfaceType == System.Net.NetworkInformation.NetworkInterfaceType.Loopback) { continue; }
                    System.Net.NetworkInformation.IPInterfaceProperties pr = ni.GetIPProperties();
                    foreach (System.Net.NetworkInformation.UnicastIPAddressInformation ua in pr.UnicastAddresses) {
                        if (ua.Address.AddressFamily != System.Net.Sockets.AddressFamily.InterNetwork) { continue; }
                        string a = ua.Address.ToString();
                        if (a.StartsWith("169.254.")) { continue; }
                        string bc = "";
                        try {
                            byte[] ab = ua.Address.GetAddressBytes();
                            byte[] mb = ua.IPv4Mask.GetAddressBytes();
                            if (mb.Length == 4) {
                                byte[] b = new byte[4];
                                for (int i = 0; i < 4; i++) { b[i] = (byte)(ab[i] | (~mb[i] & 0xFF)); }
                                bc = new System.Net.IPAddress(b).ToString();
                            }
                        } catch { }
                        if (bc.Length == 0) { bc = "255.255.255.255"; }
                        list.Add(new string[] { a, bc });
                    }
                } catch { }
            }
        } catch { }
        return list;
    }

    static void Loop() {
        while (running) {
            string err = "";
            string where = "";
            try {
                System.Collections.Generic.List<string[]> nets = Nets();
                for (int i = 0; i < nets.Count; i++) {
                    string oneIp = nets[i][0];
                    string bc = nets[i][1];
                    byte[] b = System.Text.Encoding.UTF8.GetBytes(Payload(oneIp));
                    System.Net.Sockets.UdpClient u = null;
                    try {
                        u = new System.Net.Sockets.UdpClient(new System.Net.IPEndPoint(System.Net.IPAddress.Parse(oneIp), 0));
                        u.EnableBroadcast = true;
                        u.Send(b, b.Length, new System.Net.IPEndPoint(System.Net.IPAddress.Parse(bc), port));
                        sent++;
                        if (where.Length == 0) { where = oneIp + " -> " + bc; }
                    } catch (System.Exception ex) {
                        err = oneIp + ": " + ex.Message;
                    } finally {
                        if (u != null) { try { u.Close(); } catch { } }
                    }
                }
                // the plain global broadcast too: some networks drop the directed one and
                // some drop this one, so both go out
                try {
                    byte[] b2 = System.Text.Encoding.UTF8.GetBytes(Payload(nets.Count > 0 ? nets[0][0] : ""));
                    System.Net.Sockets.UdpClient u2 = new System.Net.Sockets.UdpClient();
                    try {
                        u2.EnableBroadcast = true;
                        u2.Send(b2, b2.Length, new System.Net.IPEndPoint(System.Net.IPAddress.Broadcast, port));
                        sent++;
                        if (where.Length == 0) { where = "255.255.255.255"; }
                    } finally { try { u2.Close(); } catch { } }
                } catch (System.Exception ex) {
                    if (err.Length == 0) { err = "global: " + ex.Message; }
                }
                lastError = err;
                // one line every 30 s: if a firewall eats these, this is the only place it shows
                int now = System.Environment.TickCount;
                if (lastLogTick == 0 || unchecked(now - lastLogTick) >= 30000) {
                    lastLogTick = now;
                    CtlLog.Now("beacon -> " + (where.Length > 0 ? where : "no interface") + " port " + port +
                               " sent=" + sent + (err.Length > 0 ? (" err=" + err) : ""));
                }
            } catch { }
            System.Threading.Thread.Sleep(1000);
        }
    }
}

}
