# ScreenLink - shows this PC's screen on a phone on the same WiFi. No installs needed.
$ErrorActionPreference = 'Continue'
$Port = 8731
$script:TestMode = [bool]$env:SCREENLINK_TEST
try { $Host.UI.RawUI.WindowTitle = 'ScreenLink 2.9.51' } catch { }

if (-not $script:TestMode) {
  Add-Type -AssemblyName System.Drawing
  Add-Type -AssemblyName System.Windows.Forms
  $cs = @'
using System;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

public class FrameStore {
    static byte[] latest = new byte[0];
    static long seq = 0;
    public static readonly object Sync = new object();

    public static void Publish(byte[] b) {
        lock (Sync) {
            latest = b;
            seq++;
            System.Threading.Monitor.PulseAll(Sync);
        }
    }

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

// The age of the newest frame pushed on the stream.
//
// It is NOT the age of the last frame that changed. The encoder deliberately does
// not re-encode a picture that has not changed, so a still desktop would otherwise
// read as stale while the stream is perfectly healthy. Every push calls Published(),
// including the keepalive re-push of an unchanged picture that the encoder makes
// every 5 s, so the age follows the stream and not the screen.
//
// What that means for a threshold: while the pipeline is alive the age stays under
// about 5.2 s (5 s keepalive plus encode time), so 7000 ms is the first value that
// can honestly be called stale. Below that it measures the keepalive, not the stream.
public static class CapClock {
    static int pubTick = 0;
    static long pubUtc = 0;

    public static void Published() {
        pubUtc = System.DateTime.UtcNow.Ticks;
        pubTick = System.Environment.TickCount;
    }

    public static void Reset() { pubUtc = 0; pubTick = 0; }

    // a frame went out to a viewer, on whatever path served it
    static int servedTick = 0;
    static bool servedEver = false;
    public static void Served() { servedTick = System.Environment.TickCount; servedEver = true; }
    public static long SinceServedMs() {
        if (!servedEver) { return -1; }
        return unchecked(System.Environment.TickCount - servedTick);
    }

    public static long AgeMs() {
        if (pubUtc == 0) { return -1; }
        return unchecked(System.Environment.TickCount - pubTick);
    }

    public static string Iso() {
        if (pubUtc == 0) { return ""; }
        return new System.DateTime(pubUtc, System.DateTimeKind.Utc).ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'");
    }

    public static string Fields() {
        long age = AgeMs();
        if (age < 0) { return "\"frameAt\":\"\",\"frameAgeMs\":-1"; }
        return "\"frameAt\":\"" + Iso() + "\",\"frameAgeMs\":" + age;
    }
}

public class SessionLock {
    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    static extern bool LockWorkStation();
    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    static extern System.IntPtr OpenInputDesktop(uint dwFlags, bool fInherit, uint dwDesiredAccess);
    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    static extern bool CloseDesktop(System.IntPtr h);

    const uint DESKTOP_SWITCHDESKTOP = 0x0100;
    static volatile bool locked = false;
    static volatile bool down = false;
    static volatile string downWhat = "";
    static long lockAt = 0;
    static volatile string info = "";
    static System.Threading.Thread watch = null;

    public static bool Locked() { return locked; }
    public static bool Stop() { return locked || down; }

    static long NowMs() {
        return (long)(System.DateTime.UtcNow - new System.DateTime(1970, 1, 1, 0, 0, 0, System.DateTimeKind.Utc)).TotalMilliseconds;
    }

    public static string Fields() {
        string v = locked ? "true" : "false";
        string i = (info == null) ? "" : info.Replace("\"", "'");
        string d = (downWhat == null) ? "" : downWhat;
        return "\"lock\":" + v + ",\"lockAt\":" + lockAt + ",\"lockInfo\":\"" + i + "\",\"power\":\"" + d + "\"";
    }

    // stop the frame pipeline first, then lock: no frame of the login screen ever leaves the PC
    public static bool Do() {
        if (locked) { return true; }
        info = "locking";
        locked = true;
        lockAt = NowMs();
        try { FrameStore.Clear(); } catch { }
        try { CapClock.Reset(); } catch { }
        try { PhoneCast.Clear(); } catch { }
        bool ok = false;
        try { ok = LockWorkStation(); }
        catch (System.Exception ex) { info = "call: " + ex.GetType().Name; }
        if (!ok) {
            if (info == "locking") { info = "lock refused"; }
            locked = false;
            lockAt = 0;
            try { FrameStore.Clear(); } catch { }
        try { CapClock.Reset(); } catch { }
            return false;
        }
        info = "locked";
        StartWatch();
        return true;
    }

    // frames are stopped before the machine goes down, so the phone never keeps a frozen picture
    public static bool Restart() { return Down("restart", "/r"); }
    public static bool Shutdown() { return Down("shutdown", "/s"); }

    static bool Down(string what, string flag) {
        string r = DownNow(what, flag, 1200);
        return r == "ok" || r == "ok:pending";
    }

    // The one place a shutdown or a restart is started. shutdown.exe enables the shutdown
    // privilege itself and a normal user is allowed to shut down a workstation, so this
    // needs no elevation and no UAC prompt. ExitWindowsEx used to be called here without
    // enabling SE_SHUTDOWN_NAME, which is why every shutdown was refused with 1314.
    public static string DownNow(string what, string flag, int waitMs) {
        if (down) { return "ok"; }
        down = true;
        downWhat = what;
        info = what;
        try { FrameStore.Clear(); } catch { }
        try { CapClock.Reset(); } catch { }
        try { PhoneCast.Clear(); } catch { }
        try {
            string exe = System.IO.Path.Combine(System.Environment.SystemDirectory, "shutdown.exe");
            System.Diagnostics.ProcessStartInfo psi = new System.Diagnostics.ProcessStartInfo(exe, flag + " /t 0 /f");
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            System.Diagnostics.Process p = System.Diagnostics.Process.Start(psi);
            if (p == null) {
                info = what + " could not start";
                down = false; downWhat = "";
                return "fail:exec code=-1";
            }
            // it reports its own refusal: a non-zero exit code is a failure, never an ok
            if (!p.WaitForExit(waitMs)) { return "ok:pending"; }
            int code = p.ExitCode;
            if (code == 0) { return "ok"; }
            info = what + " refused: " + code;
            down = false; downWhat = "";
            return "fail:exec code=" + code;
        } catch (System.Exception ex) {
            info = what + " failed: " + ex.GetType().Name;
            down = false; downWhat = "";
            return "fail:exec " + ex.GetType().Name;
        }
    }

    static void StartWatch() {
        if (watch != null) { return; }
        watch = new System.Threading.Thread(WatchLoop);
        watch.IsBackground = true;
        watch.Start();
    }

    // the input desktop is only reachable while the session is unlocked
    static void WatchLoop() {
        int bad = 0;
        System.Threading.Thread.Sleep(2000);
        while (locked) {
            bool desk = false;
            bool threw = false;
            try {
                System.IntPtr h = OpenInputDesktop(0, false, DESKTOP_SWITCHDESKTOP);
                if (h != System.IntPtr.Zero) {
                    desk = true;
                    try { CloseDesktop(h); } catch { }
                }
            } catch { threw = true; }
            if (threw) {
                bad++;
                if (bad >= 40) { info = "unlock watch failed"; locked = false; break; }
            } else {
                bad = 0;
                if (desk) { locked = false; info = "unlocked"; break; }
            }
            System.Threading.Thread.Sleep(1500);
        }
        if (!locked) {
            try { FrameStore.Clear(); } catch { }
        try { CapClock.Reset(); } catch { }
            try { PhoneCast.Clear(); } catch { }
        }
        watch = null;
    }
}

public class Streamer {
    static int active = 0;
    public static int Active() { return active; }
    public static int FramesSent() { return txCount; }
    public static int Behind() { return txBehind; }

    // What the writer is doing, so the queue can be seen instead of guessed at:
    // txMs     how long the last frame took to hand to the socket (0 means it never blocked)
    // txMax    the worst of the last 30 frames
    // txBehind frames published while the last write was in flight. This is the number that
    //          climbs when the link cannot keep up, and it is the queue depth that matters
    // txKbps   what the stream is actually putting on the wire
    static volatile int txMs = 0;
    static volatile int txMaxMs = 0;
    static volatile int txBehind = 0;
    static volatile int txKbps = 0;
    static long txBytes = 0;
    static int txWin = 0;
    static int txCount = 0;
    static volatile bool txWriting = false;
    static int txStartTick = 0;
    // latMs  capture -> the frame is on the socket: the whole path, not just the write
    static volatile int latMs = 0;
    static volatile int latMax = 0;
    static volatile int latAvg = 0;
    static long latSum = 0;
    static int latN = 0;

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
            txMs = 0;
            txBehind = 0;
            txKbps = 0;
            if (left <= 0) {
                try { FrameStore.Clear(); } catch { }
        try { CapClock.Reset(); } catch { }
                try { CaptureService.Invalidate(); } catch { }
            }
            try { s.Close(); } catch { }
        }
    }
}

// one log file for control, gate and audio lines. Written from background threads, so it
// takes no runspace: a plain append with a timestamp.
public static class CtlLogC {
    public static string Path = "";
    static readonly object s = new object();
    public static void Write(string m) {
        string p = Path;
        if (p == null || p.Length == 0) { return; }
        try { lock (s) { System.IO.File.AppendAllText(p, System.DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + m + "\r\n"); } } catch { }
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
            // the header carries the format the capture is really running at: a header that
            // disagrees with the bytes is a phone that plays noise, or nothing at all
            int rate = 48000, ch = 2;
            try { rate = AudioTap.Rate(); ch = AudioTap.Channels(); } catch { }
            if (rate <= 0) { rate = 48000; }
            if (ch <= 0) { ch = 2; }
            string dev = "";
            try { dev = AudioTap.DeviceName(); } catch { }
            CtlLogC.Write("audio client up: rate=" + rate + " ch=" + ch + " bits=" + AudioTap.Bits() + " device=" + dev);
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
                    long p2 = AudioTap.Pkts();
                    long b2 = AudioTap.Bytes();
                    CtlLogC.Write("audio pkts +" + (p2 - logPkts) + " bytes +" + (b2 - logBytes) +
                                  " sent +" + sent + " age=" + AudioTap.PktAgeMs() + "ms on=" +
                                  (AudioTap.On() ? 1 : 0) + " run=" + (AudioTap.Running() ? 1 : 0) +
                                  " stall=" + (AudioTap.Stalled() ? 1 : 0) +
                                  " device=" + dev + " err=" + AudioTap.Error());
                    logPkts = p2; logBytes = b2; sent = 0; logTick = now;
                }
            }
        } catch { }
        finally {
            AudioTap.ClientDown();
            CtlLogC.Write("audio client down");
            try { s.Close(); } catch { }
        }
    }
}

// The system volume, read and changed through the audio endpoint so the answer is a fact
// and not a hope. Used by the volume buttons; falls back to the media keys if the
// interface will not activate on the machine.
public class Vol {
    [System.Runtime.InteropServices.DllImport("ole32.dll")]
    static extern int CoInitializeEx(System.IntPtr pvReserved, int dwCoInit);

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    class MMDeviceEnumeratorCo { }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator {
        int EnumAudioEndpoints(int dataFlow, int stateMask, out System.IntPtr devices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
        int GetDevice([System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPWStr)] string id, out IMMDevice device);
        int RegisterEndpointNotificationCallback(System.IntPtr client);
        int UnregisterEndpointNotificationCallback(System.IntPtr client);
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("D666063F-1587-4E43-81F1-B948E807363F"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice {
        int Activate(ref System.Guid iid, int clsCtx, System.IntPtr activationParams, [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.IUnknown)] out object iface);
        int OpenPropertyStore(int access, out System.IntPtr props);
        int GetId([System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPWStr)] out string id);
        int GetState(out int state);
    }

    // the vtable order here is load bearing: every method must be declared, in order
    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume {
        int RegisterControlChangeNotify(System.IntPtr notify);
        int UnregisterControlChangeNotify(System.IntPtr notify);
        int GetChannelCount(out uint count);
        int SetMasterVolumeLevel(float level, ref System.Guid ctx);
        int SetMasterVolumeLevelScalar(float level, ref System.Guid ctx);
        int GetMasterVolumeLevel(out float level);
        int GetMasterVolumeLevelScalar(out float level);
        int SetChannelVolumeLevel(uint ch, float level, ref System.Guid ctx);
        int SetChannelVolumeLevelScalar(uint ch, float level, ref System.Guid ctx);
        int GetChannelVolumeLevel(uint ch, out float level);
        int GetChannelVolumeLevelScalar(uint ch, out float level);
        int SetMute(bool mute, ref System.Guid ctx);
        int GetMute(out bool mute);
        int GetVolumeStepInfo(out uint step, out uint stepCount);
        int VolumeStepUp(ref System.Guid ctx);
        int VolumeStepDown(ref System.Guid ctx);
        int QueryHardwareSupport(out uint mask);
        int GetVolumeRange(out float min, out float max, out float step);
    }

    static IMMDevice OpenDev() {
        try { CoInitializeEx(System.IntPtr.Zero, 0); } catch { }
        IMMDeviceEnumerator en = (IMMDeviceEnumerator)(new MMDeviceEnumeratorCo());
        IMMDevice dev;
        if (en.GetDefaultAudioEndpoint(0, 0, out dev) != 0 || dev == null) { return null; }
        return dev;
    }

    static IAudioEndpointVolume Open() {
        try {
            IMMDevice dev = OpenDev();
            if (dev == null) { return null; }
            System.Guid iid = new System.Guid("5CDF2C82-841E-4546-9722-0CF74078229A");
            object o;
            if (dev.Activate(ref iid, 1, System.IntPtr.Zero, out o) != 0 || o == null) { return null; }
            return (IAudioEndpointVolume)o;
        } catch { return null; }
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct PROPERTYKEY { public System.Guid fmtid; public int pid; }
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Explicit)]
    struct PROPVARIANT {
        [System.Runtime.InteropServices.FieldOffset(0)] public short vt;
        [System.Runtime.InteropServices.FieldOffset(8)] public System.IntPtr p;
    }
    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IPropertyStore {
        int GetCount(out uint c);
        int GetAt(uint i, ref PROPERTYKEY k);
        int GetValue(ref PROPERTYKEY k, out PROPVARIANT v);
        int SetValue(ref PROPERTYKEY k, ref PROPVARIANT v);
        int Commit();
    }

    public static string Name() {
        try {
            IMMDevice dev = OpenDev();
            if (dev == null) { return ""; }
            string id = "";
            try { dev.GetId(out id); } catch { }
            try {
                System.IntPtr ps;
                if (dev.OpenPropertyStore(0, out ps) == 0 && ps != System.IntPtr.Zero) {
                    IPropertyStore st = (IPropertyStore)System.Runtime.InteropServices.Marshal.GetObjectForIUnknown(ps);
                    PROPERTYKEY k = new PROPERTYKEY();
                    k.fmtid = new System.Guid("A45C254E-DF1C-4EFD-8020-67D146A850E0");
                    k.pid = 14;
                    PROPVARIANT v;
                    if (st.GetValue(ref k, out v) == 0 && v.vt == 31 && v.p != System.IntPtr.Zero) {
                        string nm = System.Runtime.InteropServices.Marshal.PtrToStringUni(v.p);
                        if (nm != null && nm.Length > 0) { return nm; }
                    }
                }
            } catch { }
            return id;
        } catch { return ""; }
    }

    public static bool SetPct(int pct) {
        try {
            IAudioEndpointVolume v = Open();
            if (v == null) { return false; }
            if (pct < 0) { pct = 0; }
            if (pct > 100) { pct = 100; }
            System.Guid ctx = System.Guid.Empty;
            return v.SetMasterVolumeLevelScalar(pct / 100f, ref ctx) == 0;
        } catch { return false; }
    }

    static int lastPct = -1;
    static bool lastMute = false;
    public static int LastPct() { return lastPct; }
    public static bool LastMute() { return lastMute; }

    public static bool Read(out int pct, out bool mute) {
        pct = -1;
        mute = false;
        try {
            IAudioEndpointVolume v = Open();
            if (v == null) { return false; }
            float sc;
            if (v.GetMasterVolumeLevelScalar(out sc) != 0) { return false; }
            bool m;
            v.GetMute(out m);
            if (sc < 0) { sc = 0; }
            if (sc > 1) { sc = 1; }
            pct = (int)System.Math.Round(sc * 100);
            mute = m;
            lastPct = pct;
            lastMute = m;
            return true;
        } catch { return false; }
    }

    public static string Step(string action) {
        try {
            IAudioEndpointVolume v = Open();
            if (v == null) { return "unavailable"; }
            System.Guid ctx = System.Guid.Empty;
            int hr = 0;
            if (action == "mute") {
                bool m;
                v.GetMute(out m);
                hr = v.SetMute(!m, ref ctx);
            } else if (action == "up") {
                hr = v.VolumeStepUp(ref ctx);
            } else if (action == "down") {
                hr = v.VolumeStepDown(ref ctx);
            } else {
                return "unavailable";
            }
            if (hr != 0) { return "refused 0x" + hr.ToString("x8"); }
            return "ok";
        } catch { return "unavailable"; }
    }
}

public class Input {
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public System.IntPtr dwExtraInfo; }
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public System.IntPtr dwExtraInfo; }
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Explicit)]
    struct INPUTUNION {
        [System.Runtime.InteropServices.FieldOffset(0)] public MOUSEINPUT mi;
        [System.Runtime.InteropServices.FieldOffset(0)] public KEYBDINPUT ki;
    }
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct INPUT { public uint type; public INPUTUNION u; }

    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    static extern uint SendInput(uint n, INPUT[] inputs, int size);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern int GetSystemMetrics(int i);
    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)] static extern bool LockWorkStation();

    const uint MOVE = 0x0001, LEFTDOWN = 0x0002, LEFTUP = 0x0004, RIGHTDOWN = 0x0008, RIGHTUP = 0x0010, MIDDLEDOWN = 0x0020, MIDDLEUP = 0x0040, WHEEL = 0x0800;
    const uint ABSOLUTE = 0x8000, VIRTUALDESK = 0x4000;
    const uint KEYUP = 0x0002, UNICODE = 0x0004;

    static int VX() { return GetSystemMetrics(76); }
    static int VY() { return GetSystemMetrics(77); }
    static int VW() { return GetSystemMetrics(78); }
    static int VH() { return GetSystemMetrics(79); }

    static INPUT Mouse(uint flags, int dx, int dy, uint data) {
        INPUT inp = new INPUT();
        inp.type = 0;
        inp.u.mi.dx = dx; inp.u.mi.dy = dy; inp.u.mi.mouseData = data;
        inp.u.mi.dwFlags = flags; inp.u.mi.time = 0; inp.u.mi.dwExtraInfo = System.IntPtr.Zero;
        return inp;
    }

    static void Send(INPUT inp) {
        INPUT[] arr = new INPUT[1];
        arr[0] = inp;
        SendInput(1, arr, System.Runtime.InteropServices.Marshal.SizeOf(typeof(INPUT)));
    }

    // fractions of the selected monitor, 0..1
    static int[] Abs(double fx, double fy, double monX, double monY, double monW, double monH) {
        if (fx < 0) { fx = 0; } if (fx > 1) { fx = 1; }
        if (fy < 0) { fy = 0; } if (fy > 1) { fy = 1; }
        double px = monX + fx * monW;
        double py = monY + fy * monH;
        int vw = VW(); if (vw <= 0) { vw = 1920; }
        int vh = VH(); if (vh <= 0) { vh = 1080; }
        int ax = (int)System.Math.Round((px - VX()) * 65535.0 / vw);
        int ay = (int)System.Math.Round((py - VY()) * 65535.0 / vh);
        if (ax < 0) { ax = 0; } if (ax > 65535) { ax = 65535; }
        if (ay < 0) { ay = 0; } if (ay > 65535) { ay = 65535; }
        return new int[] { ax, ay };
    }

    public static void Move(double fx, double fy, double mx, double my, double mw, double mh) {
        int[] a = Abs(fx, fy, mx, my, mw, mh);
        Send(Mouse(MOVE | ABSOLUTE | VIRTUALDESK, a[0], a[1], 0));
    }

    public static string NormButton(string raw) {
        if (raw == null) { return null; }
        string v = raw.Trim().ToLowerInvariant();
        if (v.Length == 0) { return null; }
        if (v == "right" || v == "r" || v == "2" || v == "0x8" || v == "0x0008" ||
            v == "mouseeventf_rightdown" || v == "mouseeventf_rightup") { return "right"; }
        if (v == "left" || v == "l" || v == "1" || v == "0x2" || v == "0x0002" ||
            v == "mouseeventf_leftdown" || v == "mouseeventf_leftup") { return "left"; }
        if (v == "middle" || v == "m" || v == "3" || v == "0x4" || v == "0x0004" ||
            v == "0x20" || v == "0x0020" || v == "mouseeventf_middledown" || v == "mouseeventf_middleup") { return "middle"; }
        return null;
    }

    public static bool Button(double fx, double fy, double mx, double my, double mw, double mh, string btn, bool down) {
        string b = NormButton(btn);
        if (b == null) { return false; }
        Move(fx, fy, mx, my, mw, mh);
        uint f;
        if (b == "right") { f = down ? RIGHTDOWN : RIGHTUP; }
        else if (b == "middle") { f = down ? MIDDLEDOWN : MIDDLEUP; }
        else { f = down ? LEFTDOWN : LEFTUP; }
        Send(Mouse(f, 0, 0, 0));
        return true;
    }

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    public struct POINT { public int X; public int Y; }

    public static bool ClickHere(string btn) {
        string b = NormButton(btn);
        if (b == null) { return false; }
        uint f1, f2;
        if (b == "right") { f1 = RIGHTDOWN; f2 = RIGHTUP; }
        else if (b == "middle") { f1 = MIDDLEDOWN; f2 = MIDDLEUP; }
        else { f1 = LEFTDOWN; f2 = LEFTUP; }
        Send(Mouse(f1, 0, 0, 0));
        System.Threading.Thread.Sleep(40);
        Send(Mouse(f2, 0, 0, 0));
        return true;
    }

    public static bool ButtonHere(string btn, bool down) {
        string b = NormButton(btn);
        if (b == null) { return false; }
        uint f;
        if (b == "right") { f = down ? RIGHTDOWN : RIGHTUP; }
        else if (b == "middle") { f = down ? MIDDLEDOWN : MIDDLEUP; }
        else { f = down ? LEFTDOWN : LEFTUP; }
        Send(Mouse(f, 0, 0, 0));
        return true;
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool GetCursorPos(out POINT p);

    public static bool SwapButtons() {
        try { return GetSystemMetrics(23) != 0; } catch { return false; }
    }

    public static string CursorAt() {
        try {
            POINT p;
            if (GetCursorPos(out p)) { return "\"atx\":" + p.X + ",\"aty\":" + p.Y; }
        } catch { }
        return "";
    }

    static uint SendArr(INPUT[] arr) {
        return SendInput((uint)arr.Length, arr, System.Runtime.InteropServices.Marshal.SizeOf(typeof(INPUT)));
    }
    static uint DownFlag(string b) { return b == "right" ? RIGHTDOWN : (b == "middle" ? MIDDLEDOWN : LEFTDOWN); }
    static uint UpFlag(string b) { return b == "right" ? RIGHTUP : (b == "middle" ? MIDDLEUP : LEFTUP); }

    public static string ClickAt(double fx, double fy, int mx, int my, int mw, int mh, string btn) {
        string b = NormButton(btn);
        if (b == null) { return "fail:button"; }
        int[] a = Abs(fx, fy, mx, my, mw, mh);
        INPUT[] two = new INPUT[2];
        two[0] = Mouse(MOVE | ABSOLUTE | VIRTUALDESK, a[0], a[1], 0);
        two[1] = Mouse(DownFlag(b), 0, 0, 0);
        uint n1 = SendArr(two);
        int e1 = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        System.Threading.Thread.Sleep(40);
        INPUT[] one = new INPUT[1];
        one[0] = Mouse(UpFlag(b), 0, 0, 0);
        uint n2 = SendArr(one);
        int e2 = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        if (n1 != 2 || n2 != 1) { return "fail:" + e1 + "/" + e2 + ":" + n1 + "/" + n2; }
        return "ok";
    }

    public static string ButtonAt(double fx, double fy, int mx, int my, int mw, int mh, string btn, bool down) {
        string b = NormButton(btn);
        if (b == null) { return "fail:button"; }
        int[] a = Abs(fx, fy, mx, my, mw, mh);
        INPUT[] two = new INPUT[2];
        two[0] = Mouse(MOVE | ABSOLUTE | VIRTUALDESK, a[0], a[1], 0);
        two[1] = Mouse(down ? DownFlag(b) : UpFlag(b), 0, 0, 0);
        uint n = SendArr(two);
        int e = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        if (n != 2) { return "fail:" + e + ":" + n; }
        return "ok";
    }

    public static string ClickHereAt(string btn) {
        string b = NormButton(btn);
        if (b == null) { return "fail:button"; }
        INPUT[] one = new INPUT[1];
        one[0] = Mouse(DownFlag(b), 0, 0, 0);
        uint n1 = SendArr(one);
        int e1 = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        System.Threading.Thread.Sleep(40);
        INPUT[] two = new INPUT[1];
        two[0] = Mouse(UpFlag(b), 0, 0, 0);
        uint n2 = SendArr(two);
        int e2 = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        if (n1 != 1 || n2 != 1) { return "fail:" + e1 + "/" + e2 + ":" + n1 + "/" + n2; }
        return "ok";
    }

    public static string ButtonHereAt(string btn, bool down) {
        string b = NormButton(btn);
        if (b == null) { return "fail:button"; }
        INPUT[] one = new INPUT[1];
        one[0] = Mouse(down ? DownFlag(b) : UpFlag(b), 0, 0, 0);
        uint n = SendArr(one);
        int e = System.Runtime.InteropServices.Marshal.GetLastWin32Error();
        if (n != 1) { return "fail:" + e + ":" + n; }
        return "ok";
    }

    public static bool Click(double fx, double fy, double mx, double my, double mw, double mh, string btn) {
        if (NormButton(btn) == null) { return false; }
        Button(fx, fy, mx, my, mw, mh, btn, true);
        System.Threading.Thread.Sleep(40);
        Button(fx, fy, mx, my, mw, mh, btn, false);
        return true;
    }

    public static void Wheel(int delta) {
        Send(Mouse(WHEEL, 0, 0, (uint)(delta * 120)));
    }

    static INPUT KeyInput(ushort vk, bool up) {
        INPUT inp = new INPUT();
        inp.type = 1;
        inp.u.ki.wVk = vk;
        inp.u.ki.wScan = 0;
        inp.u.ki.dwFlags = up ? KEYUP : 0;
        inp.u.ki.time = 0;
        inp.u.ki.dwExtraInfo = System.IntPtr.Zero;
        return inp;
    }

    // Types the text and returns how many characters Windows actually accepted. A window
    // that refuses input (elevated, or a UAC prompt, or a locked desktop) makes SendInput
    // return zero, and that used to look exactly like success.
    //
    // Sent in batches of 100 characters as one call per batch instead of two calls and a
    // 2 ms sleep per character, so 4000 characters take well under a second instead of
    // eight. 4000 is the ceiling; the caller refuses longer text rather than silently
    // typing the first part of it.
    public const int TypeMax = 4000;

    // Typing goes to whatever window has keyboard focus on the active desktop. Nothing
    // here queries or sets that: stealing focus from what he is doing would be a worse
    // bug than a lost keystroke. This only reports the title so the caller can say where
    // the text went instead of guessing.
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern System.IntPtr GetForegroundWindow();
    [System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Unicode)]
    static extern int GetWindowText(System.IntPtr h, System.Text.StringBuilder s, int n);

    public static string ForegroundTitle() {
        try {
            System.IntPtr h = GetForegroundWindow();
            if (h == System.IntPtr.Zero) { return ""; }
            System.Text.StringBuilder sb = new System.Text.StringBuilder(256);
            GetWindowText(h, sb, 256);
            string t = sb.ToString();
            if (t == null) { return ""; }
            t = t.Replace("\"", "'").Replace("\\", "/").Trim();
            if (t.Length > 80) { t = t.Substring(0, 80); }
            return t;
        } catch { return ""; }
    }

    public static int TypeText(string text) {
        if (text == null || text.Length == 0) { return 0; }
        if (text.Length > TypeMax) { text = text.Substring(0, TypeMax); }
        int done = 0;
        const int batch = 100;
        for (int off = 0; off < text.Length; off += batch) {
            int n = System.Math.Min(batch, text.Length - off);
            INPUT[] arr = new INPUT[n * 2];
            for (int i = 0; i < n; i++) {
                char c = text[off + i];
                INPUT down = new INPUT();
                down.type = 1;
                down.u.ki.wVk = 0;
                down.u.ki.wScan = c;
                down.u.ki.dwFlags = UNICODE;
                arr[i * 2] = down;
                INPUT up = new INPUT();
                up.type = 1;
                up.u.ki.wVk = 0;
                up.u.ki.wScan = c;
                up.u.ki.dwFlags = UNICODE | KEYUP;
                arr[i * 2 + 1] = up;
            }
            uint sent = 0;
            try { sent = SendInput((uint)arr.Length, arr, System.Runtime.InteropServices.Marshal.SizeOf(typeof(INPUT))); }
            catch { sent = 0; }
            done += (int)(sent / 2);
            if (sent < (uint)arr.Length) { break; }
            if (off + batch < text.Length) { System.Threading.Thread.Sleep(4); }
        }
        return done;
    }

    static ushort VkOf(string name) {
        string n = name.Trim().ToLower();
        if (n.Length == 1) {
            char c = System.Char.ToUpper(n[0]);
            return (ushort)c;
        }
        switch (n) {
            case "enter": return 0x0D; case "return": return 0x0D;
            case "tab": return 0x09; case "esc": case "escape": return 0x1B;
            case "space": return 0x20; case "backspace": return 0x08;
            case "delete": case "del": return 0x2E; case "insert": return 0x2D;
            case "home": return 0x24; case "end": return 0x23;
            case "pageup": case "pgup": return 0x21; case "pagedown": case "pgdn": return 0x22;
            case "up": return 0x26; case "down": return 0x28; case "left": return 0x25; case "right": return 0x27;
            case "printscreen": case "prtsc": return 0x2C;
            case "capslock": return 0x14; case "numlock": return 0x90; case "scrolllock": return 0x91;
            case "ctrl": case "control": return 0x11; case "alt": return 0x12; case "shift": return 0x10;
            case "win": case "meta": return 0x5B;
            case "volumeup": return 0xAF; case "volumedown": return 0xAE; case "volumemute": return 0xAD;
            case "playpause": return 0xB3; case "nexttrack": return 0xB0; case "prevtrack": return 0xB1;
        }
        if (n.Length >= 2 && n[0] == 'f') {
            int fn;
            if (int.TryParse(n.Substring(1), out fn) && fn >= 1 && fn <= 24) { return (ushort)(0x70 + fn - 1); }
        }
        return 0;
    }

    public static string Key(string combo) {
        if (string.IsNullOrEmpty(combo)) { return "empty"; }
        string[] parts = combo.ToLower().Split('+');
        ushort[] mods = new ushort[4];
        int mc = 0;
        ushort main = 0;
        for (int i = 0; i < parts.Length; i++) {
            ushort vk = VkOf(parts[i]);
            if (vk == 0) { return "unknown key: " + parts[i]; }
            bool isMod = (vk == 0x11 || vk == 0x12 || vk == 0x10 || vk == 0x5B);
            if (isMod && i < parts.Length - 1) { mods[mc++] = vk; }
            else { main = vk; }
        }
        if (main == 0) { return "no main key"; }
        if ((combo.ToLower().Contains("ctrl") && combo.ToLower().Contains("alt") && (main == 0x2E))) {
            return "ctrl+alt+del is blocked by Windows for security (secure attention)";
        }
        for (int i = 0; i < mc; i++) { Send(KeyInput(mods[i], false)); System.Threading.Thread.Sleep(15); }
        Send(KeyInput(main, false));
        System.Threading.Thread.Sleep(30);
        Send(KeyInput(main, true));
        for (int i = mc - 1; i >= 0; i--) { System.Threading.Thread.Sleep(15); Send(KeyInput(mods[i], true)); }
        return "ok";
    }

    // Volume goes through the audio endpoint when it can, because that returns a real
    // result: the level after the change, or the refusal. The media keys are only the
    // fallback for a machine where the interface will not activate.
    public static string Volume(string action) {
        if (action != "up" && action != "down" && action != "mute") {
            return "\"ok\":false,\"error\":\"unknown action\"";
        }
        int pct0, pct1;
        bool mute0, mute1;
        bool read0 = Vol.Read(out pct0, out mute0);
        int step = 0;
        string r;
        int target = -1;
        if (action == "mute") {
            r = Vol.Step(action);
        } else if (!read0) {
            r = "unavailable";
        } else {
            if (action == "up") { target = ((pct0 / 10) + 1) * 10; if (target > 100) { target = 100; } }
            else { target = ((pct0 - 1) / 10) * 10; if (target < 0) { target = 0; } }
            step = 10;
            if (target == pct0) {
                string dev0 = Vol.Name();
                string dp0 = ",\"device\":\"\"";
                if (dev0 != null && dev0.Length > 0) { dp0 = ",\"device\":\"" + dev0.Replace("\\", "\\\\").Replace("\"", "'") + "\""; }
                return "\"ok\":true,\"action\":\"" + action + "\",\"level\":" + pct0 + ",\"mute\":" + (mute0 ? "true" : "false") +
                       ",\"muted\":" + (mute0 ? "true" : "false") +
                       ",\"before\":" + pct0 + ",\"step\":" + step + ",\"atEnd\":true" + dp0;
            }
            r = Vol.SetPct(target) ? "ok" : "refused 0x0";
        }
        bool read1 = Vol.Read(out pct1, out mute1);
        string dev = Vol.Name();
        string devPart = ",\"device\":\"\"";
        if (dev != null && dev.Length > 0) { devPart = ",\"device\":\"" + dev.Replace("\\", "\\\\").Replace("\"", "'") + "\""; }
        // no output device at all is not a success. Say it, name it if we have a name,
        // instead of answering ok to a button that changed nothing anywhere.
        if (!read0 && !read1) {
            return "\"ok\":false,\"error\":\"no_device\",\"action\":\"" + action + "\"" + devPart;
        }
        if (r == "ok" || r.StartsWith("refused")) {
            string body = "\"ok\":" + (r == "ok" ? "true" : "false") + ",\"action\":\"" + action + "\"";
            if (r != "ok") { body += ",\"error\":\"refused\",\"hr\":\"" + r + "\""; }
            if (read1) { body += ",\"level\":" + pct1 + ",\"mute\":" + (mute1 ? "true" : "false") + ",\"muted\":" + (mute1 ? "true" : "false"); }
            if (read0) { body += ",\"before\":" + pct0 + ",\"muteBefore\":" + (mute0 ? "true" : "false"); }
            body += ",\"step\":" + step;
            if (r == "ok" && read0 && read1 && pct1 == pct0 && mute1 == mute0) {
                body = "\"ok\":false,\"error\":\"no_change\",\"action\":\"" + action + "\",\"level\":" + pct1 +
                       ",\"mute\":" + (mute1 ? "true" : "false") + ",\"muted\":" + (mute1 ? "true" : "false") + ",\"before\":" + pct0;
            }
            return body + devPart;
        }
        // no endpoint interface: fall back to the media key, and say that we could not confirm
        ushort vk;
        if (action == "up") { vk = 0xAF; }
        else if (action == "down") { vk = 0xAE; }
        else { vk = 0xAD; }
        Send(KeyInput(vk, false));
        Send(KeyInput(vk, true));
        return "\"ok\":true,\"action\":\"" + action + "\",\"verified\":false";
    }

    public static string Lock() {
        return LockWorkStation() ? "ok" : "lock failed";
    }

    // The answer now says whether Windows accepted it. A restart that answers ok and does
    // nothing is worse than one that fails loudly: he is the one who walks to the machine.
    public static string Power(string action) {
        string r = global::Power.Run(action, 1200);
        if (r == "ok" || r == "ok:pending") { return "\"ok\":true,\"action\":\"" + action + "\""; }
        string why = r.StartsWith("fail:") ? r.Substring(5) : r;
        return "\"ok\":false,\"action\":\"" + action + "\",\"error\":\"" + why.Replace("\"", "'") + "\"";
    }

}

// One place for every power action: the HTTP route and the control socket both come here.
public static class Power {
    [System.Runtime.InteropServices.DllImport("user32.dll", SetLastError = true)]
    static extern bool LockWorkStation();

    public static string Run(string action, int waitMs) {
        if (action == "lock") {
            bool ok = false;
            try { ok = SessionLock.Do(); } catch { }
            if (ok) { return "ok"; }
            int code = 0;
            try { code = System.Runtime.InteropServices.Marshal.GetLastWin32Error(); } catch { }
            return "fail:lock code=" + code;
        }
        if (action == "shutdown") { return SessionLock.DownNow("shutdown", "/s", waitMs); }
        if (action == "restart") { return SessionLock.DownNow("restart", "/r", waitMs); }
        return "fail:action";
    }
}

public class Clip {
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool OpenClipboard(System.IntPtr h);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool CloseClipboard();
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool EmptyClipboard();
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern System.IntPtr SetClipboardData(uint fmt, System.IntPtr h);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern System.IntPtr GetClipboardData(uint fmt);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool IsClipboardFormatAvailable(uint fmt);
    [System.Runtime.InteropServices.DllImport("kernel32.dll")] static extern System.IntPtr GlobalAlloc(uint flags, System.UIntPtr size);
    [System.Runtime.InteropServices.DllImport("kernel32.dll")] static extern System.IntPtr GlobalLock(System.IntPtr h);
    [System.Runtime.InteropServices.DllImport("kernel32.dll")] static extern bool GlobalUnlock(System.IntPtr h);
    [System.Runtime.InteropServices.DllImport("kernel32.dll")] static extern System.IntPtr GlobalFree(System.IntPtr h);

    public static string GetText() {
        for (int t = 0; t < 8; t++) {
            if (!OpenClipboard(System.IntPtr.Zero)) { System.Threading.Thread.Sleep(25); continue; }
            try {
                if (!IsClipboardFormatAvailable(13)) { return ""; }
                System.IntPtr h = GetClipboardData(13);
                if (h == System.IntPtr.Zero) { return ""; }
                System.IntPtr p = GlobalLock(h);
                if (p == System.IntPtr.Zero) { return ""; }
                try { return System.Runtime.InteropServices.Marshal.PtrToStringUni(p); }
                finally { GlobalUnlock(h); }
            } finally { CloseClipboard(); }
        }
        return "";
    }

    public static bool SetText(string text) {
        if (text == null) { text = ""; }
        for (int t = 0; t < 8; t++) {
            if (!OpenClipboard(System.IntPtr.Zero)) { System.Threading.Thread.Sleep(25); continue; }
            try {
                EmptyClipboard();
                int bytes = (text.Length + 1) * 2;
                System.IntPtr h = GlobalAlloc(0x0042, (System.UIntPtr)bytes);
                if (h == System.IntPtr.Zero) { return false; }
                System.IntPtr p = GlobalLock(h);
                if (p == System.IntPtr.Zero) { GlobalFree(h); return false; }
                try { System.Runtime.InteropServices.Marshal.Copy(text.ToCharArray(), 0, p, text.Length); System.Runtime.InteropServices.Marshal.WriteInt16(p, text.Length * 2, 0); }
                finally { GlobalUnlock(h); }
                if (SetClipboardData(13, h) == System.IntPtr.Zero) { GlobalFree(h); return false; }
                return true;
            } finally { CloseClipboard(); }
        }
        return false;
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
            frameNo = 0;
            winStart = 0;
            winCount = 0;
            lastError = "";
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
                    while (q.Count > 120) { q.Dequeue(); }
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
            if (myId != 0 && activeConn == myId) { activeConn = 0; fps = 0; }
            // the phone stopped sending: say so and drop what nobody will see, so the PC page
            // reads "closed" instead of freezing on the last picture
            if (counted && System.Threading.Interlocked.CompareExchange(ref conns, 0, 0) <= 0) {
                lock (Sync) {
                    // SPS/PPS and the last keyframe are the decoder's configuration, not
                    // state: wiping them leaves the next session with nothing to decode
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
                    if (unchecked(nowT - lastFrame) > 20000) { endReason = "no frames 20s"; break; }
                    if (unchecked(nowT - lastBeat) >= 2000) {
                        lastBeat = nowT;
                        try { byte[] hb = new byte[4]; s.Write(hb, 0, 4); s.Flush(); }
                        catch { endReason = "write"; break; }
                    }
                    // the phone stopped sending: end the response so the page can say the
                    // connection is gone instead of freezing on the last frame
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
        } catch { }
        finally {
            try { s.Close(); } catch { }
        }
    }

}

public class AudioTap {
    [System.Runtime.InteropServices.DllImport("ole32.dll")]
    static extern int CoInitializeEx(System.IntPtr pvReserved, int dwCoInit);

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    public struct WAVEFORMATEX {
        public ushort wFormatTag;
        public ushort nChannels;
        public uint nSamplesPerSec;
        public uint nAvgBytesPerSec;
        public ushort nBlockAlign;
        public ushort wBitsPerSample;
        public ushort cbSize;
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    class MMDeviceEnumeratorCo { }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator {
        int EnumAudioEndpoints(int dataFlow, int stateMask, out System.IntPtr devices);
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice device);
        int GetDevice([System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPWStr)] string id, out IMMDevice device);
        int RegisterEndpointNotificationCallback(System.IntPtr client);
        int UnregisterEndpointNotificationCallback(System.IntPtr client);
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("D666063F-1587-4E43-81F1-B948E807363F"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice {
        int Activate(ref System.Guid iid, int clsCtx, System.IntPtr activationParams, [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.IUnknown)] out object iface);
        int OpenPropertyStore(int access, out System.IntPtr props);
        int GetId([System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.LPWStr)] out string id);
        int GetState(out int state);
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioClient {
        int Initialize(int shareMode, int streamFlags, long bufferDuration, long periodicity, System.IntPtr format, System.IntPtr sessionGuid);
        int GetBufferSize(out int frames);
        int GetStreamLatency(out long latency);
        int GetCurrentPadding(out int frames);
        int IsFormatSupported(int shareMode, System.IntPtr format, out System.IntPtr closest);
        int GetMixFormat(out System.IntPtr format);
        int GetDevicePeriod(out long defPeriod, out long minPeriod);
        int Start();
        int Stop();
        int Reset();
        int SetEventHandle(System.IntPtr handle);
        int GetService(ref System.Guid iid, [System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.IUnknown)] out object service);
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioCaptureClient {
        int GetBuffer(out System.IntPtr data, out int frames, out int flags, out long devicePosition, out long qpcPosition);
        int ReleaseBuffer(int frames);
        int GetNextPacketSize(out int frames);
    }

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("0BD7A1BE-7A1A-44DB-8397-CC5392387B5E"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceCollection {
        int GetCount(out int count);
        int Item(int index, out IMMDevice device);
    }

    static System.Threading.Thread th;
    static volatile bool running = false;
    static volatile bool stalled = false;
    static volatile int clients = 0;
    static readonly object ringSync = new object();
    static byte[] ring = new byte[1 << 19];
    static int ringHead = 0, ringTail = 0, ringCount = 0;
    static int sampleRate = 48000, channels = 2, bits = 16;
    static volatile bool formatKnown = false;
    static string lastError = "";
    static string lastDevice = "";

    static long pkts = 0;
    static long pktBytes = 0;
    static int lastPktTick = 0;
    static int lastStartTick = 0;
    static int noDataMs = 0;
    static long droppedBytes = 0;

    // on/err only say whether the thread is alive and delivering. A device that stopped, or
    // a thread that died, used to read as "on" with silence: pkts and pktAgeMs are the truth.
    public static bool On() { return running && !stalled; }
    public static bool Running() { return running; }
    public static bool Stalled() { return stalled; }
    public static int Rate() { return sampleRate; }
    public static int Channels() { return channels; }
    public static int Bits() { return bits; }
    public static long Pkts() { return pkts; }
    public static long Bytes() { return pktBytes; }
    public static string Error() { return lastError == null ? "" : lastError; }
    public static string DeviceName() { try { string d = Vol.Name(); return d == null ? "" : d; } catch { return ""; } }

    public static int PktAgeMs() {
        if (lastPktTick == 0) { return -1; }
        return unchecked(System.Environment.TickCount - lastPktTick);
    }

    public static string Info() {
        int age = PktAgeMs();
        string dev = lastDevice;
        if (dev == null || dev.Length == 0) { dev = DeviceName(); }
        return "{\"rate\":" + sampleRate + ",\"ch\":" + channels + ",\"bits\":" + bits +
               ",\"on\":" + (On() ? "true" : "false") +
               ",\"running\":" + (running ? "true" : "false") +
               ",\"stalled\":" + (stalled ? "true" : "false") +
               ",\"pkts\":" + pkts + ",\"bytes\":" + pktBytes + ",\"pktAgeMs\":" + age +
               ",\"dropped\":" + droppedBytes +
               ",\"device\":\"" + (dev == null ? "" : dev.Replace("\\", "\\\\").Replace("\"", "'")) + "\"" +
               ",\"err\":\"" + Error().Replace("\"", "'") + "\"}";
    }

    public static void ClientUp() { clients++; if (clients > 0) { Start(); } }
    public static void ClientDown() {
        clients--;
        if (clients < 0) { clients = 0; }
        if (clients == 0) { Stop(); }
    }
    public static int Clients() { return clients; }

    public static void Start() {
        if (running) { return; }
        running = true;
        stalled = false;
        noDataMs = 0;
        lastStartTick = System.Environment.TickCount;
        th = new System.Threading.Thread(Loop);
        th.IsBackground = true;
        th.Start();
        // the stream header is written as soon as a client connects, so the real format has
        // to be known by then: a header that disagrees with the bytes is noise or silence
        int waited = 0;
        while (!formatKnown && running && waited < 1500) {
            System.Threading.Thread.Sleep(10);
            waited += 10;
        }
    }

    public static void Stop() { running = false; }

    // called once a second while a phone is listening: a capture thread that died, or one
    // that delivers nothing, is restarted instead of being reported as working
    public static void Ensure() {
        try {
            if (!running) { Start(); return; }
            if (th != null && !th.IsAlive) { running = false; Start(); return; }
            if (stalled) {
                int since = unchecked(System.Environment.TickCount - lastStartTick);
                if (since > 5000) { running = false; Start(); }
            }
        } catch { }
    }

    public static int Read(byte[] buf, int max) {
        lock (ringSync) {
            int n = ringCount < max ? ringCount : max;
            for (int i = 0; i < n; i++) { buf[i] = ring[(ringTail + i) % ring.Length]; }
            ringTail = (ringTail + n) % ring.Length;
            ringCount -= n;
            return n;
        }
    }

    static void Push(byte[] b, int len) {
        lock (ringSync) {
            for (int i = 0; i < len; i++) {
                ring[ringHead] = b[i];
                ringHead = (ringHead + 1) % ring.Length;
                if (ringCount < ring.Length) { ringCount++; } else { ringTail = (ringTail + 1) % ring.Length; }
            }
            // a quarter of a second is all the queue this needs to be: anything older than
            // that is sound the phone would hear late, so the oldest bytes go first
            int cap = (sampleRate * channels * 2) / 4;
            if (cap > 0 && cap < ring.Length) {
                while (ringCount > cap) {
                    ringTail = (ringTail + 1) % ring.Length;
                    ringCount--;
                    droppedBytes++;
                }
            }
        }
    }

    static string Hex(int hr) { return "0x" + ((uint)hr).ToString("X8"); }

    // a plain 48k stereo 16-bit request, for the attempt that lets the audio engine convert
    static System.IntPtr MakeWfx(int rate, int ch, int bit) {
        WAVEFORMATEX w = new WAVEFORMATEX();
        w.wFormatTag = 1;
        w.nChannels = (ushort)ch;
        w.nSamplesPerSec = (uint)rate;
        w.wBitsPerSample = (ushort)bit;
        w.nBlockAlign = (ushort)(ch * bit / 8);
        w.nAvgBytesPerSec = (uint)(rate * w.nBlockAlign);
        w.cbSize = 0;
        System.IntPtr p = System.Runtime.InteropServices.Marshal.AllocHGlobal(System.Runtime.InteropServices.Marshal.SizeOf(typeof(WAVEFORMATEX)));
        System.Runtime.InteropServices.Marshal.StructureToPtr(w, p, false);
        return p;
    }

    static void Loop() {
        IAudioClient ac = null;
        IAudioCaptureClient cap = null;
        formatKnown = false;
        try {
            CoInitializeEx(System.IntPtr.Zero, 0);
            IMMDeviceEnumerator en = (IMMDeviceEnumerator)(new MMDeviceEnumeratorCo());

            // the devices to try, in order. A machine can have a default output that refuses
            // loopback while another one works, and he should not have to change a Windows
            // setting for the phone to hear anything.
            System.Collections.Generic.List<IMMDevice> devs = new System.Collections.Generic.List<IMMDevice>();
            System.Collections.Generic.List<string> names = new System.Collections.Generic.List<string>();
            try { IMMDevice d0; if (en.GetDefaultAudioEndpoint(0, 0, out d0) == 0 && d0 != null) { devs.Add(d0); names.Add("default"); } } catch { }
            try { IMMDevice d1; if (en.GetDefaultAudioEndpoint(0, 2, out d1) == 0 && d1 != null) { devs.Add(d1); names.Add("communications"); } } catch { }
            try {
                System.IntPtr arr;
                if (en.EnumAudioEndpoints(0, 1, out arr) == 0 && arr != System.IntPtr.Zero) {
                    IMMDeviceCollection col = (IMMDeviceCollection)System.Runtime.InteropServices.Marshal.GetObjectForIUnknown(arr);
                    int n = 0;
                    if (col.GetCount(out n) == 0) {
                        for (int i = 0; i < n; i++) {
                            IMMDevice di;
                            if (col.Item(i, out di) == 0 && di != null) { devs.Add(di); names.Add("output " + (i + 1)); }
                        }
                    }
                }
            } catch { }

            string tried = "";
            bool got = false;
            for (int i = 0; i < devs.Count && !got && running; i++) {
                IMMDevice dev = devs[i];
                System.Guid iid = typeof(IAudioClient).GUID;
                object o = null;
                int hr = -1;
                try { hr = dev.Activate(ref iid, 23, System.IntPtr.Zero, out o); } catch { hr = -1; }
                if (hr != 0 || o == null) {
                    tried = names[i] + ":activate " + Hex(hr);
                    lastError = tried;
                    CtlLogC.Write("audio " + names[i] + ": activate failed " + Hex(hr));
                    continue;
                }
                IAudioClient a = (IAudioClient)o;
                System.IntPtr pwfx = System.IntPtr.Zero;
                hr = a.GetMixFormat(out pwfx);
                if (hr != 0 || pwfx == System.IntPtr.Zero) {
                    tried = names[i] + ":mixformat " + Hex(hr);
                    lastError = tried;
                    CtlLogC.Write("audio " + names[i] + ": mix format failed " + Hex(hr));
                    continue;
                }
                WAVEFORMATEX wf = (WAVEFORMATEX)System.Runtime.InteropServices.Marshal.PtrToStructure(pwfx, typeof(WAVEFORMATEX));
                // three ways in: the mix format as it is, the same with a zero buffer, then a
                // plain 48k stereo 16-bit request with the engine converting for us
                int[] durs = new int[] { 10000000, 0, 10000000 };
                int[] extra = new int[] { 0, 0, unchecked((int)0x80080000) };
                for (int m = 0; m < 3 && !got && running; m++) {
                    System.IntPtr use = pwfx;
                    System.IntPtr tmp = System.IntPtr.Zero;
                    int r2 = (int)wf.nSamplesPerSec, c2 = wf.nChannels, b2 = wf.wBitsPerSample;
                    if (m == 2) {
                        tmp = MakeWfx(48000, 2, 16);
                        use = tmp;
                        r2 = 48000; c2 = 2; b2 = 16;
                    }
                    int hr2 = a.Initialize(0, 0x00020000 | extra[m], durs[m], 0, use, System.IntPtr.Zero);
                    if (tmp != System.IntPtr.Zero) { try { System.Runtime.InteropServices.Marshal.FreeHGlobal(tmp); } catch { } }
                    if (hr2 != 0) {
                        tried = names[i] + ":init" + m + " " + Hex(hr2);
                        lastError = tried;
                        CtlLogC.Write("audio " + names[i] + ": initialize try " + (m + 1) + " failed " + Hex(hr2) +
                                " (mix " + wf.nSamplesPerSec + "Hz " + wf.nChannels + "ch " + wf.wBitsPerSample + "bit)");
                        continue;
                    }
                    System.Guid iid2 = typeof(IAudioCaptureClient).GUID;
                    object svc = null;
                    int hr3 = a.GetService(ref iid2, out svc);
                    if (hr3 != 0 || svc == null) {
                        tried = names[i] + ":service " + Hex(hr3);
                        lastError = tried;
                        CtlLogC.Write("audio " + names[i] + ": capture service failed " + Hex(hr3));
                        continue;
                    }
                    cap = (IAudioCaptureClient)svc;
                    ac = a;
                    sampleRate = r2;
                    channels = c2;
                    bits = b2;
                    string nm = DeviceName();
                    lastDevice = names[i] + (nm.Length > 0 ? (" (" + nm + ")") : "");
                    got = true;
                }
            }

            if (!got || cap == null || ac == null) {
                lastError = "no capture device: " + tried;
                CtlLogC.Write("audio capture FAILED: " + lastError);
                running = false;
                return;
            }

            formatKnown = true;
            int hrS = ac.Start();
            if (hrS != 0) {
                lastError = "start " + Hex(hrS);
                CtlLogC.Write("audio capture start failed " + Hex(hrS) + " on " + lastDevice);
                running = false;
                return;
            }
            lastError = "";
            CtlLogC.Write("audio capture running: " + lastDevice + " " + sampleRate + "Hz " + channels + "ch " + bits + "bit");

            // shared-mode mixes are usually float32, but a device can hand us 16, 24 or
            // 32-bit integer too, and copying those as if they were 16-bit is pure noise
            bool isFloat = (bits == 32);
            int srcB = bits / 8;
            if (srcB < 1 || srcB > 4) { srcB = 2; }
            byte[] conv = new byte[65536];
            byte[] raw = new byte[65536];
            int lastTick = System.Environment.TickCount;

            while (running) {
                int packet;
                if (cap.GetNextPacketSize(out packet) != 0 || packet == 0) {
                    if (packet == 0) {
                        if (clients <= 0) { break; }
                        System.Threading.Thread.Sleep(8);
                        int nowT = System.Environment.TickCount;
                        int dt = unchecked(nowT - lastTick);
                        if (dt > 0) { noDataMs += dt; lastTick = nowT; }
                        // silence on a loopback stream still arrives as packets: nothing at all
                        // for two seconds means the capture is broken, not that the PC is quiet
                        if (noDataMs > 2000 && !stalled) {
                            stalled = true;
                            lastError = "no audio data for " + noDataMs + "ms";
                            CtlLogC.Write("audio capture STALLED: " + lastError + " on " + lastDevice);
                        }
                        continue;
                    }
                }
                System.IntPtr data;
                int frames, bufFlags;
                long pos, qpc;
                if (cap.GetBuffer(out data, out frames, out bufFlags, out pos, out qpc) != 0) { break; }
                if (frames > 0 && (bufFlags & 2) == 0) {
                    int samples = frames * channels;
                    int need = samples * 2;
                    int srcNeed = samples * srcB;
                    if (conv.Length < need) { conv = new byte[need * 2]; }
                    if (raw.Length < srcNeed) { raw = new byte[srcNeed * 2]; }
                    if (isFloat) {
                        float[] tmpf = new float[samples];
                        System.Runtime.InteropServices.Marshal.Copy(data, tmpf, 0, samples);
                        for (int i = 0; i < samples; i++) {
                            float v = tmpf[i];
                            if (v > 1f) { v = 1f; } else if (v < -1f) { v = -1f; }
                            short s16 = (short)(v * 32767f);
                            conv[i * 2] = (byte)(s16 & 0xFF);
                            conv[i * 2 + 1] = (byte)((s16 >> 8) & 0xFF);
                        }
                    } else if (srcB == 3) {
                        // 24-bit: keep the top two bytes of every three
                        System.Runtime.InteropServices.Marshal.Copy(data, raw, 0, srcNeed);
                        for (int i = 0; i < samples; i++) {
                            conv[i * 2] = raw[i * 3 + 1];
                            conv[i * 2 + 1] = raw[i * 3 + 2];
                        }
                    } else if (srcB == 4) {
                        // 32-bit integer: keep the top half
                        System.Runtime.InteropServices.Marshal.Copy(data, raw, 0, srcNeed);
                        for (int i = 0; i < samples; i++) {
                            conv[i * 2] = raw[i * 4 + 2];
                            conv[i * 2 + 1] = raw[i * 4 + 3];
                        }
                    } else {
                        System.Runtime.InteropServices.Marshal.Copy(data, conv, 0, need);
                    }
                    Push(conv, need);
                    pkts++;
                    pktBytes += need;
                    lastPktTick = System.Environment.TickCount;
                    noDataMs = 0;
                    if (stalled) {
                        stalled = false;
                        lastError = "";
                        CtlLogC.Write("audio capture recovered on " + lastDevice);
                    }
                }
                cap.ReleaseBuffer(frames);
            }
        } catch (System.Exception ex) {
            lastError = ex.GetType().Name + ": " + ex.Message;
            CtlLogC.Write("audio capture EXCEPTION: " + lastError);
        } finally {
            formatKnown = true;
            try { if (ac != null) { ac.Stop(); } } catch { }
            running = false;
        }
    }
}

// >>> CAPTURE
public class ClipWatch {
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool AddClipboardFormatListener(System.IntPtr h);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool RemoveClipboardFormatListener(System.IntPtr h);

    public const int MaxChars = 64000;
    static volatile bool running = false;
    static string lastSeen = "";
    static string lastApplied = "";
    static long lastAt = 0;
    static volatile string lastInfo = "";

    public static string Info() { return lastInfo; }

    public static string Escape(string t) {
        if (t == null) { return ""; }
        t = t.Replace("\\", "\\\\");
        t = t.Replace("\r\n", "\n");
        t = t.Replace("\r", "\n");
        t = t.Replace("\n", "\\n");
        return t;
    }

    public static string Unescape(string t) {
        if (t == null) { return ""; }
        System.Text.StringBuilder b = new System.Text.StringBuilder();
        for (int i = 0; i < t.Length; i++) {
            if (t[i] == '\\' && i + 1 < t.Length) {
                char n = t[i + 1];
                if (n == 'n') { b.Append('\n'); i++; continue; }
                if (n == '\\') { b.Append('\\'); i++; continue; }
            }
            b.Append(t[i]);
        }
        return b.ToString();
    }

    public static void Note(string t) {
        if (t == null) { t = ""; }
        lastApplied = t;
        lastSeen = t;
    }

    public static void Start() {
        if (running) { return; }
        running = true;
        System.Threading.Thread t = new System.Threading.Thread(Run);
        t.SetApartmentState(System.Threading.ApartmentState.STA);
        t.IsBackground = true;
        t.Start();
    }

    static void Run() {
        try {
            ClipHidden w = new ClipHidden();
            w.ShowInTaskbar = false;
            w.FormBorderStyle = System.Windows.Forms.FormBorderStyle.None;
            w.StartPosition = System.Windows.Forms.FormStartPosition.Manual;
            w.Location = new System.Drawing.Point(-32000, -32000);
            w.Size = new System.Drawing.Size(1, 1);
            System.IntPtr h = w.Handle;
            if (!AddClipboardFormatListener(h)) { lastInfo = "listener failed"; return; }
            try { lastSeen = Clip.GetText(); } catch { }
            lastInfo = "watching";
            System.Windows.Forms.Application.Run(w);
        } catch (System.Exception ex) {
            lastInfo = ex.GetType().Name + ": " + ex.Message;
        }
    }

    internal static void OnUpdate() {
        long now = System.Environment.TickCount;
        if (now - lastAt < 250) { return; }
        lastAt = now;
        string t = "";
        try { t = Clip.GetText(); } catch { return; }
        if (t == null || t.Length == 0) { return; }
        if (t == lastSeen) { return; }
        lastSeen = t;
        if (lastApplied.Length > 0 && t == lastApplied) { lastInfo = "loop skip"; return; }
        if (t.Length > MaxChars) {
            lastInfo = "too large " + t.Length;
            try { CtlCast.Send("C! " + t.Length); } catch { }
            return;
        }
        lastInfo = "sent " + t.Length;
        try { CtlCast.Send("C " + Escape(t)); } catch { }
    }
}

public class ClipHidden : System.Windows.Forms.Form {
    protected override void WndProc(ref System.Windows.Forms.Message m) {
        if (m.Msg == 0x031D) {
            try { ClipWatch.OnUpdate(); } catch { }
        }
        base.WndProc(ref m);
    }
}

public class CaptureService {
    [System.Runtime.InteropServices.DllImport("winmm.dll")] static extern int timeBeginPeriod(int ms);
    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct POINT { public int x; public int y; }
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern System.IntPtr GetDC(System.IntPtr hWnd);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern System.IntPtr CreateCompatibleDC(System.IntPtr hdc);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern System.IntPtr CreateCompatibleBitmap(System.IntPtr hdc, int w, int h);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern System.IntPtr SelectObject(System.IntPtr hdc, System.IntPtr obj);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern bool DeleteObject(System.IntPtr obj);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern bool StretchBlt(System.IntPtr hdcDest, int xd, int yd, int wd, int hd, System.IntPtr hdcSrc, int xs, int ys, int ws, int hs, int rop);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern int SetStretchBltMode(System.IntPtr hdc, int mode);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern bool SetBrushOrgEx(System.IntPtr hdc, int x, int y, out POINT prev);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern System.IntPtr CreateDC(string driver, string device, string port, System.IntPtr pdm);
    [System.Runtime.InteropServices.DllImport("gdi32.dll")] static extern bool DeleteDC(System.IntPtr hdc);
    static System.IntPtr screenDC = System.IntPtr.Zero;
    static System.IntPtr vdDC = System.IntPtr.Zero;
    static System.IntPtr memDC = System.IntPtr.Zero;
    static System.IntPtr hbmp = System.IntPtr.Zero;
    static System.IntPtr oldBmp = System.IntPtr.Zero;
    static int gdiW = 0, gdiH = 0;
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool SetProcessDPIAware();
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(System.IntPtr v);

    static System.Threading.Thread capThread;
    static System.Threading.Thread encThread;
    static volatile bool running = false;
    static volatile bool paused = false;
    static volatile bool viewersOnly = true;
    static long skippedFrames = 0;
    static volatile int targetW = 960;
    static volatile int quality = 50;
    // 60 is the ceiling, not a target: the loop still sleeps only what is left of
    // 1000/60 and never sleeps at all when capture itself takes longer than that
    static volatile int maxFps = 30;
    static volatile int monitor = 0;
    static int frameW = 0, frameH = 0, srcW = 0, srcH = 0;
    static long frameNo = 0;
    static double capMs = 0, encMs = 0, fps = 0;
    static double periodMs = 0;
    static volatile int capBudget = 0;
    static string adaptNote = "hold";
    static volatile int pendCapTick = 0;
    static volatile int frameCapTick = 0;
    static volatile int framePubTick = 0;
    public static int FrameCapTick() { return frameCapTick; }
    public static int FramePubTick() { return framePubTick; }
    public static int EncMsNow() { return (int)encMs; }
    static long fpsWindowStart = 0;
    static long lastFrameTick = 0;
    static int fpsWindowCount = 0;
    static string lastError = "";
    static readonly object sync = new object();
    static readonly object qSync = new object();
    class FrameBuf { public System.Drawing.Bitmap bmp; public System.Drawing.Graphics g; }
    static FrameBuf pending = null;
    static FrameBuf freeBuf = null;
    static bool hasPending = false;

    static int[] dispState = new int[0];
    static string[] dispName = new string[0];
    public static string LogPath = "";

    public static void LogLine(string m) {
        try {
            if (LogPath == null || LogPath.Length == 0) { return; }
            System.IO.File.AppendAllText(LogPath, DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss") + "  " + m + "\r\n");
        } catch { }
    }

    static bool DisplayOk(int i) {
        try { if (dispState.Length > i) { return dispState[i] != -1; } } catch { }
        return true;
    }

    static void SetDisplayFailed(int i, string why) {
        try {
            bool already = (dispState.Length > i && dispState[i] == -1);
            if (dispState.Length > i) { dispState[i] = -1; }
            if (already) { return; }
            string nm = (dispName.Length > i && dispName[i] != null) ? dispName[i] : ("display " + (i + 1));
            LogLine("display " + (i + 1) + " (" + nm + ") could not be captured: " + why);
        } catch { }
    }

    static void MarkFailed(System.Drawing.Bitmap bmp, System.Collections.Generic.List<System.Drawing.Rectangle> rects, System.Collections.Generic.List<string> labels) {
        try {
            System.Drawing.Rectangle rr = new System.Drawing.Rectangle(0, 0, bmp.Width, bmp.Height);
            System.Drawing.Imaging.BitmapData bd = bmp.LockBits(rr, System.Drawing.Imaging.ImageLockMode.ReadWrite, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
            try {
                int stride = bd.Stride;
                byte[] px = new byte[stride * bmp.Height];
                System.Runtime.InteropServices.Marshal.Copy(bd.Scan0, px, 0, px.Length);
                for (int i = 0; i < rects.Count; i++) {
                    string lab = (labels != null && labels.Count > i) ? labels[i] : "";
                    Marker.Fill(px, stride, bmp.Width, bmp.Height, rects[i].X, rects[i].Y, rects[i].Width, rects[i].Height, lab);
                }
                System.Runtime.InteropServices.Marshal.Copy(px, 0, bd.Scan0, px.Length);
            } finally { bmp.UnlockBits(bd); }
        } catch { }
    }

    // one 1x1 blit per display at startup: a display that cannot be captured is known
    // before the first frame, and is named in the log instead of showing up as black
    public static void ProbeDisplays() {
        try {
            System.Windows.Forms.Screen[] ss = System.Windows.Forms.Screen.AllScreens;
            dispState = new int[ss.Length];
            dispName = new string[ss.Length];
            System.IntPtr probeDest = CreateCompatibleDC(GetDC(System.IntPtr.Zero));
            for (int i = 0; i < ss.Length; i++) {
                dispName[i] = ss[i].DeviceName;
                bool ok = false;
                System.IntPtr dc = DevDC(ss[i].DeviceName);
                if (dc != System.IntPtr.Zero && probeDest != System.IntPtr.Zero) {
                    try { ok = StretchBlt(probeDest, 0, 0, 1, 1, dc, 0, 0, 1, 1, 0x00CC0020); } catch { ok = false; }
                }
                dispState[i] = ok ? 1 : -1;
                System.Drawing.Rectangle b = ss[i].Bounds;
                LogLine("display " + (i + 1) + " " + ss[i].DeviceName + "  " + b.Width + "x" + b.Height + " at " + b.X + "," + b.Y + (ok ? "  ok" : "  NOT CAPTURABLE"));
            }
            LogLine("displays found: " + ss.Length);
        } catch { }
    }

    public static string DisplaysJson() {
        System.Text.StringBuilder sb = new System.Text.StringBuilder("[");
        try {
            System.Windows.Forms.Screen[] ss = System.Windows.Forms.Screen.AllScreens;
            for (int i = 0; i < ss.Length; i++) {
                if (i > 0) { sb.Append(","); }
                System.Drawing.Rectangle b = ss[i].Bounds;
                bool ok = true;
                if (dispState.Length > i) { ok = dispState[i] != -1; }
                string nm = ss[i].DeviceName.Replace("\\", "/").Replace("\"", "'");
                sb.Append("{\"i\":" + (i + 1) + ",\"dev\":\"" + nm + "\",\"x\":" + b.X + ",\"y\":" + b.Y +
                          ",\"w\":" + b.Width + ",\"h\":" + b.Height + ",\"primary\":" + (ss[i].Primary ? "true" : "false") +
                          ",\"ok\":" + (ok ? "true" : "false") + "}");
            }
        } catch { }
        sb.Append("]");
        return sb.ToString();
    }

    public static void MakeDpiAware() {
        try { SetProcessDpiAwarenessContext(new System.IntPtr(-4)); } catch { }
        try { SetProcessDPIAware(); } catch { }
    }

    public static int MonitorCount() {
        try { return System.Windows.Forms.Screen.AllScreens.Length; } catch { return 0; }
    }

    public static string MonitorsJson() {
        System.Text.StringBuilder sb = new System.Text.StringBuilder("[");
        try {
            System.Windows.Forms.Screen[] ss = System.Windows.Forms.Screen.AllScreens;
            for (int i = 0; i < ss.Length; i++) {
                if (i > 0) { sb.Append(","); }
                System.Drawing.Rectangle r = ss[i].Bounds;
                sb.Append("{\"i\":" + (i + 1) + ",\"x\":" + r.X + ",\"y\":" + r.Y + ",\"w\":" + r.Width + ",\"h\":" + r.Height + ",\"primary\":" + (ss[i].Primary ? "true" : "false") + "}");
            }
        } catch { }
        sb.Append("]");
        return sb.ToString();
    }

    static System.Drawing.Rectangle GetBounds() {
        try {
            System.Windows.Forms.Screen[] ss = System.Windows.Forms.Screen.AllScreens;
            int m = monitor;
            if (m <= 0 || ss.Length == 0) {
                return System.Windows.Forms.SystemInformation.VirtualScreen;
            }
            // the display he picked is not attached: no substitute, an empty rect says so
            if (m > ss.Length) { return System.Drawing.Rectangle.Empty; }
            return ss[m - 1].Bounds;
        } catch {
            return new System.Drawing.Rectangle(0, 0, 1920, 1080);
        }
    }

    public static void SetMonitor(int m) { monitor = m; Invalidate(); }

    static System.IntPtr monDC = System.IntPtr.Zero;
    static string monDCDev = "";

    // the device name of the monitor the user picked, empty for the combined desktop
    static string SelDevice() {
        try {
            System.Windows.Forms.Screen[] ss = System.Windows.Forms.Screen.AllScreens;
            int m = monitor;
            if (m <= 0 || ss.Length == 0) { return ""; }
            if (m > ss.Length) { return ""; }
            return ss[m - 1].DeviceName;
        } catch { return ""; }
    }

    static System.IntPtr VdDC() {
        if (vdDC == System.IntPtr.Zero) { vdDC = CreateDC("DISPLAY", null, null, System.IntPtr.Zero); }
        return vdDC;
    }

    // a DC whose surface is one monitor and whose origin is that monitor's own top-left,
    // so the source rectangle is always (0,0) and no virtual-screen offset is involved
    static System.Collections.Generic.Dictionary<string, System.IntPtr> devDCs =
        new System.Collections.Generic.Dictionary<string, System.IntPtr>();

    // one DC per display device, kept for the life of the process: each one is a surface
    // whose origin is that display's own top-left, so the source rectangle is (0,0)
    static System.IntPtr DevDC(string dev) {
        if (dev == null || dev.Length == 0) { return System.IntPtr.Zero; }
        System.IntPtr have;
        if (devDCs.TryGetValue(dev, out have)) { return have; }
        System.IntPtr d = CreateDC(dev, null, null, System.IntPtr.Zero);
        devDCs[dev] = d;
        return d;
    }

    public static int[] SelBounds() {
        System.Drawing.Rectangle r = GetBounds();
        return new int[] { r.X, r.Y, r.Width, r.Height };
    }

    // The fallback picture must be the same picture the stream shows. This used to take a
    // second, different route to the screen (CopyFromScreen over the whole virtual
    // desktop), which is the call that produced the half-black combined desktop. Now it
    // asks the capture pipeline for a frame, so there is one route and one geometry and
    // the fallback can never disagree with the stream.
    static volatile bool shotWanted = false;

    public static byte[] ShotPng() {
        long before;
        try { lock (FrameStore.Sync) { FrameStore.Peek(out before); } } catch { before = 0; }
        shotWanted = true;
        try { Invalidate(); } catch { }
        byte[] jpg = null;
        try {
            int waited = 0;
            while (waited < 900) {
                System.Threading.Thread.Sleep(25);
                waited += 25;
                lock (FrameStore.Sync) {
                    long now;
                    byte[] f = FrameStore.Peek(out now);
                    if (f != null && f.Length > 0 && now != before) { jpg = f; break; }
                }
            }
        } finally { shotWanted = false; }
        if (jpg == null || jpg.Length == 0) { return null; }
        try {
            using (System.IO.MemoryStream inp = new System.IO.MemoryStream(jpg)) {
                using (System.Drawing.Image img = System.Drawing.Image.FromStream(inp)) {
                    using (System.IO.MemoryStream outp = new System.IO.MemoryStream()) {
                        img.Save(outp, System.Drawing.Imaging.ImageFormat.Png);
                        return outp.ToArray();
                    }
                }
            }
        } catch { return null; }
    }
    public static void SetQuality(int w, int q) { targetW = w; quality = q; }

    static volatile int fpsCap = 30;
    public static void SetFps(int f) {
        if (f < 5) { f = 5; }
        if (f > 60) { f = 60; }
        fpsCap = f;
        if (maxFps > fpsCap) { maxFps = fpsCap; }
    }
    public static int FpsCap() { return fpsCap; }
    public static int FpsNow() { return maxFps; }
    public static int PeriodMs() { try { return (int)System.Math.Round(periodMs); } catch { return 0; } }
    public static int BudgetMs() { return capBudget; }
    public static string AdaptNote() { return adaptNote; }
    public static long SkipCount() { return skippedFrames; }
    public static int EncMsValue() { return (int)encMs; }

    static int quietTicks = 0;
    static int lastAdaptTick = 0;
    public static void Adapt() {
        try {
            int behind = Streamer.Behind();
            int cap = fpsCap;
            if (behind >= 2) {
                quietTicks = 0;
                int nf = maxFps - 3;
                if (nf < 10) { nf = 10; }
                if (nf < maxFps) { maxFps = nf; adaptNote = "txBehind " + behind + " -> " + maxFps + " fps"; }
            } else if (behind == 0) {
                quietTicks++;
                if (quietTicks >= 3 && maxFps < cap) {
                    int nf = maxFps + 2;
                    if (nf > cap) { nf = cap; }
                    maxFps = nf;
                    adaptNote = "tx clear -> " + maxFps + " fps";
                } else {
                    adaptNote = "hold " + maxFps + " fps";
                }
            } else {
                adaptNote = "txBehind " + behind + ", hold " + maxFps + " fps";
            }
        } catch { }
    }
    public static void Invalidate() { cmpA = null; lastEncodeTick = 0; }
    public static void Pause() { paused = true; }
    public static void Resume() { paused = false; }

    // true while frames are actually being pushed. The encoder re-pushes an unchanged
    // picture every 5 s, so anything under about 5.2 s is a healthy stream and 7000 ms
    // is the first value that means the pipeline has stopped.
    public static bool Capturing() {
        long age = CapClock.AgeMs();
        return age >= 0 && age < 7000;
    }

    public static byte[] Latest() { lock (FrameStore.Sync) { long dummy; return FrameStore.Peek(out dummy); } }

    public static int CapFps() { try { return (int)System.Math.Round(fps); } catch { return 0; } }
    public static int CapMsValue() { try { return (int)System.Math.Round(capMs); } catch { return 0; } }
    public static int Quality() { return quality; }
    public static int WidthNow() { return targetW; }

    public static string Stats() {
        string mons = MonitorsJson();
        int rx = 0, ry = 0;
        try { System.Drawing.Rectangle rb = GetBounds(); rx = rb.X; ry = rb.Y; } catch { }
        int monActual = 0;
        bool monOk = true;
        try {
            if (monitor > 0) {
                int cnt = System.Windows.Forms.Screen.AllScreens.Length;
                monOk = (monitor <= cnt);
                if (monOk) { monActual = monitor; }
            }
        } catch { }
        return "{\"capw\":" + frameW + ",\"caph\":" + frameH + ",\"srcw\":" + srcW + ",\"srch\":" + srcH + ",\"srcx\":" + rx + ",\"srcy\":" + ry +
               ",\"frames\":" + frameNo + ",\"ms\":" + System.Math.Round(encMs, 1) + ",\"capms\":" + System.Math.Round(capMs, 1) +
               ",\"capfps\":" + fps + ",\"cpu\":" + cpuPct + ",\"skip\":" + skippedFrames + ",\"mon\":" + monitor + ",\"monitors\":" + mons +
               ",\"monActual\":" + monActual + ",\"monOk\":" + (monOk ? "true" : "false") +
               "," + CapClock.Fields() +
               ",\"error\":\"" + lastError.Replace("\"", "'") + "\"}";
    }

    public static void Start() {
        if (running) { return; }
        try { timeBeginPeriod(1); } catch { }
        running = true;
        ProbeDisplays();
        capThread = new System.Threading.Thread(CaptureLoop);
        capThread.IsBackground = true;
        capThread.Priority = System.Threading.ThreadPriority.AboveNormal;
        capThread.Start();
        System.Threading.Thread ct = new System.Threading.Thread(CpuLoop);
        ct.IsBackground = true;
        ct.Start();
        encThread = new System.Threading.Thread(EncodeLoop);
        encThread.IsBackground = true;
        encThread.Start();
    }

    static double cpuPct = 0;
    static long cpuWall = 0, cpuProc = 0;

    static void CpuLoop() {
        while (running) {
            try {
                System.Diagnostics.Process p = System.Diagnostics.Process.GetCurrentProcess();
                p.Refresh();
                long proc = p.TotalProcessorTime.Ticks;
                long wall = System.DateTime.UtcNow.Ticks;
                if (cpuWall > 0 && wall > cpuWall) {
                    cpuPct = System.Math.Round((double)(proc - cpuProc) / (double)(wall - cpuWall) * 100.0, 1);
                }
                cpuProc = proc;
                cpuWall = wall;
            } catch { }
            System.Threading.Thread.Sleep(2000);
        }
    }

    static int[] cmpA = null, cmpB = null;
    static long lastEncodeTick = 0;

    static bool SameAsLast(System.Drawing.Bitmap b) {
        try {
            System.Drawing.Rectangle rr = new System.Drawing.Rectangle(0, 0, b.Width, b.Height);
            // Lock in the bitmap's own format. Asking for 24bpp on a 32bpp frame makes GDI+
            // build a converted copy of the whole picture on every call, which on a
            // 1920x1080 screen is tens of milliseconds a frame of pure waste.
            System.Drawing.Imaging.PixelFormat pf = b.PixelFormat;
            if (pf != System.Drawing.Imaging.PixelFormat.Format32bppRgb && pf != System.Drawing.Imaging.PixelFormat.Format32bppArgb) {
                pf = System.Drawing.Imaging.PixelFormat.Format32bppRgb;
            }
            System.Drawing.Imaging.BitmapData bd = b.LockBits(rr, System.Drawing.Imaging.ImageLockMode.ReadOnly, pf);
            try {
                // compare four bytes at a time: the same memcpy, a quarter of the loop
                int len = bd.Stride * b.Height / 4;
                if (cmpA == null || cmpA.Length != len) { cmpA = new int[len]; cmpB = new int[len]; Marshal.Copy(bd.Scan0, cmpA, 0, len); return false; }
                Marshal.Copy(bd.Scan0, cmpB, 0, len);
                bool same = true;
                for (int i = 0; i < len; i++) { if (cmpA[i] != cmpB[i]) { same = false; break; } }
                if (!same) { int[] t = cmpA; cmpA = cmpB; cmpB = t; }
                return same;
            } finally { b.UnlockBits(bd); }
        } catch { return false; }
    }

    // the display he picked is gone. The phone gets a marker that names it, never a
    // different display: showing screen 1 when he asked for screen 2 is a silent lie.
    static long missingTick = 0;
    static int missingLoggedFor = -1;

    static void MissingFrame() {
        try {
            int now = System.Environment.TickCount;
            if (missingTick != 0 && unchecked(now - (int)missingTick) < 1000) { return; }
            missingTick = now;
            int w = srcW > 0 ? srcW : 1280;
            int h = srcH > 0 ? srcH : 720;
            if (frameW > 0) { w = frameW; }
            if (frameH > 0) { h = frameH; }
            FrameBuf buf = new FrameBuf();
            buf.bmp = new System.Drawing.Bitmap(w, h, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
            buf.g = null;
            System.Collections.Generic.List<System.Drawing.Rectangle> rr = new System.Collections.Generic.List<System.Drawing.Rectangle>();
            System.Collections.Generic.List<string> ll = new System.Collections.Generic.List<string>();
            rr.Add(new System.Drawing.Rectangle(0, 0, w, h));
            ll.Add("S" + monitor + " NOT ATTACHED");
            MarkFailed(buf.bmp, rr, ll);
            lastError = "display " + monitor + " not attached";
            if (missingLoggedFor != monitor) {
                missingLoggedFor = monitor;
                LogLine("display " + monitor + " is not attached; the phone is shown a marker, not another display");
            }
            lock (qSync) {
                if (hasPending && pending != null) { freeBuf = pending; }
                pending = buf; hasPending = true;
                srcW = w; srcH = h;
                System.Threading.Monitor.Pulse(qSync);
            }
        } catch { }
    }

    static void CaptureLoop() {
        while (running) {
            if (paused || SessionLock.Stop()) { System.Threading.Thread.Sleep(120); continue; }
            // a fallback picture request counts as a reason to capture even with no stream
            if (viewersOnly && Streamer.Active() == 0 && !shotWanted) { System.Threading.Thread.Sleep(150); continue; }
            long t0 = System.Environment.TickCount;
            try {
                System.Drawing.Rectangle r = GetBounds();
                int bw = r.Width, bh = r.Height;
                // the display he picked is not attached. Never quietly capture a different
                // one: push a marked frame that names the display that is missing.
                if (bw <= 0 || bh <= 0) { MissingFrame(); System.Threading.Thread.Sleep(400); continue; }

                FrameBuf buf;
                lock (qSync) { buf = freeBuf; freeBuf = null; }

                int tw = targetW;
                if (tw <= 0 || tw > bw) { tw = bw; }
                int th = (int)System.Math.Round((double)bh * tw / bw);
                if (th < 1) { th = 1; }

                bool done = false;
                if (screenDC == System.IntPtr.Zero) { screenDC = GetDC(System.IntPtr.Zero); }
                // the primary display's DC only covers the primary display. Anything else captures
                // through a DC whose surface is exactly the rectangle asked for: that monitor's own
                // device DC, or the whole-display DC for the combined desktop. Source is then (0,0)
                // and no virtual-screen offset can go wrong.
                System.IntPtr srcDC = screenDC;
                int sx = r.X, sy = r.Y;
                bool compose = false;
                try {
                    System.Drawing.Rectangle pb = System.Windows.Forms.Screen.PrimaryScreen.Bounds;
                    bool isPrimary = (r.X == pb.X && r.Y == pb.Y && r.Width == pb.Width && r.Height == pb.Height);
                    if (!isPrimary) {
                        int m = monitor;
                        if (m <= 0) {
                            // the whole desktop is built from the displays themselves: a DC for the
                            // whole display can be smaller than the desktop on some drivers, and
                            // then everything outside the primary comes back black
                            compose = true;
                        } else {
                            // one monitor: its own DC, whose surface is exactly that monitor
                            System.IntPtr own = DevDC(SelDevice());
                            if (own != System.IntPtr.Zero) { srcDC = own; sx = 0; sy = 0; }
                            else { srcDC = System.IntPtr.Zero; }
                        }
                    }
                } catch { srcDC = screenDC; sx = r.X; sy = r.Y; }

                if (compose) {
                    try {
                        if (buf == null || buf.bmp.Width != bw || buf.bmp.Height != bh) {
                            if (buf != null) { try { if (buf.g != null) { buf.g.Dispose(); } buf.bmp.Dispose(); } catch { } }
                            buf = new FrameBuf();
                            buf.bmp = new System.Drawing.Bitmap(bw, bh, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
                            buf.g = null;
                        }
                        System.Drawing.Rectangle vs = System.Windows.Forms.SystemInformation.VirtualScreen;
                        System.Windows.Forms.Screen[] all = System.Windows.Forms.Screen.AllScreens;
                        System.Collections.Generic.List<System.Drawing.Rectangle> failed = new System.Collections.Generic.List<System.Drawing.Rectangle>();
                        System.Collections.Generic.List<string> labels = new System.Collections.Generic.List<string>();
                        using (System.Drawing.Graphics gc = System.Drawing.Graphics.FromImage(buf.bmp)) {
                            gc.CompositingMode = System.Drawing.Drawing2D.CompositingMode.SourceCopy;
                            gc.Clear(System.Drawing.Color.Black);
                            for (int si = 0; si < all.Length; si++) {
                                System.Drawing.Rectangle sb = all[si].Bounds;
                                System.Drawing.Rectangle slot = new System.Drawing.Rectangle(sb.X - vs.X, sb.Y - vs.Y, sb.Width, sb.Height);
                                if (!DisplayOk(si)) { failed.Add(slot); labels.Add("S" + (si + 1) + " NOT ATTACHED"); continue; }
                                System.IntPtr dc = DevDC(all[si].DeviceName);
                                bool blt = false;
                                if (dc != System.IntPtr.Zero) {
                                    System.IntPtr hdc = gc.GetHdc();
                                    try {
                                        blt = StretchBlt(hdc, slot.X, slot.Y, slot.Width, slot.Height, dc, 0, 0, sb.Width, sb.Height, 0x00CC0020);
                                    } finally { gc.ReleaseHdc(hdc); }
                                }
                                if (!blt) {
                                    bool noDc = (dc == System.IntPtr.Zero);
                                    SetDisplayFailed(si, noDc ? "no device context" : "the blit was refused");
                                    failed.Add(slot);
                                    labels.Add("S" + (si + 1) + (noDc ? " NO DC" : " BLIT FAILED"));
                                }
                            }
                        }
                        if (failed.Count > 0) { MarkFailed(buf.bmp, failed, labels); }
                        done = true;
                    } catch { done = false; }
                }
                if (srcDC != System.IntPtr.Zero) {
                    if (memDC == System.IntPtr.Zero) { memDC = CreateCompatibleDC(srcDC); }
                    if (memDC != System.IntPtr.Zero) {
                        // 1:1 at the display's own size; the encoder does the one downscale.
                        // HALFTONE here cost more per frame than capturing both displays.
                        int dw = bw, dh = bh;
                        if (hbmp == System.IntPtr.Zero || gdiW != dw || gdiH != dh) {
                            if (hbmp != System.IntPtr.Zero) {
                                try { SelectObject(memDC, oldBmp); DeleteObject(hbmp); } catch { }
                                hbmp = System.IntPtr.Zero;
                            }
                            hbmp = CreateCompatibleBitmap(screenDC, dw, dh);
                            if (hbmp != System.IntPtr.Zero) {
                                oldBmp = SelectObject(memDC, hbmp);
                                gdiW = dw; gdiH = dh;
                            }
                        }
                        if (hbmp != System.IntPtr.Zero) {
                            SetStretchBltMode(memDC, 3);
                            if (StretchBlt(memDC, 0, 0, dw, dh, srcDC, sx, sy, bw, bh, 0x00CC0020)) {
                                System.Drawing.Bitmap shot = System.Drawing.Image.FromHbitmap(hbmp);
                                if (buf == null) { buf = new FrameBuf(); }
                                else { try { if (buf.g != null) { buf.g.Dispose(); } buf.bmp.Dispose(); } catch { } }
                                buf.bmp = shot;
                                buf.g = null;
                                done = true;
                            }
                        }
                    }
                }

                if (!done) {
                    if (buf == null || buf.bmp.Width != bw || buf.bmp.Height != bh) {
                        if (buf != null) { try { if (buf.g != null) { buf.g.Dispose(); } buf.bmp.Dispose(); } catch { } }
                        buf = new FrameBuf();
                        buf.bmp = new System.Drawing.Bitmap(bw, bh, System.Drawing.Imaging.PixelFormat.Format32bppRgb);
                        buf.g = System.Drawing.Graphics.FromImage(buf.bmp);
                        buf.g.CompositingMode = System.Drawing.Drawing2D.CompositingMode.SourceCopy;
                    }
                    if (buf.g == null) { buf.g = System.Drawing.Graphics.FromImage(buf.bmp); }
                    buf.g.CopyFromScreen(r.X, r.Y, 0, 0, new System.Drawing.Size(bw, bh), System.Drawing.CopyPixelOperation.SourceCopy);
                }

                lock (qSync) {
                    if (hasPending && pending != null) { freeBuf = pending; }
                    pending = buf;
                    hasPending = true;
                    pendCapTick = (int)t0;
                    srcW = bw; srcH = bh;
                    missingLoggedFor = -1;
                    System.Threading.Monitor.Pulse(qSync);
                }
                capMs = System.Environment.TickCount - t0;
                int nowTick = System.Environment.TickCount;
                if (unchecked(nowTick - lastAdaptTick) >= 1000) {
                    lastAdaptTick = nowTick;
                    Adapt();
                }
                int budget = 1000 / System.Math.Max(1, maxFps);
                // 3.1.16 halved this whenever capture and encode each looked cheap on their
                // own. At 1920x1080 the two stages together cost more than the halved period,
                // so the loop stopped keeping up and the published rate fell through the
                // floor. The rate he actually gets is worth more than a few ms of latency.
                capBudget = budget;
                int wait = budget - (int)capMs;
                if (wait > 0) { System.Threading.Thread.Sleep(wait); }
                int period = System.Environment.TickCount - nowTick;
                periodMs = periodMs <= 0 ? period : (periodMs * 0.8 + period * 0.2);
            } catch (System.Exception ex) {
                lastError = ex.GetType().Name + ": " + ex.Message;
                System.Threading.Thread.Sleep(300);
            }
        }
    }

    static void EncodeLoop() {
        ImageCodecInfo jpg = null;
        ImageCodecInfo[] encs = ImageCodecInfo.GetImageEncoders();
        for (int i = 0; i < encs.Length; i++) { if (encs[i].FormatID == System.Drawing.Imaging.ImageFormat.Jpeg.Guid) { jpg = encs[i]; break; } }
        System.Drawing.Bitmap scaled = null;
        System.Drawing.Graphics gs = null;
        System.IO.MemoryStream ms = new System.IO.MemoryStream(1 << 20);
        EncoderParameters ep = new EncoderParameters(1);
        int curQ = -1;
        while (running) {
            FrameBuf src = null;
            lock (qSync) {
                if (!hasPending) { System.Threading.Monitor.Wait(qSync, 200); }
                if (hasPending) { src = pending; pending = null; hasPending = false; }
            }
            if (src == null) { continue; }
            long t0 = System.Environment.TickCount;
            try {
                int nowSkip = System.Environment.TickCount;
                if (SameAsLast(src.bmp) && (nowSkip - lastEncodeTick) < 5000) {
                    skippedFrames++;
                    lock (qSync) { if (freeBuf == null) { freeBuf = src; src = null; } }
                    if (src != null) { try { if (src.bmp != null) { src.bmp.Dispose(); } } catch { } }
                    continue;
                }
                int bw = src.bmp.Width, bh = src.bmp.Height;
                int tw = targetW, q = quality;
                int ow = bw, oh = bh;
                System.Drawing.Bitmap use = src.bmp;
                if (tw > 0 && bw > tw) {
                    ow = tw;
                    oh = (int)System.Math.Round((double)bh * tw / bw);
                    if (oh < 1) { oh = 1; }
                    if (scaled == null || scaled.Width != ow || scaled.Height != oh) {
                        if (gs != null) { gs.Dispose(); }
                        if (scaled != null) { scaled.Dispose(); }
                        scaled = new System.Drawing.Bitmap(ow, oh, System.Drawing.Imaging.PixelFormat.Format24bppRgb);
                        gs = System.Drawing.Graphics.FromImage(scaled);
                        bool bigShrink = (bw - ow) > (ow / 4);
                        gs.InterpolationMode = bigShrink
                            ? System.Drawing.Drawing2D.InterpolationMode.HighQualityBicubic
                            : System.Drawing.Drawing2D.InterpolationMode.Bilinear;
                        gs.PixelOffsetMode = System.Drawing.Drawing2D.PixelOffsetMode.HighQuality;
                        gs.PixelOffsetMode = System.Drawing.Drawing2D.PixelOffsetMode.HighSpeed;
                        gs.CompositingMode = System.Drawing.Drawing2D.CompositingMode.SourceCopy;
                    }
                    gs.DrawImage(src.bmp, 0, 0, ow, oh);
                    use = scaled;
                }
                if (q != curQ) {
                    ep.Param[0] = new System.Drawing.Imaging.EncoderParameter(System.Drawing.Imaging.Encoder.Quality, (long)q);
                    curQ = q;
                }
                ms.SetLength(0);
                use.Save(ms, jpg, ep);
                byte[] bytes = ms.ToArray();
                frameCapTick = pendCapTick;
                framePubTick = System.Environment.TickCount;
                FrameStore.Publish(bytes);
                CapClock.Published();
                frameW = ow; frameH = oh; frameNo++;
                lastFrameTick = System.Environment.TickCount;
                lastEncodeTick = System.Environment.TickCount;
                encMs = System.Environment.TickCount - t0;

                int now = System.Environment.TickCount;
                if (fpsWindowStart == 0) { fpsWindowStart = now; fpsWindowCount = 0; }
                fpsWindowCount++;
                if (now - fpsWindowStart >= 1000) {
                    fps = System.Math.Round(fpsWindowCount * 1000.0 / (now - fpsWindowStart), 1);
                    fpsWindowStart = now;
                    fpsWindowCount = 0;
                }
            } catch (System.Exception ex) {
                lastError = ex.GetType().Name + ": " + ex.Message;
            } finally {
                lock (qSync) {
                    if (freeBuf == null) { freeBuf = src; }
                }
            }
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
            string rest = "";
            if (ln.Length > 1) { rest = ln.Substring(1).Trim(); }
            bool drives = (c == 'm' || c == 'b' || c == 'w' || c == 'k' || c == 't' || c == 'c');
            if (drives && !PhoneCast.Sharing()) { Reply(s, "ERR no_share\n"); return; }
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
                if (act != "down" && act != "up") { Reply(s, "ERR button\n"); return; }
                string nb = Input.NormButton(btn);
                if (nb == null) { Reply(s, "ERR button " + btn + "\n"); return; }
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
                if (sub != "up" && sub != "down" && sub != "mute") { Reply(s, "ERR volume " + sub + "\n"); return; }
                string vv = Input.Volume(sub);
                Reply(s, "V {" + vv + "}\n");
            } else if (c == 'G') {
                // the same function the HTTP route uses, so the two can never disagree
                string sub = rest.ToLowerInvariant();
                string act = null;
                if (sub == "k" || sub == "lock") { act = "lock"; }
                else if (sub == "r" || sub == "restart") { act = "restart"; }
                else if (sub == "o" || sub == "off" || sub == "shutdown") { act = "shutdown"; }
                if (act == null) {
                    CtlLogC.Write("ctl G " + rest + " ERR power");
                    Reply(s, "ERR power " + sub + "\n");
                    return;
                }
                string res = "fail:exec";
                try { res = Power.Run(act, 1200); } catch { }
                CtlLogC.Write("ctl G " + act + " -> " + res);
                Reply(s, "P " + res + "\n");
            } else {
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

    static string Payload(string oneIp) {
        return "{\"app\":\"ScreenLink\",\"name\":\"" + Esc(nm) + "\",\"ip\":\"" + Esc(oneIp) +
               "\",\"port\":" + httpPort + ",\"code\":\"" + Esc(code) + "\"}";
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
                                for (int m = 0; m < 4; m++) { b[m] = (byte)(ab[m] | (~mb[m] & 0xFF)); }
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
                    CtlLogC.Write("beacon -> " + (where.Length > 0 ? where : "no interface") + " port " + port +
                                  " sent=" + sent + (err.Length > 0 ? (" err=" + err) : ""));
                }
            } catch { }
            System.Threading.Thread.Sleep(1000);
        }
    }
}

public static class Marker {

    static readonly System.Collections.Generic.Dictionary<char, string> Font = Build();

    static System.Collections.Generic.Dictionary<char, string> Build() {
        System.Collections.Generic.Dictionary<char, string> f = new System.Collections.Generic.Dictionary<char, string>();
        f['A'] = "111101111101101"; f['B'] = "110101110101110"; f['C'] = "111100100100111";
        f['D'] = "110101101101110"; f['E'] = "111100111100111"; f['F'] = "111100111100100";
        f['G'] = "111100101101111"; f['H'] = "101101111101101"; f['I'] = "111010010010111";
        f['J'] = "001001001101111"; f['K'] = "101101110101101"; f['L'] = "100100100100111";
        f['M'] = "101111111101101"; f['N'] = "101111111111101"; f['O'] = "111101101101111";
        f['P'] = "111101111100100"; f['Q'] = "111101101111001"; f['R'] = "111101111110101";
        f['S'] = "111100111001111"; f['T'] = "111010010010010"; f['U'] = "101101101101111";
        f['V'] = "101101101101010"; f['W'] = "101101111111101"; f['X'] = "101101010101101";
        f['Y'] = "101101010010010"; f['Z'] = "111001010100111";
        f['0'] = "111101101101111"; f['1'] = "010110010010111"; f['2'] = "111001111100111";
        f['3'] = "111001111001111"; f['4'] = "101101111001001"; f['5'] = "111100111001111";
        f['6'] = "111100111101111"; f['7'] = "111001001001001"; f['8'] = "111101111101111";
        f['9'] = "111101111001111"; f[' '] = "000000000000000"; f['-'] = "000000111000000";
        f[':'] = "000010000010000"; f['.'] = "000000000000010"; f['/'] = "001001010100100";
        return f;
    }

    public static void Fill(byte[] px, int stride, int width, int height, int x, int y, int w, int h, string label) {
        if (px == null || stride <= 0 || width <= 0 || height <= 0) { return; }
        int x0 = x < 0 ? 0 : x;
        int y0 = y < 0 ? 0 : y;
        int x1 = x + w; if (x1 > width) { x1 = width; }
        int y1 = y + h; if (y1 > height) { y1 = height; }
        if (x1 <= x0 || y1 <= y0) { return; }

        for (int yy = y0; yy < y1; yy++) {
            int row = yy * stride;
            for (int xx = x0; xx < x1; xx++) {
                int i = row + xx * 4;
                if (i + 3 >= px.Length) { continue; }
                bool border = (xx < x0 + 5) || (xx >= x1 - 5) || (yy < y0 + 5) || (yy >= y1 - 5);
                if (border) { Set(px, i, 60, 60, 240); }
                else {
                    int band = ((xx + yy) / 26) & 1;
                    if (band == 0) { Set(px, i, 40, 40, 130); } else { Set(px, i, 22, 16, 34); }
                }
            }
        }
        if (label != null && label.Length > 0) { Text(px, stride, width, height, x0, y0, x1, y1, label); }
    }

    static void Set(byte[] px, int i, byte b, byte g, byte r) {
        px[i] = b; px[i + 1] = g; px[i + 2] = r; px[i + 3] = 255;
    }

    // 3x5 glyphs, scaled to fit the slot width, drawn centred on a dark plate so it reads
    static void Text(byte[] px, int stride, int width, int height, int x0, int y0, int x1, int y1, string s) {
        s = s.ToUpperInvariant();
        int n = s.Length;
        int cellW = 4, cellH = 6;           // glyph plus one column/row of gap
        int avail = (x1 - x0) - 24;
        int scale = avail / (n * cellW);
        if (scale < 1) { scale = 1; }
        int maxScaleH = ((y1 - y0) - 24) / cellH;
        if (maxScaleH < scale) { scale = maxScaleH; }
        if (scale > 14) { scale = 14; }
        if (scale < 1) { scale = 1; }
        int tw = n * cellW * scale;
        int th = cellH * scale;
        int tx = x0 + ((x1 - x0) - tw) / 2;
        int ty = y0 + ((y1 - y0) - th) / 2;

        // plate behind the text
        int pad = 6 * scale;
        for (int yy = ty - pad; yy < ty + th + pad; yy++) {
            if (yy < y0 || yy >= y1) { continue; }
            for (int xx = tx - pad; xx < tx + tw + pad; xx++) {
                if (xx < x0 || xx >= x1) { continue; }
                int i = yy * stride + xx * 4;
                if (i + 3 >= px.Length) { continue; }
                Set(px, i, 8, 6, 12);
            }
        }

        for (int ci = 0; ci < n; ci++) {
            string bits;
            if (!Font.TryGetValue(s[ci], out bits)) { bits = Font['-']; }
            int gx = tx + ci * cellW * scale;
            for (int ry = 0; ry < 5; ry++) {
                for (int rx = 0; rx < 3; rx++) {
                    if (bits[ry * 3 + rx] != '1') { continue; }
                    for (int sy = 0; sy < scale; sy++) {
                        for (int sx = 0; sx < scale; sx++) {
                            int xx = gx + rx * scale + sx;
                            int yy = ty + ry * scale + sy;
                            if (xx < x0 || xx >= x1 || yy < y0 || yy >= y1) { continue; }
                            int i = yy * stride + xx * 4;
                            if (i + 3 >= px.Length) { continue; }
                            Set(px, i, 235, 235, 245);
                        }
                    }
                }
            }
        }
    }
}

'@
  try {
    Add-Type -TypeDefinition $cs -ReferencedAssemblies 'System.Drawing','System.Windows.Forms' -ErrorAction Stop
    [CaptureService]::LogPath = (Join-Path $PSScriptRoot 'screenlink.log')
    # control, gate and audio lines go to the same file as everything else
    $script:logPath = Join-Path $PSScriptRoot 'screenlink.log'
    try { [CtlLogC]::Path = $script:logPath } catch { }
    [CaptureService]::MakeDpiAware()
    [CaptureService]::Start()
    try { [PhoneCast]::Start(8732) } catch { Write-Host ("  phone receiver: " + $_.Exception.Message) -ForegroundColor Yellow }
  } catch {
    Write-Host ""
    Write-Host "  Could not start screen capture on this PC." -ForegroundColor Red
    Write-Host ("  " + $_.Exception.Message) -ForegroundColor Red
    Write-Host "  Send a screenshot of this window to Instinct." -ForegroundColor Yellow
    Read-Host "  Press Enter to close"
    exit 1
  }
}

function Get-Frame([int]$maxW, [int]$q) {
  if ($script:TestMode) {
    $p = Join-Path $PSScriptRoot 'test.jpg'
    if (Test-Path $p) { return [IO.File]::ReadAllBytes($p) }
    return [byte[]](0)
  }
  return [CaptureService]::Latest()
}

function Send-Bytes($stream, [string]$status, [string]$ctype, [byte[]]$bytes, [string]$extra) {
  $h = "HTTP/1.1 $status`r`nContent-Type: $ctype`r`nContent-Length: $($bytes.Length)`r`nCache-Control: no-store, no-cache`r`nPragma: no-cache`r`nConnection: close`r`n$extra`r`n"
  $hb = [Text.Encoding]::ASCII.GetBytes($h)
  $stream.Write($hb, 0, $hb.Length)
  if ($bytes.Length -gt 0) { $stream.Write($bytes, 0, $bytes.Length) }
  $stream.Flush()
}

function Send-Text($stream, [string]$status, [string]$ctype, [string]$text, [string]$extra) {
  Send-Bytes $stream $status $ctype ([Text.Encoding]::UTF8.GetBytes($text)) $extra
}

$listener = $null
for ($p = $Port; $p -lt ($Port + 12); $p++) {
  try {
    $l = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Any, $p)
    $l.Start()
    $listener = $l
    $Port = $p
    break
  } catch { }
}
if ($null -eq $listener) { Write-Host "Could not open a port. Close other programs and try again." -ForegroundColor Red; Read-Host "Press Enter"; exit 1 }

$token = [guid]::NewGuid().ToString('N').Substring(0, 10)
$statePath = Join-Path $PSScriptRoot 'state.json'
# the log file exists from the start, not only once the capture is up: a control line
# written before that is still a line we need
$script:logPath = Join-Path $PSScriptRoot 'screenlink.log'
$mode = 'saved'
$script:langCode = 'ar'
$script:qual = 'mid'
$script:monPref = 1
$script:auto = $false
$script:hidden = $false
$script:theme = 'dark'
$script:acc = 'amber'
# fixed: the code stays and a device that paired before keeps coming back on its own.
# rotating: the code changes after every session and the pair key dies with it, so the
# phone has to be given the new code again. Default is fixed, which is today's behaviour.
$script:codeMode = 'fixed'
# the picture size only follows the saved value once something actually chose it; until
# then it is the default, so a value an older build wrote cannot raise the cost by itself
$script:qWidth = 960
$script:qLevel = 50
$script:qUserSet = $false
$script:diagHw = ''
$script:diagEnd = ''
$savedToken = ''
$pairKey = ''
if (Test-Path -LiteralPath $statePath) {
  try {
    $st = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
    if ($st.mode -eq 'saved' -or $st.mode -eq 'session') { $mode = [string]$st.mode }
    if ($st.token) { $savedToken = [string]$st.token }
    if ($st.pair) { $pairKey = [string]$st.pair }
    if ($st.lang -eq 'en') { $script:langCode = 'en' }
    if ($st.q -eq 'high' -or $st.q -eq 'mid' -or $st.q -eq 'low') { $script:qual = [string]$st.q }
    if ($st.mon -and [int]$st.mon -ge 1) { $script:monPref = [int]$st.mon }
    if ($st.dir) { $script:savedDir = [string]$st.dir }
    if ($st.auto -eq 1 -or $st.auto -eq $true) { $script:auto = $true }
    if ($st.hidden -eq 1 -or $st.hidden -eq $true) { $script:hidden = $true }
    if ($st.theme -eq 'light') { $script:theme = 'light' }
    if ($st.acc) { $script:acc = [string]$st.acc }
    if ($st.codemode -eq 'rotating') { $script:codeMode = 'rotating' }
    if ($st.qset -eq 1) {
      $script:qUserSet = $true
      if ($st.qw -and [int]$st.qw -ge 320 -and [int]$st.qw -le 3840) { $script:qWidth = [int]$st.qw }
      if ($st.qq -and [int]$st.qq -ge 20 -and [int]$st.qq -le 95) { $script:qLevel = [int]$st.qq }
    }
  } catch { }
}
if ($mode -eq 'saved' -and $savedToken.Length -ge 4) { $token = $savedToken }
if ($pairKey.Length -lt 16) { $pairKey = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N').Substring(0, 8) }

# one place makes a code live: the token, the pair key when rotating, the URL, the casts
# that answer on the other ports, and the saved state. Nothing else writes the token.
function New-Code {
  # no 0/O/1/I: he reads this off a screen and types it on a phone
  $al = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
  $b = New-Object byte[] 8
  try {
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $rng.GetBytes($b)
  } catch {
    for ($i = 0; $i -lt 8; $i++) { $b[$i] = [byte]([Environment]::TickCount -shr ($i % 4)) }
  }
  $o = ''
  for ($i = 0; $i -lt 8; $i++) { $o = $o + $al[([int]$b[$i] % $al.Length)] }
  return $o
}
function Rotate-Code {
  $prev = $script:token
  $script:token = New-Code
  $script:mode = 'saved'
  if ($script:codeMode -eq 'rotating') {
    $script:pairKey = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N').Substring(0, 8)
  }
  if ($script:lanIps.Count -gt 0) { $script:lanUrl = 'http://' + $script:lanIps[0] + ':' + $Port + '/' + $script:token }
  if (-not $script:TestMode) { try { [CtlCast]::SetCode($script:token) } catch { }; try { [PhoneCast]::SetCode($script:token) } catch { }; try { [Beacon]::SetCode($script:token) } catch { } }
  $script:lastRotTick = [Environment]::TickCount
  try { Save-State | Out-Null } catch { }
  return $prev
}
# A session is live while the phone is watching, sharing its own screen, or has asked for
# anything in the last 15 seconds. When it stops being live, rotating mode takes a new code.
# This runs at the top of every request, before the code is checked, so the first request
# after the phone goes away is the one that finds the code already changed.
function Check-Session {
  # fixed mode has nothing to watch: the idle request path stops at this line
  if ($script:codeMode -ne 'rotating') { return }
  try { Phone-Flush } catch { }
  try {
    $now = [Environment]::TickCount
    $live = $false
    try { if ([PhoneCast]::Conns() -gt 0) { $live = $true } } catch { }
    try { if ([Streamer]::Active() -gt 0) { $live = $true } } catch { }
    if (-not $live -and $script:lastLanTick -ne 0 -and ([long]$now - [long]$script:lastLanTick) -lt 15000) { $live = $true }
    if ($live) { $script:sessHad = $true; return }
    if (-not $script:sessHad) { return }
    if ($script:codeMode -eq 'rotating' -and ($script:lastRotTick -eq 0 -or ([long]$now - [long]$script:lastRotTick) -gt 5000)) {
      $oldc = Rotate-Code
      try { Log-Ctl ('code rotated after a session: ' + $oldc + ' -> ' + $script:token) } catch { }
    }
    $script:sessHad = $false
  } catch { }
}
$script:lastLanTick = 0
$script:lastRotTick = 0
$script:sessHad = $false

# Text the PC page sends to the phone used to exist only as one write on the control
# socket: no phone connected meant the text was gone, and the page never said so. Now it
# is kept for two minutes (ten lines at most) and goes out the moment the phone connects.
$script:phoneOut = New-Object System.Collections.ArrayList
$script:phoneOutId = 0
function Phone-Queue {
  param([string]$line)
  try {
    $now = [Environment]::TickCount
    $keep = New-Object System.Collections.ArrayList
    foreach ($q in $script:phoneOut) { if (([long]$now - [long]$q.t) -lt 120000) { [void]$keep.Add($q) } }
    $script:phoneOut = $keep
    while ($script:phoneOut.Count -ge 10) { $script:phoneOut.RemoveAt(0) }
    $script:phoneOutId = $script:phoneOutId + 1
    [void]$script:phoneOut.Add(@{ id = $script:phoneOutId; line = $line; t = $now })
    return $script:phoneOutId
  } catch { return 0 }
}
function Phone-Flush {
  try {
    if ($script:phoneOut.Count -eq 0) { return }
    if (-not [CtlCast]::HasClient()) { return }
    $now = [Environment]::TickCount
    $left = New-Object System.Collections.ArrayList
    foreach ($q in $script:phoneOut) {
      if (([long]$now - [long]$q.t) -ge 120000) { continue }
      $ok = $false
      try { $ok = [CtlCast]::Send($q.line) } catch { $ok = $false }
      if (-not $ok) { [void]$left.Add($q) }
    }
    $script:phoneOut = $left
  } catch { }
}
$script:stateOk = $true
$script:watchOn = $false
$script:watchTick = 0
function Get-AutoStart {
  try {
    $k = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $false)
    if ($null -eq $k) { return $false }
    return ($null -ne $k.GetValue('ScreenLink'))
  } catch { return $false }
}
function Set-AutoStart {
  param([bool]$on, [bool]$hidden)
  try {
    $k = [Microsoft.Win32.Registry]::CurrentUser.OpenSubKey('Software\Microsoft\Windows\CurrentVersion\Run', $true)
    if ($null -eq $k) { return $false }
    if ($on) {
      $ps = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
      $cmd = '"' + $ps + '" -NoProfile -ExecutionPolicy Bypass'
      if ($hidden) { $cmd = $cmd + ' -WindowStyle Hidden' }
      $cmd = $cmd + ' -File "' + (Join-Path $PSScriptRoot 'server.ps1') + '"'
      $k.SetValue('ScreenLink', $cmd)
    } else { $k.DeleteValue('ScreenLink', $false) }
    return $true
  } catch { return $false }
}
function Test-Writable {
  param([string]$dir)
  try {
    if (-not (Test-Path -LiteralPath $dir)) { New-Item -ItemType Directory -Path $dir -Force | Out-Null }
    $probe = Join-Path $dir '.sl-write-test'
    [IO.File]::WriteAllText($probe, 'ok')
    $back = [IO.File]::ReadAllText($probe)
    Remove-Item -LiteralPath $probe -Force -ErrorAction SilentlyContinue
    return ($back -eq 'ok')
  } catch { return $false }
}
function Apply-Settings {
  try { if (-not $script:TestMode) { [CaptureService]::SetMonitor($script:monPref) } } catch { }
  try {
    if (-not $script:TestMode) {
      $w = 960; $q = 50
      if ($script:qual -eq 'high') { $w = 1280; $q = 60 }
      elseif ($script:qual -eq 'low') { $w = 640; $q = 45 }
      [CaptureService]::SetQuality($w, $q)
    }
  } catch { }
}
function Norm-Button {
  param([string]$raw)
  $v = ''
  if ($null -ne $raw) { $v = ([string]$raw).Trim().ToLowerInvariant() }
  if ($v -eq '') { return $null }
  if (@('right','r','2','0x8','0x0008','mouseeventf_rightdown','mouseeventf_rightup') -contains $v) { return 'right' }
  if (@('left','l','1','0x2','0x0002','mouseeventf_leftdown','mouseeventf_leftup') -contains $v) { return 'left' }
  if (@('middle','m','3','0x4','0x0004','0x20','0x0020','mouseeventf_middledown','mouseeventf_middleup') -contains $v) { return 'middle' }
  return $null
}
# ONE place decides whether control is obeyed, and ONE line changes the rule.
# Today: the phone must be connected to this PC - watching the picture (a live viewer on
# the stream) or sharing its own screen (a live connection on the phone-cast port).
# $script:gateShareOnly = $true goes back to the older rule, where only the share counts.
$script:gateShareOnly = $false

function Gate-Open {
  try {
    if ($script:gateShareOnly) { return [PhoneCast]::Sharing() }
    if ([PhoneCast]::Conns() -gt 0) { return $true }
    if ([Streamer]::Active() -gt 0) { return $true }
  } catch { }
  return $false
}

function Gate-Why {
  $a = 'conns=' + [PhoneCast]::Conns() + ' frameAge=' + [PhoneCast]::FrameAgeMs() + ' viewers=' + [Streamer]::Active()
  if ($script:gateShareOnly) { return 'shareOnly ' + $a }
  return $a
}

function Log-Ctl {
  param([string]$m)
  $line = (Get-Date).ToString('yyyy-MM-dd HH:mm:ss') + '  ' + $m
  try { if ($script:logPath) { Add-Content -LiteralPath $script:logPath -Value $line -Encoding UTF8 } } catch { }
  try { Write-Host ('  ' + $m) -ForegroundColor DarkGray } catch { }
}

# a stream of commands: written at once the first time, then at most one line a second
function Log-CtlTick {
  param([string]$key, [string]$m)
  if (-not $script:logTicks) { $script:logTicks = @{}; $script:logSkip = @{}; $script:logLast = @{} }
  $now = [Environment]::TickCount
  if (-not $script:logTicks.ContainsKey($key)) {
    $script:logTicks[$key] = $now
    $script:logSkip[$key] = 0
    $script:logLast[$key] = $m
    Log-Ctl $m
    return
  }
  $t = [int]$script:logTicks[$key]
  $d = $now - $t
  if ($d -lt 0) { $d = $d + 2147483647 }
  if ($d -lt 1000) {
    $script:logSkip[$key] = [int]$script:logSkip[$key] + 1
    $script:logLast[$key] = $m
    return
  }
  $extra = ''
  $c = [int]$script:logSkip[$key]
  if ($c -gt 0) { $extra = '   [+' + $c + ' more, last: ' + $script:logLast[$key] + ']' }
  $script:logTicks[$key] = $now
  $script:logSkip[$key] = 0
  $script:logLast[$key] = $m
  Log-Ctl ($m + $extra)
}

function Control-Ok {
  if ($script:TestMode) { return $true }
  return (Gate-Open)
}
function Settings-Json {
  param([bool]$saved, [bool]$dirOk, [bool]$fell)
  $dr = ([string]$shareDir).Replace('\', '\\').Replace('"', '\"')
  $sv = 'false'; if ($saved) { $sv = 'true' }
  $dv = 'false'; if ($dirOk) { $dv = 'true' }
  $fv = 'false'; if ($fell) { $fv = 'true' }
  $av = 'false'; if ($script:auto) { $av = 'true' }
  $hv = 'false'; if ($script:hidden) { $hv = 'true' }
  $lg = 'ar'; if ($script:langCode -eq 'en') { $lg = 'en' }
  return '{"ok":true,"saved":' + $sv + ',"lang":"' + $lg + '","q":"' + $script:qual + '","mon":' + $script:monPref + ',"dir":"' + $dr + '","dirOk":' + $dv + ',"fellBack":' + $fv + ',"auto":' + $av + ',"hidden":' + $hv + ',"theme":"' + $script:theme + '","acc":"' + $script:acc + '"}'
}
function Save-State {
  # write it, then read it back: a save that quietly failed means the code he set is
  # gone after the next start and the phone is locked out with no explanation
  try {
    $t = ''
    if ($mode -eq 'saved') { $t = $token }
    $lg = 'ar'
    if ($script:langCode -eq 'en') { $lg = 'en' }
    $q = 'mid'
    if ($script:qual -eq 'high' -or $script:qual -eq 'low') { $q = $script:qual }
    $au = 0; if ($script:auto) { $au = 1 }
    $hi = 0; if ($script:hidden) { $hi = 1 }
    $dr = [string]$shareDir
    $dr = $dr.Replace('\', '\\').Replace('"', '\"')
    $th = 'dark'; if ($script:theme -eq 'light') { $th = 'light' }
    $ac = [string]$script:acc
    $o = '{"mode":"' + $mode + '","token":"' + $t + '","pair":"' + $pairKey + '","codemode":"' + $script:codeMode + '","qset":' + $(if ($script:qUserSet) { 1 } else { 0 }) + ',"qw":' + $script:qWidth + ',"qq":' + $script:qLevel + ',"lang":"' + $lg + '","q":"' + $q + '","mon":' + $script:monPref + ',"dir":"' + $dr + '","auto":' + $au + ',"hidden":' + $hi + ',"theme":"' + $th + '","acc":"' + $ac + '"}'
    [IO.File]::WriteAllText($statePath, $o, (New-Object System.Text.UTF8Encoding($false)))
    $back = [IO.File]::ReadAllText($statePath)
    $script:stateOk = ($back -eq $o)
    return $script:stateOk
  } catch {
    $script:stateOk = $false
    return $false
  }
}
Save-State
try { $script:auto = Get-AutoStart } catch { }
try { Apply-Settings } catch { }
if (-not $script:TestMode) {
  try {
    $script:ctlUp = [CtlCast]::Start(8733, $token)
    if (-not $script:ctlUp) { Write-Host "  control socket: port 8733 is busy - taps, keys and the volume buttons will not work" -ForegroundColor Yellow }
    try { [PhoneCast]::SetCode($token) } catch { }
    try { [ClipWatch]::Start() } catch { Write-Host ("  clipboard watch: " + $_.Exception.Message) -ForegroundColor Yellow }
  } catch { Write-Host ("  control socket: " + $_.Exception.Message) -ForegroundColor Yellow }
}
$shareDir = Join-Path ([Environment]::GetFolderPath('UserProfile')) 'Downloads\ScreenLink'
if ($script:TestMode) { $shareDir = '/tmp/screenlink-share' }
# a folder he chose wins over the default, and the state is read before this line runs
if ($script:savedDir -and ([string]$script:savedDir).Length -gt 0) { $shareDir = [string]$script:savedDir }
if (-not (Test-Path $shareDir)) { New-Item -ItemType Directory -Path $shareDir -Force | Out-Null }

$script:lanCheckTick = 0
$script:lanChanged = 0
$script:ctlUp = $true
$script:beaconUp = $true

function Route-Ip {
  try {
    $so = New-Object System.Net.Sockets.Socket([System.Net.Sockets.AddressFamily]::InterNetwork, [System.Net.Sockets.SocketType]::Dgram, [System.Net.Sockets.ProtocolType]::Udp)
    $so.Connect('8.8.8.8', 53)
    $a = $so.LocalEndPoint.Address.ToString()
    $so.Close()
    return $a
  } catch { return '' }
}

# Sleep, wake, a DHCP lease, a different WiFi: the address changes and the QR on screen,
# the beacon and the tray all go stale while the program looks healthy. Checked at most
# every 10 s, on any request, so there is no extra thread to keep alive and the PC page
# picks it up on its own 4 s refresh.
function Maybe-Redetect {
  if ($script:TestMode) { return }
  $now = [Environment]::TickCount
  if ($script:lanCheckTick -ne 0) {
    $el = [int]($now - $script:lanCheckTick)
    if ($el -ge 0 -and $el -lt 10000) { return }
  }
  $script:lanCheckTick = $now
  try {
    $ip = Route-Ip
    if (-not $ip) { return }
    $was = ''
    if ($script:lanIps.Count -gt 0) { $was = $script:lanIps[0] }
    if ($ip -eq $was) { return }
    if ($script:lanIps.Count -eq 0) { $script:lanIps.Add($ip) } else { $script:lanIps[0] = $ip }
    $script:lanUrl = 'http://' + $script:lanIps[0] + ':' + $Port + '/' + $token
    $script:lanChanged++
    try { [Beacon]::SetIp($ip) } catch { }
    if (-not $was) { $was = '(none)' }
    Write-Host ('  address changed: ' + $was + ' -> ' + $ip + '   now ' + $script:lanUrl) -ForegroundColor Yellow
  } catch { }
}

function Read-BodyText($stream, [byte[]]$leftover, $headers, [int]$max) {
  $len = 0
  if ($headers['content-length']) { try { $len = [int]$headers['content-length'] } catch { } }
  if ($len -le 0) { return '' }
  if ($len -gt $max) { $len = $max }
  $ms = New-Object System.IO.MemoryStream
  try {
    if ($leftover.Length -gt 0) {
      $n0 = [Math]::Min($leftover.Length, $len)
      $ms.Write($leftover, 0, $n0)
    }
    $buf = New-Object byte[] 4096
    while ($ms.Length -lt $len) {
      $want = [int][Math]::Min([long]$buf.Length, ($len - $ms.Length))
      $n = $stream.Read($buf, 0, $want)
      if ($n -le 0) { break }
      $ms.Write($buf, 0, $n)
    }
    return [Text.Encoding]::UTF8.GetString($ms.ToArray())
  } finally { $ms.Close() }
}

function Clean-Name([string]$n) {
  try { $n = [System.Uri]::UnescapeDataString($n) } catch { }
  $n = [IO.Path]::GetFileName($n)
  foreach ($c in [IO.Path]::GetInvalidFileNameChars()) { $n = $n.Replace([string]$c, '_') }
  if ([string]::IsNullOrWhiteSpace($n)) { $n = 'file' }
  if ($n.Length -gt 120) { $n = $n.Substring(0, 120) }
  return $n
}

function Get-FreeName([string]$dir, [string]$name) {
  $base = [IO.Path]::GetFileNameWithoutExtension($name)
  $ext = [IO.Path]::GetExtension($name)
  $cand = $name
  $i = 1
  while (Test-Path (Join-Path $dir $cand)) { $cand = $base + ' (' + $i + ')' + $ext; $i++ }
  return $cand
}

function Get-Mime([string]$n) {
  $map = @{ '.jpg'='image/jpeg'; '.jpeg'='image/jpeg'; '.png'='image/png'; '.gif'='image/gif'; '.webp'='image/webp';
            '.mp4'='video/mp4'; '.mov'='video/quicktime'; '.mkv'='video/x-matroska'; '.webm'='video/webm';
            '.mp3'='audio/mpeg'; '.m4a'='audio/mp4'; '.wav'='audio/wav'; '.pdf'='application/pdf';
            '.txt'='text/plain; charset=utf-8'; '.zip'='application/zip' }
  $e = [IO.Path]::GetExtension($n).ToLower()
  if ($map.ContainsKey($e)) { return $map[$e] }
  return 'application/octet-stream'
}

function Send-Headers($stream, [string]$status, [string]$ctype, [long]$len, [string]$extra) {
  $h = "HTTP/1.1 $status`r`nContent-Type: $ctype`r`nContent-Length: $len`r`nCache-Control: no-store`r`nConnection: close`r`n$extra`r`n"
  $hb = [Text.Encoding]::ASCII.GetBytes($h)
  $stream.Write($hb, 0, $hb.Length)
}

function Send-FileStream($stream, [string]$path, [string]$ctype, [string]$dispName) {
  $fs = [IO.File]::Open($path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::ReadWrite)
  try {
    $disp = 'attachment; filename="' + ($dispName -replace '[^\x20-\x7E]', '_') + '"'
    Send-Headers $stream '200 OK' $ctype $fs.Length ("Content-Disposition: " + $disp + "`r`n")
    $buf = New-Object byte[] 65536
    while (($n = $fs.Read($buf, 0, $buf.Length)) -gt 0) { $stream.Write($buf, 0, $n) }
    $stream.Flush()
  } finally { $fs.Close() }
}

$script:rxWhy = ''
function Receive-ToFile($stream, [byte[]]$leftover, [long]$len, [string]$path) {
  # returns how many bytes actually reached the file; $script:rxWhy says what went
  # wrong. A short read, a full disk and a dropped connection all end up here as a
  # count that does not match the declared length.
  $script:rxWhy = ''
  $fs = $null
  $written = 0
  try {
    $fs = [IO.File]::Open($path, [IO.FileMode]::CreateNew, [IO.FileAccess]::Write)
    if ($leftover.Length -gt 0) {
      $n = [Math]::Min([long]$leftover.Length, $len)
      $fs.Write($leftover, 0, [int]$n)
      $written = $n
    }
    $buf = New-Object byte[] 65536
    while ($written -lt $len) {
      $want = [int][Math]::Min([long]$buf.Length, ($len - $written))
      $n = $stream.Read($buf, 0, $want)
      if ($n -le 0) { $script:rxWhy = 'short'; break }
      $fs.Write($buf, 0, $n)
      $written += $n
    }
    $fs.Flush($true)
  } catch {
    $m = ('' + $_.Exception.Message).ToLower()
    if ($m.Contains('space') -or $m.Contains('disk')) { $script:rxWhy = 'disk' } else { $script:rxWhy = 'short' }
    if ($written -le 0) { $script:rxWhy = 'write' }
  } finally { try { if ($fs) { $fs.Close() } } catch { } }
  return $written
}

$sig = @{ offer = $null; answer = $null; pcCand = @(); phoneCand = @() }

function Fix-Cand([string]$txt, [string]$ip) {
  if ([string]::IsNullOrWhiteSpace($txt) -or [string]::IsNullOrWhiteSpace($ip)) { return $txt }
  $rx = [regex]'(candidate:\S+\s+\d+\s+\w+\s+\d+\s+)[A-Za-z0-9\-\.]+\.local(\s+\d+\s+typ\s+\w+)'
  return $rx.Replace($txt, ('${1}' + $ip + '${2}'))
}

function Read-Body($stream, [byte[]]$leftover, [long]$len) {
  $ms = New-Object System.IO.MemoryStream
  if ($leftover.Length -gt 0) {
    $n = [Math]::Min([long]$leftover.Length, $len)
    $ms.Write($leftover, 0, [int]$n)
  }
  $buf = New-Object byte[] 8192
  while ($ms.Length -lt $len) {
    $want = [int][Math]::Min([long]$buf.Length, ($len - $ms.Length))
    $n = $stream.Read($buf, 0, $want)
    if ($n -le 0) { break }
    $ms.Write($buf, 0, $n)
  }
  return [Text.Encoding]::UTF8.GetString($ms.ToArray())
}

$lanIps = @()
try {
  $s = New-Object System.Net.Sockets.Socket([System.Net.Sockets.AddressFamily]::InterNetwork, [System.Net.Sockets.SocketType]::Dgram, [System.Net.Sockets.ProtocolType]::Udp)
  $s.Connect('8.8.8.8', 53)
  $lanIps += $s.LocalEndPoint.Address.ToString()
  $s.Close()
} catch { }
try {
  foreach ($a in [System.Net.Dns]::GetHostAddresses([System.Net.Dns]::GetHostName())) {
    if ($a.AddressFamily -eq 'InterNetwork' -and $a.ToString() -notlike '127.*' -and $a.ToString() -notlike '169.254.*' -and $lanIps -notcontains $a.ToString()) { $lanIps += $a.ToString() }
  }
} catch { }

$lanUrl = ''
if ($lanIps.Count -gt 0) { $lanUrl = 'http://' + $lanIps[0] + ':' + $Port + '/' + $token }

if (-not $script:TestMode) {
  try {
    $bip = ''
    if ($lanIps.Count -gt 0) { $bip = $lanIps[0] }
    $script:beaconUp = [Beacon]::Start(8734, [Environment]::MachineName, $Port)
    try { [Beacon]::SetCode($token) } catch { }
    if (-not $script:beaconUp) { Write-Host "  discovery beacon 8734 could not start - the phone has to be given the address by hand" -ForegroundColor Yellow }
  } catch { Write-Host ("  discovery beacon: " + $_.Exception.Message) -ForegroundColor Yellow }
}

Write-Host ""
Write-Host "  ===============================================" -ForegroundColor Cyan
Write-Host "   ScreenLink is running" -ForegroundColor Cyan
Write-Host "  ===============================================" -ForegroundColor Cyan
Write-Host ""
Write-Host "   Open this on your phone (same WiFi):" -ForegroundColor Yellow
foreach ($ip in $lanIps) { Write-Host ("      http://" + $ip + ":" + $Port + "/" + $token) -ForegroundColor Green }
Write-Host ""
Write-Host "   On this PC:  http://localhost:$Port" -ForegroundColor DarkGray
Write-Host ""
Write-Host "   If Windows asks to allow access, click Allow." -ForegroundColor DarkGray
Write-Host "   Keep this window open. Close it to stop." -ForegroundColor DarkGray
Write-Host ""

try { Start-Process ("http://localhost:" + $Port) } catch { }

$frameCount = 0
$t0 = Get-Date
$script:lanSeen = 0
$script:netProfile = 'unknown'
try {
  $cp = Get-NetConnectionProfile -ErrorAction Stop | Select-Object -First 1
  if ($cp -and $cp.NetworkCategory) { $script:netProfile = [string]$cp.NetworkCategory }
} catch { }
while ($true) {
  $client = $null
  try {
    $client = $listener.AcceptTcpClient()
    $client.NoDelay = $true
    try { $client.SendBufferSize = 49152 } catch { }
    $remoteIp = ''
    try { $remoteIp = $client.Client.RemoteEndPoint.Address.ToString() } catch { }
    $pcIp = ''
    if ($lanIps.Count -gt 0) { $pcIp = $lanIps[0] }
    $stream = $client.GetStream()
    $stream.ReadTimeout = 8000
    $stream.WriteTimeout = 20000

    $ms = New-Object System.IO.MemoryStream
    $buf = New-Object byte[] 8192
    $hdrEnd = -1
    while ($hdrEnd -lt 0) {
      $n = $stream.Read($buf, 0, $buf.Length)
      if ($n -le 0) { break }
      $ms.Write($buf, 0, $n)
      $arr = $ms.ToArray()
      for ($i = 3; $i -lt $arr.Length; $i++) {
        if ($arr[$i] -eq 10 -and $arr[$i-1] -eq 13 -and $arr[$i-2] -eq 10 -and $arr[$i-3] -eq 13) { $hdrEnd = $i - 3; break }
      }
      if ($ms.Length -gt 65536) { break }
    }
    if ($hdrEnd -lt 0) { $client.Close(); continue }

    $all = $ms.ToArray()
    $head = [Text.Encoding]::ASCII.GetString($all, 0, $hdrEnd)
    $lines = $head -split "`r`n"
    $parts = $lines[0] -split ' '
    $method = $parts[0]
    $target = $parts[1]
    $headers = @{}
    for ($hi = 1; $hi -lt $lines.Count; $hi++) {
      $ci = $lines[$hi].IndexOf(':')
      if ($ci -gt 0) { $headers[$lines[$hi].Substring(0, $ci).Trim().ToLower()] = $lines[$hi].Substring($ci + 1).Trim() }
    }
    $bodyStart = $hdrEnd + 4
    $leftLen = [Math]::Max(0, $all.Length - $bodyStart)
    $leftover = New-Object byte[] $leftLen
    if ($leftLen -gt 0) { [Array]::Copy($all, $bodyStart, $leftover, 0, $leftLen) }
    $path = $target
    $query = ''
    $qi = $target.IndexOf('?')
    if ($qi -ge 0) { $path = $target.Substring(0, $qi); $query = $target.Substring($qi + 1) }
    $isLocalReq = ($remoteIp -eq '127.0.0.1' -or $remoteIp -eq '::1' -or $remoteIp -eq '')
    if (-not $isLocalReq) { $script:lanSeen++ }
    # the PC's own address is not the phone: the PC page must not keep a session alive
    if (-not $isLocalReq -and -not ($lanIps -contains $remoteIp)) { $script:lastLanTick = [Environment]::TickCount }
    Check-Session
    if ($path -eq '/pair') {
      # pairing is the one route a saved device may call without the current code
    } elseif (-not $isLocalReq) {
      $given = ''
      if ($headers['x-screenlink-code']) { $given = [string]$headers['x-screenlink-code'] }
      if ($path -eq ('/' + $token)) {
        $path = '/'
      } elseif ($path.StartsWith('/' + $token + '/')) {
        $path = $path.Substring($token.Length + 1)
      } elseif ($given.Length -gt 0 -and $given -eq $token) {
      } else {
        Send-Text $stream '403 Forbidden' 'application/json; charset=utf-8' '{"ok":false,"error":"code required"}' ''
        $client.Close()
        continue
      }
    }

    Maybe-Redetect
    $qs = @{}
    if ($query.Length -gt 0) {
      foreach ($kv in ($query -split '&')) {
        $pp = $kv -split '='
        if ($pp.Length -ge 2) { $qs[$pp[0]] = $pp[1] } elseif ($pp.Length -eq 1 -and $pp[0]) { $qs[$pp[0]] = '' }
      }
    }

    if ($path -eq '/' -or $path -eq '/index.html' -or $path -eq '/pc') {
      $hostHdr = ''
      if ($headers.ContainsKey('host')) { $hostHdr = $headers['host'] }
      $file = 'page.html'
      if ($path -eq '/pc' -or $hostHdr -like 'localhost*' -or $hostHdr -like '127.0.0.1*' -or $hostHdr -like '[[]::1]*') { $file = 'pc.html' }
      $pagePath = Join-Path $PSScriptRoot $file
      if (Test-Path $pagePath) {
        $bytes = [IO.File]::ReadAllBytes($pagePath)
        if (-not $isLocalReq) {
          $html = [Text.Encoding]::UTF8.GetString($bytes)
          $html = $html.Replace('<head>', '<head><base href="/' + $token + '/">')
          $bytes = [Text.Encoding]::UTF8.GetBytes($html)
        }
        Send-Bytes $stream '200 OK' 'text/html; charset=utf-8' $bytes ''
      } else {
        Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'missing page' ''
      }
    }
    elseif ($path -eq '/stream.mjpg' -or $path -eq '/stream') {
      $w = 1280; $q = 55
      if ($qs.ContainsKey('w')) { try { $w = [int]$qs['w'] } catch { } }
      if ($qs.ContainsKey('q')) { try { $q = [int]$qs['q'] } catch { } }
      if ($script:TestMode) {
        Send-Text $stream '503 Service Unavailable' 'text/plain; charset=utf-8' 'no stream in test mode' ''
      } else {
        # same two settings the phone-mirror socket already uses: no Nagle delay and a
        # send buffer of about one and a half frames, so the kernel cannot build a
        # multi-frame backlog that shows up as lag on the phone
        try { $client.NoDelay = $true } catch { }
        try { $client.SendBufferSize = 65536 } catch { }
        [CaptureService]::SetQuality($w, $q)
        [CaptureService]::Resume()
        [Streamer]::ServeAsync($stream)
        continue
      }
    }
    elseif ($path -eq '/shot.jpg' -or $path -eq '/frame') {
      $w = 1280; $q = 55
      if ($qs.ContainsKey('w')) { try { $w = [int]$qs['w'] } catch { } }
      if ($qs.ContainsKey('q')) { try { $q = [int]$qs['q'] } catch { } }
      if (-not $script:TestMode) { [CaptureService]::SetQuality($w, $q) }
      $jpg = $null
      $lockHit = $false
      if (-not $script:TestMode) { try { $lockHit = [SessionLock]::Stop() } catch { } }
      if (-not $lockHit) { $jpg = Get-Frame $w $q }
      if ($null -eq $jpg -or $jpg.Length -eq 0) {
        Send-Text $stream '503 Service Unavailable' 'text/plain; charset=utf-8' 'no frame yet' ''
      } else {
        $frameCount++
        $el = ((Get-Date) - $t0).TotalSeconds
        $fps = 0
        if ($el -gt 0) { $fps = [Math]::Round($frameCount / $el, 1) }
        Send-Bytes $stream '200 OK' 'image/jpeg' $jpg ("X-Avg-Fps: " + $fps + "`r`n")
        try { [CapClock]::Served() } catch { }
      }
    }
    elseif ($path -eq '/info') {
      $stats = '{"capw":0,"caph":0,"frames":0,"ms":0,"capfps":0,"error":"test"}'
      if (-not $script:TestMode) { $stats = [CaptureService]::Stats() }
      $el = ((Get-Date) - $t0).TotalSeconds
      $fps = 0
      if ($el -gt 0) { $fps = [Math]::Round($frameCount / $el, 1) }
      $lkf = '"lock":false,"lockAt":0,"lockInfo":"test"'
      if (-not $script:TestMode) { try { $lkf = [SessionLock]::Fields() } catch { } }
      $json = '{"url":"' + $lanUrl + '","port":' + $Port + ',"served":' + $frameCount + ',"servefps":' + $fps + ',"pair":"' + $pairKey + '","codeMode":"' + $script:codeMode + '","cap":' + $stats + ',' + $lkf + '}'
      Send-Text $stream '200 OK' 'application/json' $json ''
    }
    elseif ($path -eq '/signal/offer') {
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $sig.offer = Fix-Cand (Read-Body $stream $leftover $len) $pcIp
        $sig.answer = $null
        $sig.pcCand = @()
        $sig.phoneCand = @()
        Send-Text $stream '200 OK' 'application/json' '{"ok":true}' ''
      } elseif ($null -eq $sig.offer) {
        Send-Text $stream '200 OK' 'application/json' '{"offer":null}' ''
      } else {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"offer":' + $sig.offer + '}') ''
      }
    }
    elseif ($path -eq '/signal/answer') {
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $sig.answer = Fix-Cand (Read-Body $stream $leftover $len) $remoteIp
        Send-Text $stream '200 OK' 'application/json' '{"ok":true}' ''
      } elseif ($null -eq $sig.answer) {
        Send-Text $stream '200 OK' 'application/json' '{"answer":null}' ''
      } else {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"answer":' + $sig.answer + '}') ''
      }
    }
    elseif ($path -eq '/signal/cand') {
      $role = 'pc'
      if ($qs.ContainsKey('role')) { $role = $qs['role'] }
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        if ($role -eq 'pc') { $sig.pcCand = @($sig.pcCand) + (Fix-Cand $body $pcIp) } else { $sig.phoneCand = @($sig.phoneCand) + (Fix-Cand $body $remoteIp) }
        Send-Text $stream '200 OK' 'application/json' '{"ok":true}' ''
      } else {
        $since = 0
        if ($qs.ContainsKey('since')) { try { $since = [int]$qs['since'] } catch { } }
        $list = @($sig.phoneCand)
        if ($role -eq 'pc') { $list = @($sig.pcCand) }
        $out = @()
        for ($ci = $since; $ci -lt $list.Count; $ci++) { $out += $list[$ci] }
        $json = '{"cands":[' + ($out -join ',') + '],"next":' + $list.Count + '}'
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' $json ''
      }
    }
    elseif ($path -eq '/signal/reset') {
      $sig.offer = $null
      $sig.answer = $null
      $sig.pcCand = @()
      $sig.phoneCand = @()
      Send-Text $stream '200 OK' 'application/json' '{"ok":true}' ''
    }
    elseif ($path -eq '/capture/pause') {
      if (-not $script:TestMode) { [CaptureService]::Pause() }
      Send-Text $stream '200 OK' 'application/json' '{"ok":true,"paused":true}' ''
    }
    elseif ($path -eq '/capture/resume') {
      if (-not $script:TestMode) { [CaptureService]::Resume() }
      Send-Text $stream '200 OK' 'application/json' '{"ok":true,"paused":false}' ''
    }
    elseif ($path -eq '/shot.png') {
      if ($script:TestMode) {
        $jpg = Get-Frame 960 55
        Send-Bytes $stream '200 OK' 'image/jpeg' $jpg ''
      } else {
        $png = $null
        try { $png = [CaptureService]::ShotPng() } catch { }
        if ($null -eq $png -or $png.Length -eq 0) {
          # capture is stopped, or the session is locked: say so rather than serve a
          # picture that is not what the stream would show
          Send-Text $stream '503 Service Unavailable' 'text/plain; charset=utf-8' 'no frame yet' ''
        } else {
          Send-Bytes $stream '200 OK' 'image/png' $png ''
          try { [CapClock]::Served() } catch { }
        }
      }
    }
    elseif ($path -eq '/watching') {
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        $on = $false
        try {
          $j = $body | ConvertFrom-Json
          $v = ([string]$j.on).Trim().ToLowerInvariant()
          if ($v -eq 'true' -or $v -eq '1' -or $v -eq 'on' -or $v -eq 'yes') { $on = $true }
        } catch { }
        $script:watchOn = $on
        $script:watchTick = (Get-Date).Ticks
        $cvv = 'false'; if (Control-Ok) { $cvv = 'true' }
        $wv = 'false'; if ($on) { $wv = 'true' }
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"watching":' + $wv + ',"control":' + $cvv + '}') ''
      } else {
        $cvv = 'false'; if (Control-Ok) { $cvv = 'true' }
        $wv = 'false'; if ($script:watchOn) { $wv = 'true' }
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"watching":' + $wv + ',"control":' + $cvv + '}') ''
      }
    }
    elseif (($path -eq '/mouse' -or $path -eq '/key' -or $path -eq '/type' -or $path -eq '/clip') -and -not (Control-Ok)) {
      $script:ctlSeen = [long]$script:ctlSeen + 1
      $script:lastCtl = $path
      $script:lastCtlWhy = 'no_share'
      if ($path -eq '/mouse') { Log-CtlTick 'mouse-refused' ('ctl /mouse REFUSED no_share gate ' + (Gate-Why)) }
      else { Log-Ctl ('ctl ' + $path + ' REFUSED no_share gate ' + (Gate-Why)) }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' '{"ok":false,"error":"no_share"}' ''
    }
    elseif ($path -eq '/mouse') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        $reply = '{"ok":false,"error":"bad json"}'
        try {
          $j = $body | ConvertFrom-Json
          $typ = [string]$j.type
          $hasPos = $false
          $fx = 0.0; $fy = 0.0
          if (($j.PSObject.Properties.Name -contains 'x') -and ($j.PSObject.Properties.Name -contains 'y') -and $null -ne $j.x -and $null -ne $j.y) {
            try { $fx = [double]$j.x; $fy = [double]$j.y; $hasPos = $true } catch { $hasPos = $false }
          }
          $btn = 'left'
          $rawBtn = ''
          if ($j.PSObject.Properties.Name -contains 'button' -and $null -ne $j.button) { $rawBtn = [string]$j.button }
          $badBtn = ''
          if ($rawBtn.Length -gt 0) {
            $nb = Norm-Button $rawBtn
            if (-not $nb) { $badBtn = $rawBtn } else { $btn = $nb }
          }
          if ($badBtn.Length -gt 0) {
            $reply = '{"ok":false,"error":"button","got":"' + $badBtn.Replace('"', "'") + '"}'
          }
          elseif ($typ -eq 'move' -and -not $hasPos) {
            $reply = '{"ok":false,"error":"no_position"}'
          }
          elseif ($script:TestMode) {
            $pp = 'here'
            if ($hasPos) { $pp = 'at' }
            $reply = '{"ok":true,"test":true,"type":"' + $typ + '","pos":"' + $pp + '"}'
          } else {
            $b = [CaptureService]::SelBounds()
            $res = 'ok'
            if ($typ -eq 'move') { [Input]::Move($fx, $fy, $b[0], $b[1], $b[2], $b[3]) }
            elseif ($typ -eq 'click') {
              if ($hasPos) { $res = [Input]::ClickAt($fx, $fy, $b[0], $b[1], $b[2], $b[3], $btn) } else { $res = [Input]::ClickHereAt($btn) }
            }
            elseif ($typ -eq 'down') {
              if ($hasPos) { $res = [Input]::ButtonAt($fx, $fy, $b[0], $b[1], $b[2], $b[3], $btn, $true) } else { $res = [Input]::ButtonHereAt($btn, $true) }
            }
            elseif ($typ -eq 'up') {
              if ($hasPos) { $res = [Input]::ButtonAt($fx, $fy, $b[0], $b[1], $b[2], $b[3], $btn, $false) } else { $res = [Input]::ButtonHereAt($btn, $false) }
            }
            elseif ($typ -eq 'wheel') {
              $d = 1
              if ($j.PSObject.Properties.Name -contains 'delta' -and $j.delta) { $d = [int]$j.delta }
              [Input]::Wheel($d)
            }
            else { $did = $false; $reply = '{"ok":false,"error":"unknown type"}' }
            if ($reply -ne '{"ok":false,"error":"unknown type"}') {
              $at = [Input]::CursorAt()
              $atPart = ''
              if ($at.Length -gt 0) { $atPart = ',' + $at }
              $sw = 'false'
              try { if ([Input]::SwapButtons()) { $sw = 'true' } } catch { }
              $btnPart = ',"button":"' + $btn + '","swapButton":' + $sw
              if ($res -eq 'ok') { $reply = '{"ok":true' + $atPart + $btnPart + '}' }
              else {
                $why = $res
                if ($res.StartsWith('fail:')) { $why = $res.Substring(5) }
                                $reply = '{"ok":false,"error":"refused","why":"' + $why.Replace('"', "'") + '"' + $atPart + $btnPart + '}' 
              }
            }
          }
        } catch { $reply = '{"ok":false,"error":"bad request"}' }
        $script:ctlSeen = [long]$script:ctlSeen + 1
        $script:lastCtl = '/mouse ' + $typ + ' ' + $btn
        if ($reply -like '*"ok":true*') { $script:lastCtlWhy = 'ok' } else { $script:lastCtlWhy = 'refused' }
        $line = 'ctl /mouse ' + $typ + ' ' + $btn
        if ($hasPos) { $line = $line + ' at ' + $fx.ToString('0.###') + ',' + $fy.ToString('0.###') } else { $line = $line + ' here' }
        if ($typ -eq 'move') { Log-CtlTick 'mouse' ($line + ' -> ' + $reply) } else { Log-Ctl ($line + ' -> ' + $reply) }
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' $reply ''
      }
    }
    elseif ($path -eq '/lang') {
      $lgNow = 'ar'
      if ($script:langCode -eq 'en') { $lgNow = 'en' }
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $want = [string]$j.lang
          if ($want -ne 'ar' -and $want -ne 'en') {
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"lang","lang":"' + $lgNow + '"}') ''
          } else {
            $script:langCode = $want
            $saved = Save-State
            $sv = 'false'
            if ($saved) { $sv = 'true' }
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"saved":' + $sv + ',"lang":"' + $want + '"}') ''
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      } else {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"lang":"' + $lgNow + '"}') ''
      }
    }
    elseif ($path -eq '/settings') {
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $qq = [string]$j.q
          if ($qq -eq 'high' -or $qq -eq 'mid' -or $qq -eq 'low') { $script:qual = $qq }
          if ($null -ne $j.mon) { $mp = 0; try { $mp = [int]$j.mon } catch { }; if ($mp -ge 1) { $script:monPref = $mp } }
          if ($null -ne $j.auto) { $script:auto = ([int]$j.auto -eq 1); if (-not $script:auto) { $script:hidden = $false } }
          if ($null -ne $j.hidden) { $script:hidden = (([int]$j.hidden -eq 1) -and $script:auto) }
          if ($null -ne $j.theme -and ([string]$j.theme -eq 'dark' -or [string]$j.theme -eq 'light')) { $script:theme = [string]$j.theme }
          if ($null -ne $j.acc) { $script:acc = [string]$j.acc }
          $dirOk = $true; $fell = $false
          if ($null -ne $j.dir -and ([string]$j.dir).Trim().Length -gt 0) {
            $want = ([string]$j.dir).Trim()
            if (Test-Writable $want) { $shareDir = $want } else { $dirOk = $false; $fell = $true }
          }
          $saved = Save-State
          Apply-Settings
          try { Set-AutoStart $script:auto $script:hidden | Out-Null } catch { }
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' (Settings-Json $saved $dirOk $fell) ''
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      } else {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' (Settings-Json $true $true $false) ''
      }
    }
    elseif ($path -eq '/type') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $txt = [string]$j.text
          if ($null -eq $txt) { $txt = '' }
          $script:ctlSeen = [long]$script:ctlSeen + 1
          $script:lastCtl = '/type ' + $txt.Length + ' chars'
          $script:lastCtlWhy = 'sent'
          Log-Ctl ('ctl /type ' + $txt.Length + ' chars')
          $focus = ''
          $maxChars = 4000
          if (-not $script:TestMode) {
            try { $maxChars = [Input]::TypeMax } catch { }
            try { $focus = [Input]::ForegroundTitle() } catch { }
          }
          $fpart = ''
          if ($focus) { $fpart = ',"focus":"' + $focus + '"' }
          if ($txt.Length -eq 0) {
            # nothing to type is not a success: it is what a wrong field name looks like here
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"empty","chars":0' + $fpart + '}') ''
          } elseif ($txt.Length -gt $maxChars) {
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"too_long","chars":0,"want":' + $txt.Length + ',"max":' + $maxChars + '}') ''
          } else {
            $n = 0
            if ($script:TestMode) { $n = $txt.Length } else { try { $n = [Input]::TypeText($txt) } catch { $n = 0 } }
            if ($n -le 0) {
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"blocked","chars":0,"want":' + $txt.Length + $fpart + '}') ''
            } elseif ($n -lt $txt.Length) {
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"partial","chars":' + $n + ',"want":' + $txt.Length + $fpart + '}') ''
            } else {
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"chars":' + $n + ',"want":' + $txt.Length + $fpart + '}') ''
            }
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      }
    }
    elseif ($path -eq '/key') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $k = [string]$j.key
          $script:ctlSeen = [long]$script:ctlSeen + 1
          $script:lastCtl = '/key ' + $k
          $script:lastCtlWhy = 'sent'
          Log-Ctl ('ctl /key ' + $k)
          if ($script:TestMode) { Send-Text $stream '200 OK' 'application/json' ('{"ok":true,"result":"test","key":"' + $k + '"}') '' }
          else {
            $r = [Input]::Key($k)
            $okv = 'false'
            if ($r -eq 'ok') { $okv = 'true' }
            Send-Text $stream '200 OK' 'application/json' ('{"ok":' + $okv + ',"result":"' + ($r -replace '"', "'") + '"}') ''
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      }
    }
    elseif ($path -eq '/quit' -and $method -eq 'POST') {
      if (-not $isLocalReq) {
        Send-Text $stream '403 Forbidden' 'application/json; charset=utf-8' '{"ok":false,"error":"local only"}' ''
      } else {
        Log-Ctl 'quit from the PC page'
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' '{"ok":true}' ''
        $client.Close()
        Start-Sleep -Milliseconds 300
        try { [Beacon]::Stop() } catch { }
        try { if ($script:ctlUp) { } } catch { }
        exit
      }
    }
    elseif ($path -eq '/power') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $a = [string]$j.action
          $script:ctlSeen = [long]$script:ctlSeen + 1
          $script:lastCtl = '/power ' + $a
          if ($a -ne 'lock' -and $a -ne 'shutdown' -and $a -ne 'restart') {
            $script:lastCtlWhy = 'unknown'
            Log-Ctl ('ctl /power ' + $a + ' -> unknown action')
            Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"unknown action"}' ''
          } elseif ($script:TestMode) {
            Send-Text $stream '200 OK' 'application/json' ('{"ok":true,"test":true,"action":"' + $a + '"}') ''
          } else {
            $res = ''
            try { $res = [Power]::Run($a, 1200) } catch { $res = 'fail:exec' }
            if (-not $res) { $res = 'fail:exec' }
            if ($res -eq 'ok') {
              $script:lastCtlWhy = 'ok'
              Log-Ctl ('ctl /power ' + $a + ' -> ok')
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"action":"' + $a + '"}') ''
            } elseif ($res -eq 'ok:pending') {
              $script:lastCtlWhy = 'ok pending'
              Log-Ctl ('ctl /power ' + $a + ' -> ok pending')
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"action":"' + $a + '","pending":true}') ''
            } elseif ($res.StartsWith('fail:exec code=')) {
              $code = $res.Substring(15)
              $script:lastCtlWhy = 'refused code=' + $code
              Log-Ctl ('ctl /power ' + $a + ' -> refused code=' + $code)
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"action":"' + $a + '","error":"exec","code":' + $code + '}') ''
            } elseif ($res.StartsWith('fail:lock code=')) {
              $code = $res.Substring(15)
              $script:lastCtlWhy = 'refused code=' + $code
              Log-Ctl ('ctl /power ' + $a + ' -> refused code=' + $code)
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"action":"lock","error":"refused","code":' + $code + '}') ''
            } else {
              $script:lastCtlWhy = $res
              Log-Ctl ('ctl /power ' + $a + ' -> ' + $res)
              Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"action":"' + $a + '","error":"exec"}') ''
            }
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      }
    }
    elseif ($path -eq '/volume') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $a = [string]$j.action
          $script:ctlSeen = [long]$script:ctlSeen + 1
          $script:lastCtl = '/volume ' + $a
          $script:lastCtlWhy = 'sent'
          Log-Ctl ('ctl /volume ' + $a)
          if ($script:TestMode) { Send-Text $stream '200 OK' 'application/json' ('{"ok":true,"test":true,"action":"' + $a + '"}') '' }
          else {
            $r = [Input]::Volume($a)
            if (-not $r) { $r = '"ok":false,"error":"no answer"' }
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{' + $r + '}') ''
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      }
    }
    elseif ($path -eq '/clip') {
      if ($method -eq 'POST') {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $txt = [string]$j.text
          $script:ctlSeen = [long]$script:ctlSeen + 1
          $script:lastCtl = '/clip set ' + $txt.Length + ' chars'
          $script:lastCtlWhy = 'sent'
          Log-Ctl ('ctl /clip set ' + $txt.Length + ' chars')
          $okv = 'true'
          if (-not $script:TestMode) {
            if (-not [Clip]::SetText($txt)) { $okv = 'false' } else { try { [ClipWatch]::Note($txt) } catch { } }
          }
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":' + $okv + '}') ''
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      } else {
        $txt = ''
        if (-not $script:TestMode) { try { $txt = [Clip]::GetText() } catch { } }
        $obj = [pscustomobject]@{ text = $txt }
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' (ConvertTo-Json -InputObject $obj -Compress) ''
      }
    }
    elseif ($path -eq '/phone/status') {
      $j = '{"port":8732,"up":false,"w":0,"h":0,"frames":0,"fps":0,"err":"test"}'
      if (-not $script:TestMode) { $j = [PhoneCast]::Status() }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' $j ''
    }
    elseif ($path -eq '/phone/clear') {
      if (-not $script:TestMode) { try { [PhoneCast]::Clear() } catch { } }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' '{"ok":true}' ''
    }
    elseif ($path -eq '/phone/stream') {
      if ($script:TestMode) {
        Send-Text $stream '503 Service Unavailable' 'text/plain; charset=utf-8' 'no phone in test mode' ''
      } else {
        [PhoneStreamer]::ServeAsync($stream)
        continue
      }
    }
    elseif ($path -eq '/icon.png' -or $path -eq '/favicon.png' -or $path -eq '/favicon.ico') {
      $ip2 = Join-Path $PSScriptRoot 'icon.png'
      if ($path -eq '/favicon.png' -or $path -eq '/favicon.ico') { $ip2 = Join-Path $PSScriptRoot 'favicon.png' }
      if (Test-Path $ip2) {
        Send-Bytes $stream '200 OK' 'image/png' ([IO.File]::ReadAllBytes($ip2)) "Cache-Control: max-age=86400`r`n"
      } else {
        Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'no icon' ''
      }
    }
    elseif ($path -eq '/ping') {
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"port":' + $Port + ',"v":"2.9.51"}') ''
    }
    elseif ($path -eq '/phonecmd' -and $method -eq 'POST') {
      $line = (Read-BodyText $stream $leftover $headers 2048).Trim()
      $good = ($line.StartsWith('G ') -and $line.Length -le 512)
      $sent = $false
      $qid = 0
      if ($good -and -not $script:TestMode) { try { $sent = [CtlCast]::Send($line) } catch { $sent = $false } }
      if ($good -and -not $sent) { $qid = Phone-Queue $line }
      if (-not $good) {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"bad_line","sent":false,"queued":false,"waiting":' + $script:phoneOut.Count + '}') ''
      } else {
        $sv = 'false'; if ($sent) { $sv = 'true' }
        $qv = 'false'; if ($qid -gt 0) { $qv = 'true' }
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"sent":' + $sv + ',"queued":' + $qv + ',"waiting":' + $script:phoneOut.Count + '}') ''
      }
    }
    elseif ($path -eq '/phonecmd' -and $method -eq 'GET') {
      $parts = @()
      foreach ($q in $script:phoneOut) {
        $l = [string]$q.line
        $l = $l.Replace('\', '\\').Replace('"', '\"')
        $parts += ('{"id":' + $q.id + ',"line":"' + $l + '"}')
      }
      # handing them out clears them: a line must never be typed twice on the phone
      $script:phoneOut.Clear()
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"last":' + $script:phoneOutId + ',"lines":[' + ($parts -join ',') + ']}') ''
    }
    elseif ($path -eq '/mode' -and $method -eq 'POST') {
      $body = Read-BodyText $stream $leftover $headers 4096
      $m = ''
      try { $o = ConvertFrom-Json $body; $m = [string]$o.mode } catch { }
      if ($m -ne 'saved' -and $m -ne 'session') {
        Send-Text $stream '400 Bad Request' 'application/json; charset=utf-8' '{"ok":false,"error":"mode"}' ''
      } else {
        $mode = $m
        Save-State
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"mode":"' + $mode + '"}') ''
      }
    }
    elseif ($path -eq '/rotate' -and $method -eq 'POST') {
      $token = [guid]::NewGuid().ToString('N').Substring(0, 10)
      if ($lanIps.Count -gt 0) { $lanUrl = 'http://' + $lanIps[0] + ':' + $Port + '/' + $token }
      if (-not $script:TestMode) { try { [CtlCast]::SetCode($token) } catch { }; try { [PhoneCast]::SetCode($token) } catch { }; try { [Beacon]::SetCode($token) } catch { } }
      Save-State
      Write-Host ("   New code: " + $token) -ForegroundColor Yellow
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"token":"' + $token + '"}') ''
    }
    elseif ($path -eq '/pair') {
      $k = ''
      if ($qs.ContainsKey('key')) { $k = [string]$qs['key'] }
      $okp = $false
      if ($pairKey.Length -gt 0 -and $k.Length -eq $pairKey.Length) {
        $d = 0
        for ($i = 0; $i -lt $pairKey.Length; $i++) { $d = $d -bor ([int][char]$k[$i] -bxor [int][char]$pairKey[$i]) }
        $okp = ($d -eq 0)
      }
      if ($okp) {
        $nm = ''
        try { $nm = [Environment]::MachineName } catch { $nm = 'PC' }
        $nm = $nm.Replace('\', '/').Replace('"', "'")
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"app":"ScreenLink","v":"2.9.51","name":"' + $nm + '","port":' + $Port + ',"code":"' + $token + '"}') ''
      } else {
        Start-Sleep -Milliseconds 250
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' '{"ok":false,"error":"bad_key"}' ''
      }
    }
    elseif ($path -eq '/phone/params' -and $method -eq 'GET') {
      $ms2 = New-Object System.IO.MemoryStream
      foreach ($pb in @([PhoneCast]::SpsFrame(), [PhoneCast]::PpsFrame(), [PhoneCast]::KeyFrame())) {
        if ($null -eq $pb -or $pb.Length -eq 0) { continue }
        $h2 = New-Object byte[] 4
        $h2[0] = [byte]($pb.Length -band 0xFF)
        $h2[1] = [byte](($pb.Length -shr 8) -band 0xFF)
        $h2[2] = [byte](($pb.Length -shr 16) -band 0xFF)
        $h2[3] = [byte](($pb.Length -shr 24) -band 0xFF)
        $ms2.Write($h2, 0, 4)
        $ms2.Write($pb, 0, $pb.Length)
      }
      $body2 = $ms2.ToArray()
      if ($body2.Length -eq 0) {
        Send-Text $stream '204 No Content' 'text/plain; charset=utf-8' '' "Cache-Control: no-store`r`n"
      } else {
        Send-Bytes $stream '200 OK' 'application/octet-stream' $body2 "Cache-Control: no-store, no-cache`r`n"
      }
    }
    elseif ($path -eq '/diag' -and $method -eq 'POST') {
      $body = Read-BodyText $stream $leftover $headers 2048
      try {
        $o4 = ConvertFrom-Json $body
        if ($o4.hw -eq 'hw' -or $o4.hw -eq 'sw') { $script:diagHw = [string]$o4.hw }
        if ($null -ne $o4.end) { $script:diagEnd = [string]$o4.end }
      } catch { }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' '{"ok":true}' ''
    }
    elseif ($path -eq '/quality' -and ($method -eq 'POST' -or $method -eq 'GET')) {
      $w2 = 0; $q2 = 0; $f2 = 0
      if ($method -eq 'POST') {
        $body = Read-BodyText $stream $leftover $headers 4096
        try { $o3 = ConvertFrom-Json $body; $w2 = [int]$o3.w; $q2 = [int]$o3.q; $f2 = [int]$o3.fps } catch { }
      }
      if ($w2 -eq 0 -and $qs.ContainsKey('w')) { try { $w2 = [int]$qs['w'] } catch { } }
      if ($q2 -eq 0 -and $qs.ContainsKey('q')) { try { $q2 = [int]$qs['q'] } catch { } }
      if ($f2 -eq 0 -and $qs.ContainsKey('fps')) { try { $f2 = [int]$qs['fps'] } catch { } }
      if ($w2 -gt 0 -or $q2 -gt 0 -or $f2 -gt 0) { $script:qUserSet = $true }
      if ($w2 -ge 320 -and $w2 -le 3840) { $script:qWidth = $w2 }
      if ($q2 -ge 20 -and $q2 -le 95) { $script:qLevel = $q2 }
      $script:qualityW = $script:qWidth
      $script:qualityNow = $script:qLevel
      if (-not $script:TestMode) {
        try { [CaptureService]::SetQuality($script:qWidth, $script:qLevel) } catch { }
        if ($f2 -ge 5 -and $f2 -le 60) { try { [CaptureService]::SetFps($f2) } catch { } }
      }
      $qsaved = Save-State
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"saved":' + $(if ($qsaved) { 'true' } else { 'false' }) + ',"w":' + $script:qWidth + ',"q":' + $script:qLevel + '}') ''
    }
    elseif ($path -eq '/code/rotate' -and $method -eq 'POST') {
      $prev = Rotate-Code
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"code":"' + $token + '","prev":"' + $prev + '","mode":"' + $script:codeMode + '","url":"' + $lanUrl + '"}') ''
    }
    elseif ($path -eq '/code/mode' -and $method -eq 'POST') {
      $body = Read-BodyText $stream $leftover $headers 4096
      $m2 = ''
      try { $o2 = ConvertFrom-Json $body; $m2 = [string]$o2.mode } catch { }
      if ($m2 -eq 'rotating' -or $m2 -eq 'fixed') {
        $script:codeMode = $m2
        $saved2 = Save-State
        if ($saved2) {
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"mode":"' + $script:codeMode + '","code":"' + $token + '"}') ''
        } else {
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"saved":false,"error":"not_saved","mode":"' + $script:codeMode + '","code":"' + $token + '"}') ''
        }
      } else {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"bad_mode","mode":"' + $script:codeMode + '"}') ''
      }
    }
    elseif ($path -eq '/setcode' -and $method -eq 'POST') {
      $body = Read-BodyText $stream $leftover $headers 4096
      $c = ''
      try { $o = ConvertFrom-Json $body; $c = [string]$o.code } catch { }
      if ($null -eq $c) { $c = '' }
      $c = $c.Trim()
      $err = ''
      if ($c.Length -lt 4) { $err = 'too_short' }
      elseif ($c.Length -gt 32) { $err = 'too_long' }
      elseif ($c -notmatch '^[A-Za-z0-9]+$') { $err = 'bad_chars' }
      if ($err.Length -gt 0) {
        Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"' + $err + '","code":"' + $token + '"}') ''
      } else {
        $token = $c
        $mode = 'saved'
        if ($lanIps.Count -gt 0) { $lanUrl = 'http://' + $lanIps[0] + ':' + $Port + '/' + $token }
        if (-not $script:TestMode) { try { [CtlCast]::SetCode($token) } catch { }; try { [PhoneCast]::SetCode($token) } catch { }; try { [Beacon]::SetCode($token) } catch { } }
        $saved = Save-State
        if ($saved) {
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"saved":true,"code":"' + $token + '","url":"' + $lanUrl + '"}') ''
        } else {
          Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"saved":false,"error":"not_saved","code":"' + $token + '","url":"' + $lanUrl + '"}') ''
        }
      }
    }
    elseif ($path -eq '/view') {
      $vp = Join-Path $PSScriptRoot 'view.html'
      if (Test-Path $vp) {
        Send-Bytes $stream '200 OK' 'text/html; charset=utf-8' ([IO.File]::ReadAllBytes($vp)) ''
      } else {
        Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'missing view' ''
      }
    }
    elseif ($path -eq '/status') {
      $fps = 0; $w = 0; $h = 0; $mon = 0; $mons = '[]'; $cpu = 0; $skip = 0
      $frameAt = 'null'; $frameAge = 'null'
      $monActual = 0; $monOk = 'true'
      $stateText = 'ok'
      if (-not $script:stateOk) { $stateText = 'not_saved' }
      # the stream stats live in the compiled class, which does not exist in test mode
      $txJson = '"txMs":0,"txMax":0,"txBusy":0,"txBehind":0,"txKbps":0'
      if (-not $script:TestMode) { try { $txJson = [Streamer]::TxJson() } catch { } }
      $ctlS = 'true'; if (-not $script:ctlUp) { $ctlS = 'false' }
      $beaconS = 'true'; if (-not $script:beaconUp) { $beaconS = 'false' }
      $phoneS = 'true'
      if (-not $script:TestMode) { try { if ([PhoneCast]::Up()) { $phoneS = 'true' } else { $phoneS = 'false' } } catch { $phoneS = 'false' } }
      if (-not $script:TestMode) {
        try {
          $rawStats = [CaptureService]::Stats()
          $st = $rawStats | ConvertFrom-Json
          $fps = $st.capfps
          $cpu = $st.cpu
          $skip = $st.skip
          $mon = $st.mon
          if ($st.capw) { $w = $st.capw; $h = $st.caph }
          if ($st.srcw) { $w = $st.srcw; $h = $st.srch }
          $mons = [CaptureService]::MonitorsJson()
          if ($st.monActual) { $monActual = [int]$st.monActual }
          if ($st.monOk -eq $false) { $monOk = 'false' }
          if ($st.frameAgeMs -ge 0) {
            $frameAge = [string]$st.frameAgeMs
            # read the timestamp straight out of the json: ConvertFrom-Json turns an
            # ISO string into a DateTime and would print it back in the local format
            $fm = [regex]::Match($rawStats, '"frameAt":"([^"]*)"')
            if ($fm.Success -and $fm.Groups[1].Value) { $frameAt = [char]34 + $fm.Groups[1].Value + [char]34 }
          }
        } catch { }
      }
      $capturing = 'false'
      $clients = 0
      if (-not $script:TestMode) {
        try { if ([CaptureService]::Capturing()) { $capturing = 'true' } } catch { }
        try { $clients = [Streamer]::Active() } catch { }
      }
      $up = 0
      try { $up = [int]((Get-Date) - $t0).TotalSeconds } catch { }
      $clipInfo = ''
      if (-not $script:TestMode) { try { $clipInfo = [ClipWatch]::Info() } catch { } }
      $clipInfo = $clipInfo.Replace('"', "'")
      $lkf = '"lock":false,"lockAt":0,"lockInfo":"test"'
      if (-not $script:TestMode) { try { $lkf = [SessionLock]::Fields() } catch { } }
      $displays = '[]'
      if (-not $script:TestMode) { try { $displays = [CaptureService]::DisplaysJson() } catch { } }
      $controlS = 'false'
      try { if (Control-Ok) { $controlS = 'true' } } catch { }
      if (-not $script:TestMode) {
        $gateNow = ($controlS -eq 'true')
        if ($null -eq $script:gateWas) {
          $script:gateWas = $gateNow
          Log-Ctl ('gate ' + $(if ($gateNow) { 'open' } else { 'closed' }) + ' ' + (Gate-Why))
        } elseif ($script:gateWas -ne $gateNow) {
          $script:gateWas = $gateNow
          Log-Ctl ('gate ' + $(if ($gateNow) { 'open' } else { 'closed' }) + ' ' + (Gate-Why))
        }
      }
      $swapS = 'false'
      $script:viewers = 0; $script:framesSent = 0; $script:capFps = 0; $script:capMs = 0; $script:qualityNow = 55
      $script:capEnc = 0; $script:capSend = 0; $script:capBudget = 0; $script:capPeriod = 0; $script:capAdapt = ''; $script:qualityW = 960
      $script:volLevel = 0; $script:volMuted = 'false'
      $script:audioOn = 'false'; $script:audioAge = -1
      if (-not $script:TestMode) {
        try { if ([AudioTap]::On()) { $script:audioOn = 'true' } } catch { }
        try { $script:audioAge = [AudioTap]::PktAgeMs() } catch { }
      }
      if (-not $script:TestMode) {
        try { $script:volLevel = [Vol]::LastPct() } catch { }
        try { if ([Vol]::LastMute()) { $script:volMuted = 'true' } } catch { }
      }
      if (-not $script:TestMode) {
        try { $script:viewers = [Streamer]::Active() } catch { }
        try { $script:framesSent = [Streamer]::FramesSent() } catch { }
        try { $script:capFps = [CaptureService]::CapFps() } catch { }
        try { $script:capMs = [CaptureService]::CapMsValue() } catch { }
        try { $script:capEnc = [CaptureService]::EncMsValue() } catch { }
        try { $script:capSend = [Streamer]::TxMsValue() } catch { }
        try { $script:capBudget = [CaptureService]::BudgetMs() } catch { }
        try { $script:capPeriod = [CaptureService]::PeriodMs() } catch { }
        try { $script:capAdapt = [CaptureService]::AdaptNote() } catch { }
        try { $script:qualityNow = [CaptureService]::Quality() } catch { }
        try { $script:qualityW = [CaptureService]::WidthNow() } catch { }
      }
      try { if (-not $script:TestMode -and [Input]::SwapButtons()) { $swapS = 'true' } } catch { }
      $shareS = 'false'
      if ($script:TestMode) { $shareS = 'true' } else { try { if ([PhoneCast]::Sharing()) { $shareS = 'true' } } catch { } }
      $pcS = 0; $paS = -1; $pfS = 0
      if (-not $script:TestMode) {
        try { $pcS = [PhoneCast]::Conns() } catch { }
        try { $paS = [PhoneCast]::FrameAgeMs() } catch { }
        try { $pfS = [PhoneCast]::Frames() } catch { }
      }
      if ($null -eq $script:ctlSeen) { $script:ctlSeen = 0 }
      $lc = ([string]$script:lastCtl).Replace('"', "'").Replace('\', '/')
      $lw = ([string]$script:lastCtlWhy).Replace('"', "'").Replace('\', '/')
      # the mirror end reason lives in the C# side; in test mode that type may not exist, and
      # a missing type must not take the whole /status answer down with it
      $mirrorEndTxt = ''
      $mirrorEndAge = -1
      $audioRunS = $false; $audioClientsS = 0; $phoneSpsS = $false; $phoneKfS = $false
      try { $audioRunS = [AudioTap]::Running() } catch { }
      try { $audioClientsS = [AudioTap]::Clients() } catch { }
      try { $phoneSpsS = ([PhoneCast]::SpsFrame().Length -gt 0) } catch { }
      try { $phoneKfS = ([PhoneCast]::KeyFrame().Length -gt 0) } catch { }
      try { $mirrorEndTxt = [PhoneStreamer]::EndReason() } catch { }
      try { $mirrorEndAge = [PhoneStreamer]::EndAgeMs() } catch { }
      $json = '{"ok":true,"source":"pc","broadcast":"screen","capturing":' + $capturing + ',"clients":' + $clients + ',"fps":' + $fps + ',"w":' + $w + ',"h":' + $h + ',"mon":' + $mon + ',"monitors":' + $mons + ',"port":' + $Port + ',"lan":' + $script:lanSeen + ',"up":' + $up + ',"cpu":' + $cpu + ',"skip":' + $skip + ',"frameAt":' + $frameAt + ',"frameAgeMs":' + $frameAge + ',"monActual":' + $monActual + ',"monOk":' + $monOk + ',"state":"' + $stateText + '","ctl":' + $ctlS + ',"phone":' + $phoneS + ',"phoneConns":' + $pcS + ',"phoneAgeMs":' + $paS + ',"phoneFrames":' + $pfS + ',"ctlSeen":' + $script:ctlSeen + ',"lastCtl":"' + $lc + '","lastCtlWhy":"' + $lw + '","beacon":' + $beaconS + ',"share":' + $shareS + ',"swapButton":' + $swapS + ',"control":' + $controlS + ',"watching":' + $(if ($script:watchOn) { 'true' } else { 'false' }) + ',"viewers":' + $script:viewers + ',"framesSent":' + $script:framesSent + ',"capfps":' + $script:capFps + ',"capms":' + $script:capMs + ',"captureMs":' + $script:capMs + ',"encodeMs":' + $script:capEnc + ',"sendMs":' + $script:capSend + ',"capBudgetMs":' + $script:capBudget + ',"capPeriodMs":' + $script:capPeriod + ',"adapt":"' + $script:capAdapt + '","quality":' + $script:qualityNow + ',"qw":' + $script:qualityW + ',"audioRun":' + $(if ($audioRunS) { 'true' } else { 'false' }) + ',"audioClients":' + $audioClientsS + ',"phoneSps":' + $(if ($phoneSpsS) { 'true' } else { 'false' }) + ',"phoneKf":' + $(if ($phoneKfS) { 'true' } else { 'false' }) + ',"hw":"' + $script:diagHw + '","pageEnd":"' + $script:diagEnd + '","mirrorEnd":"' + $mirrorEndTxt + '","mirrorEndAgeMs":' + $mirrorEndAge + ',"codeMode":"' + $script:codeMode + '","audioOn":' + $script:audioOn + ',"audioPktAgeMs":' + $script:audioAge + ',"volLevel":' + $script:volLevel + ',"volMuted":' + $script:volMuted + ',"lanChanged":' + $script:lanChanged + ',' + $txJson + ',"net":"' + $script:netProfile + '","clip":"' + $clipInfo + '",' + $lkf + ',"displays":' + $displays + ',"lang":"' + $(if ($script:langCode -eq 'en') { 'en' } else { 'ar' }) + '","v":"2.9.51"}'
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' $json ''
    }
    elseif ($path -eq '/monitor') {
      if ($method -ne 'POST') {
        Send-Text $stream '405 Method Not Allowed' 'application/json' '{"ok":false,"error":"POST only"}' ''
      } else {
        $len = 0; if ($headers['content-length']) { $len = [long]$headers['content-length'] }
        $body = Read-Body $stream $leftover $len
        try {
          $j = $body | ConvertFrom-Json
          $idx = 0
          if ($j.PSObject.Properties.Name -contains 'index') { $idx = [int]$j.index }
          $cnt = 2
          if (-not $script:TestMode) { try { $cnt = [CaptureService]::MonitorCount() } catch { $cnt = 0 } }
          if ($idx -lt 0 -or ($cnt -gt 0 -and $idx -gt $cnt)) {
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":false,"error":"no such monitor","count":' + $cnt + ',"mon":' + $idx + '}') ''
          } else {
            if (-not $script:TestMode) { [CaptureService]::SetMonitor($idx) }
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' ('{"ok":true,"mon":' + $idx + ',"count":' + $cnt + '}') ''
          }
        } catch { Send-Text $stream '200 OK' 'application/json' '{"ok":false,"error":"bad request"}' '' }
      }
    }
    elseif ($path -eq '/monitors') {
      $j = '[{"i":1,"x":0,"y":0,"w":1920,"h":1080,"primary":true},{"i":2,"x":1920,"y":0,"w":1920,"h":1080,"primary":false}]'
      if (-not $script:TestMode) { $j = [CaptureService]::MonitorsJson() }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' $j ''
    }
    elseif ($path -eq '/setmon') {
      $mi = 0
      if ($qs.ContainsKey('i')) { try { $mi = [int]$qs['i'] } catch { } }
      $cnt = 2
      if (-not $script:TestMode) { try { $cnt = [CaptureService]::MonitorCount() } catch { $cnt = 0 } }
      if ($mi -lt 0 -or ($cnt -gt 0 -and $mi -gt $cnt)) {
        Send-Text $stream '200 OK' 'application/json' ('{"ok":false,"error":"no such monitor","count":' + $cnt + ',"mon":' + $mi + '}') ''
      } else {
        if (-not $script:TestMode) { [CaptureService]::SetMonitor($mi) }
        Send-Text $stream '200 OK' 'application/json' ('{"ok":true,"mon":' + $mi + ',"count":' + $cnt + '}') ''
      }
    }
    elseif ($path -eq '/audio/info') {
      $j = '{"rate":48000,"ch":2,"on":true,"err":"test"}'
      if (-not $script:TestMode) { $j = [AudioTap]::Info() }
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' $j ''
    }
    elseif ($path -eq '/audio.pcm') {
      if ($script:TestMode) {
        $h = "HTTP/1.1 200 OK`r`nContent-Type: audio/L16;rate=48000;channels=2`r`nCache-Control: no-store`r`nConnection: close`r`n`r`n"
        $hb = [Text.Encoding]::ASCII.GetBytes($h)
        $stream.Write($hb, 0, $hb.Length)
        $buf = New-Object byte[] 40000
        $sw = [Diagnostics.Stopwatch]::StartNew()
        $sent = 0
        $ph = 0.0
        try {
          while ($sw.Elapsed.TotalSeconds -lt 25) {
            $due = [int]($sw.Elapsed.TotalSeconds * 48000) - $sent
            if ($due -lt 480) { Start-Sleep -Milliseconds 8; continue }
            if ($due -gt 9600) { $due = 9600 }
            for ($i = 0; $i -lt $due; $i++) {
              $v = [int16]([Math]::Sin($ph) * 12000)
              $ph += 0.0576
              if ($ph -gt 6.283) { $ph -= 6.283 }
              $b1 = [byte]($v -band 0xFF)
              $b2 = [byte](($v -shr 8) -band 0xFF)
              $buf[$i*4] = $b1; $buf[$i*4+1] = $b2
              $buf[$i*4+2] = $b1; $buf[$i*4+3] = $b2
            }
            $stream.Write($buf, 0, $due * 4)
            $stream.Flush()
            $sent += $due
          }
        } catch { }
        $client.Close()
        continue
      }
      [AudioStreamer]::ServeAsync($stream)
      continue
    }
    elseif ($path -eq '/files') {
      $items = @()
      foreach ($f in (Get-ChildItem -LiteralPath $shareDir -File | Sort-Object LastWriteTime -Descending)) {
        $items += [pscustomobject]@{ name = $f.Name; size = $f.Length; time = $f.LastWriteTime.ToString('yyyy-MM-dd HH:mm') }
      }
      $obj = [pscustomobject]@{ dir = $shareDir; count = $items.Count; files = @($items) }
      $json = ConvertTo-Json -InputObject $obj -Compress -Depth 4
      Send-Text $stream '200 OK' 'application/json; charset=utf-8' $json ''
    }
    elseif ($path -eq '/up' -and ($method -eq 'PUT' -or $method -eq 'POST')) {
      $name = Clean-Name $qs['name']
      $len = 0
      if ($headers['content-length']) { $len = [long]$headers['content-length'] }
      if ($len -le 0) {
        Send-Text $stream '411 Length Required' 'application/json; charset=utf-8' ('{"ok":false,"error":"no_length","name":' + (ConvertTo-Json -InputObject $name -Compress) + '}') ''
      } else {
        $name = Get-FreeName $shareDir $name
        $dest = Join-Path $shareDir $name
        # write beside the target and only give it the real name once every byte is
        # there: a broken transfer must never leave a half file that looks complete
        $temp = $dest + '.part-' + [Guid]::NewGuid().ToString('N').Substring(0, 8)
        $got = Receive-ToFile $stream $leftover $len $temp
        $onDisk = -1
        try { if (Test-Path -LiteralPath $temp) { $onDisk = (Get-Item -LiteralPath $temp).Length } } catch { }
        if ($got -ne $len -or $onDisk -ne $len) {
          try { if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force } } catch { }
          $why = $script:rxWhy
          if (-not $why) { $why = 'short' }
          $nGot = $got
          if ($onDisk -ge 0) { $nGot = $onDisk }
          $json = '{"ok":false,"error":"' + $why + '","name":' + (ConvertTo-Json -InputObject $name -Compress) + ',"got":' + $nGot + ',"want":' + $len + '}'
          Send-Text $stream '500 Internal Server Error' 'application/json; charset=utf-8' $json ''
        } else {
          $moved = $true
          try { [IO.File]::Move($temp, $dest) } catch { $moved = $false }
          if (-not $moved) {
            try { if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp -Force } } catch { }
            $json = '{"ok":false,"error":"rename","name":' + (ConvertTo-Json -InputObject $name -Compress) + ',"got":0,"want":' + $len + '}'
            Send-Text $stream '500 Internal Server Error' 'application/json; charset=utf-8' $json ''
          } else {
            $json = '{"ok":true,"name":' + (ConvertTo-Json -InputObject $name -Compress) + ',"size":' + $len + '}'
            Send-Text $stream '200 OK' 'application/json; charset=utf-8' $json ''
          }
        }
      }
    }
    elseif ($path -eq '/get') {
      $name = Clean-Name $qs['name']
      $p = [IO.Path]::GetFullPath((Join-Path $shareDir $name))
      $root = [IO.Path]::GetFullPath($shareDir)
      if (-not $p.StartsWith($root)) {
        Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'not found' ''
      } elseif (Test-Path -LiteralPath $p) { Send-FileStream $stream $p (Get-Mime $name) $name }
      else { Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'not found' '' }
    }
    elseif ($path -eq '/del') {
      $name = Clean-Name $qs['name']
      $p = Join-Path $shareDir $name
      if (Test-Path -LiteralPath $p) { try { Remove-Item -LiteralPath $p -Force } catch { } }
      Send-Text $stream '200 OK' 'application/json' '{"ok":true}' ''
    }
    else {
      Send-Text $stream '404 Not Found' 'text/plain; charset=utf-8' 'not found' ''
    }
    $client.Close()
  } catch {
    if ($client) { try { $client.Close() } catch { } }
  }
}
