using System;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

namespace ScreenLink {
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
    // Returns "ok", "ok:pending", "fail:exec code=N" or "fail:exec <type>".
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

    // which speaker we are actually talking to. The friendly name lives in the device's
    // property store; if that fails we still answer with the endpoint id, so the reply
    // always says something identifying instead of nothing.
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

    // one endpoint interface, opened once and reused. Opening it on every button press
    // meant four CoCreateInstance calls per press and four interfaces that were never
    // released; that is also the only thing the audio path shares with anything else.
    static IAudioEndpointVolume cached = null;
    static readonly object vlock = new object();

    static IAudioEndpointVolume Cached() {
        lock (vlock) {
            if (cached != null) { return cached; }
            cached = Open();
            return cached;
        }
    }

    public static void Drop() { lock (vlock) { cached = null; } }

    // set an exact percentage rather than a system step: the default step is 2%, which
    // nobody can feel on a phone
    public static bool SetPct(int pct) {
        try {
            IAudioEndpointVolume v = Cached();
            if (v == null) { return false; }
            if (pct < 0) { pct = 0; }
            if (pct > 100) { pct = 100; }
            System.Guid ctx = System.Guid.Empty;
            int hr = v.SetMasterVolumeLevelScalar(pct / 100f, ref ctx);
            if (hr != 0) { Drop(); return false; }
            return true;
        } catch { Drop(); return false; }
    }

    // the last level we actually saw, so /status can report it without opening audio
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

    // One place decides what a button means. A word, a number, or the Android constant
    // all say the same thing; anything else is refused, never quietly turned into a left
    // click. A wrong button is worse than a refusal: he sees a menu open where he aimed
    // a right click, and nothing anywhere says why.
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

    // a tap means "click where the pointer is". Moving first with a missing position
    // teleported the cursor to the top-left corner, which is why the pad worked and
    // every click did nothing.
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

    // Windows' own "primary mouse button: right" setting. When it is on, the system
    // swaps primary and secondary for injected clicks too, so a correct right flag
    // still lands as a left click. Reported, never corrected: he should know.
    public static bool SwapButtons() {
        try { return GetSystemMetrics(23) != 0; } catch { return false; }
    }

    // where the pointer actually is, in screen pixels: a click that landed in the corner
    // then says so instead of looking like a dead button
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

    // The move and the press go in ONE SendInput call, in that order. Two calls let the
    // press arrive before the pointer has moved, so the click lands where the pointer was
    // a moment ago: the pad looks fine and every click misses.
    // The answer says how many events Windows accepted and the error code when it refused,
    // so a dead click stops being invisible.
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
            // ten percent per press, snapped to a multiple of ten, not the system's 2% step
            target = VolStep.Next(pct0, action == "up");
            step = 10;
            if (target == pct0) {
                // already at the end of the scale: nothing to do, and that is not a failure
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
            // a step that changed nothing is not a success. Say so, with both numbers, so
            // a wrong device or a refused call stops looking like a working button.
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
        // kept for the pages that call it: the real work lives in Power.Run
        string r = ScreenLink.Power.Run(action, 1200);
        if (r == "ok" || r == "ok:pending") { return "\"ok\":true,\"action\":\"" + action + "\""; }
        string why = r.StartsWith("fail:") ? r.Substring(5) : r;
        return "\"ok\":false,\"action\":\"" + action + "\",\"error\":\"" + why.Replace("\"", "'") + "\"";
    }
}

// One place for every power action: the HTTP route and the control socket both come here.
// lock goes through SessionLock so the frame pipeline stops and /status reports it.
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

// The phone's sound on the PC's speakers. WASAPI render client, shared mode, converting
// from whatever the phone sends to whatever the speakers ask for. Kept apart from the
// capture side: a capture client cannot be talked into playing.
public class PhPlayer {
    [System.Runtime.InteropServices.DllImport("ole32.dll")] static extern int CoInitializeEx(System.IntPtr pv, int co);
    [System.Runtime.InteropServices.DllImport("ole32.dll")] static extern void CoUninitialize();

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

    [System.Runtime.InteropServices.ComImport, System.Runtime.InteropServices.Guid("F294ACFC-3146-4483-A7BF-ADDCA7C260E2"), System.Runtime.InteropServices.InterfaceType(System.Runtime.InteropServices.ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioRenderClient {
        int GetBuffer(int frames, out System.IntPtr data);
        int ReleaseBuffer(int frames, int flags);
    }

    static System.Threading.Thread th = null;
    static volatile bool running = false;
    static volatile bool want = false;
    static readonly object sync = new object();
    static string err = "";
    static string devName = "";
    static int mixRate = 0, mixCh = 0, mixBits = 0, bufFrames = 0;
    static long outFrames = 0, underruns = 0;
    static int startedAt = 0;

    public static bool Running() { return running; }
    public static int MixRate() { return mixRate; }
    public static int MixCh() { return mixCh; }
    public static int MixBits() { return mixBits; }
    public static string Device() { return devName; }
    public static string Error() { return err; }
    public static long OutFrames() { return outFrames; }
    public static long Underruns() { return underruns; }

    public static string Info() {
        return "{\"running\":" + (running ? "true" : "false") +
               ",\"mixRate\":" + mixRate + ",\"mixCh\":" + mixCh + ",\"mixBits\":" + mixBits +
               ",\"bufferFrames\":" + bufFrames + ",\"outFrames\":" + outFrames +
               ",\"underruns\":" + underruns +
               ",\"device\":\"" + (devName == null ? "" : devName.Replace("\\", "\\\\").Replace("\"", "'")) + "\"" +
               ",\"err\":\"" + (err == null ? "" : err.Replace("\"", "'")) + "\"}";
    }

    static int lastFail = 0;
    // called when there is something to play and nothing is playing
    public static void Wake() {
        want = true;
        if (running) { return; }
        // a device that refused once is not asked again for every 20 ms block
        if (err.Length > 0) {
            int t = System.Environment.TickCount;
            if (lastFail != 0 && unchecked(t - lastFail) < 3000) { return; }
            lastFail = t;
        }
        lock (sync) {
            if (running) { return; }
            running = true;
            th = new System.Threading.Thread(Loop);
            th.IsBackground = true;
            try { th.SetApartmentState(System.Threading.ApartmentState.MTA); } catch { }
            th.Start();
        }
    }

    public static void Stop() {
        want = false;
    }

    static void Loop() {
        IAudioClient ac = null;
        try {
            try { CoInitializeEx(System.IntPtr.Zero, 0); } catch { }
            IMMDeviceEnumerator en = (IMMDeviceEnumerator)(new MMDeviceEnumeratorCo());
            IMMDevice dev;
            // 0 = eRender, 1 = eMultimedia: the speakers he hears everything else on
            if (en.GetDefaultAudioEndpoint(0, 1, out dev) != 0 || dev == null) {
                err = "no output device"; running = false; return;
            }
            object o;
            System.Guid iid = typeof(IAudioClient).GUID;
            if (dev.Activate(ref iid, 1, System.IntPtr.Zero, out o) != 0 || o == null) {
                err = "cannot open the output"; running = false; return;
            }
            ac = (IAudioClient)o;
            System.IntPtr fmt;
            if (ac.GetMixFormat(out fmt) != 0 || fmt == System.IntPtr.Zero) {
                err = "no mix format"; running = false; return;
            }
            mixCh = System.Runtime.InteropServices.Marshal.ReadInt16(fmt, 2);
            mixRate = System.Runtime.InteropServices.Marshal.ReadInt32(fmt, 4);
            mixBits = System.Runtime.InteropServices.Marshal.ReadInt16(fmt, 14);
            if (mixCh <= 0) { mixCh = 2; }
            if (mixRate <= 0) { mixRate = 48000; }
            if (mixBits <= 0) { mixBits = 32; }
            // 200 ms of buffer: enough that a late block does not click, short enough that
            // the sound stays with the picture
            long dur = 2000000L;
            int hr = ac.Initialize(0, 0, dur, 0, fmt, System.IntPtr.Zero);
            // AUDCLNT_E_BUFFER_SIZE_NOT_ALIGNED: the engine wants a whole number of its own
            // periods. Take the size it reports, ask again with that duration on a fresh client.
            if (unchecked((uint)hr) == 0x88890019u) {
                int engFrames;
                ac.GetBufferSize(out engFrames);
                long aligned = (long)((engFrames * 10000000.0 / mixRate) + 0.5);
                try { System.Runtime.InteropServices.Marshal.ReleaseComObject(ac); } catch { }
                ac = null;
                object o2;
                System.Guid iid2 = typeof(IAudioClient).GUID;
                if (dev.Activate(ref iid2, 1, System.IntPtr.Zero, out o2) == 0 && o2 != null) {
                    ac = (IAudioClient)o2;
                    hr = ac.Initialize(0, 0, aligned, 0, fmt, System.IntPtr.Zero);
                }
            }
            if (hr != 0 || ac == null) {
                err = "Initialize 0x" + hr.ToString("x");
                running = false; return;
            }
            int buf;
            ac.GetBufferSize(out buf);
            bufFrames = buf;
            object r;
            System.Guid rid = typeof(IAudioRenderClient).GUID;
            if (ac.GetService(ref rid, out r) != 0 || r == null) {
                err = "no render client"; running = false; return;
            }
            IAudioRenderClient rc = (IAudioRenderClient)r;
            if (ac.Start() != 0) { err = "cannot start"; running = false; return; }
            startedAt = System.Environment.TickCount;
            err = "";
            CtlLog.Now("phone audio out: " + mixRate + "Hz " + mixCh + "ch " + mixBits + "bit, buffer " + buf + " frames");

            System.Collections.Generic.List<float> fifo = new System.Collections.Generic.List<float>();
            float[] outF = null; short[] outS = null;
            double phase = 0;
            float[] pull = new float[16384];
            int quietMs = 0;
            while (want) {
                int pad;
                if (ac.GetCurrentPadding(out pad) != 0) { break; }
                int free = buf - pad;
                if (free <= 0) { System.Threading.Thread.Sleep(4); continue; }
                if (free > 4096) { free = 4096; }
                // top the fifo up from what the phone sent
                int srcRate = PhAudio.Rate();
                int need = (int)System.Math.Ceiling(free * (double)srcRate / mixRate) + 2;
                if (need > pull.Length) { pull = new float[need * 2]; }
                bool muted = PhAudio.Muted();
                int got = PhAudio.Take(pull, need);
                if (muted) {
                    // keep draining so the phone's queue never overflows, but throw it away:
                    // after unmuting he hears what is happening, not a minute of backlog
                    if (fifo.Count > 0) { fifo.Clear(); }
                    phase = 0;
                } else {
                    for (int i = 0; i < got; i++) { fifo.Add(pull[i]); }
                }
                if (got == 0 && fifo.Count < 4) { quietMs += 5; } else { quietMs = 0; }
                System.IntPtr p;
                if (rc.GetBuffer(free, out p) != 0 || p == System.IntPtr.Zero) { break; }
                double step = (double)srcRate / mixRate;
                int needOut = free * mixCh;
                if (outF == null || outF.Length < needOut) { outF = new float[needOut * 2]; outS = new short[needOut * 2]; }
                for (int f = 0; f < free; f++) {
                    float v = 0f;
                    if (!muted && fifo.Count > 0) {
                        int i0 = (int)phase;
                        if (i0 + 1 < fifo.Count) {
                            float a = fifo[i0], b = fifo[i0 + 1];
                            v = a + (float)((b - a) * (phase - i0));
                            phase += step;
                        } else if (i0 < fifo.Count) {
                            v = fifo[i0];
                            phase += step;
                        } else {
                            underruns++;
                            v = 0f;
                        }
                    }
                    for (int c = 0; c < mixCh; c++) {
                        if (mixBits == 32) { outF[f * mixCh + c] = v; } else { outS[f * mixCh + c] = (short)(v * 32767f); }
                    }
                }
                // one copy for the whole block instead of one call per sample
                if (mixBits == 32) { System.Runtime.InteropServices.Marshal.Copy(outF, 0, p, needOut); }
                else { System.Runtime.InteropServices.Marshal.Copy(outS, 0, p, needOut); }
                rc.ReleaseBuffer(free, 0);
                outFrames += free;
                // drop what has been played, keeping the one sample the interpolation needs
                int used = (int)phase;
                if (used > 0 && used <= fifo.Count) { fifo.RemoveRange(0, used); phase -= used; }
                // nothing arriving for five seconds: let go of the speakers
                if (quietMs > 5000) { break; }
                System.Threading.Thread.Sleep(4);
            }
            try { ac.Stop(); } catch { }
        } catch (System.Exception ex) {
            err = ex.GetType().Name + ": " + ex.Message;
        } finally {
            running = false;
            try { if (ac != null) { System.Runtime.InteropServices.Marshal.ReleaseComObject(ac); } } catch { }
            try { CoUninitialize(); } catch { }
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
        // no listener means no reason to keep pulling audio out of the sound card: an 8 ms
        // poll with nobody on the other end was a permanent cost for nothing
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
                    CtlLog.Now("audio " + names[i] + ": activate failed " + Hex(hr));
                    continue;
                }
                IAudioClient a = (IAudioClient)o;
                System.IntPtr pwfx = System.IntPtr.Zero;
                hr = a.GetMixFormat(out pwfx);
                if (hr != 0 || pwfx == System.IntPtr.Zero) {
                    tried = names[i] + ":mixformat " + Hex(hr);
                    lastError = tried;
                    CtlLog.Now("audio " + names[i] + ": mix format failed " + Hex(hr));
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
                        CtlLog.Now("audio " + names[i] + ": initialize try " + (m + 1) + " failed " + Hex(hr2) +
                                " (mix " + wf.nSamplesPerSec + "Hz " + wf.nChannels + "ch " + wf.wBitsPerSample + "bit)");
                        continue;
                    }
                    System.Guid iid2 = typeof(IAudioCaptureClient).GUID;
                    object svc = null;
                    int hr3 = a.GetService(ref iid2, out svc);
                    if (hr3 != 0 || svc == null) {
                        tried = names[i] + ":service " + Hex(hr3);
                        lastError = tried;
                        CtlLog.Now("audio " + names[i] + ": capture service failed " + Hex(hr3));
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
                CtlLog.Now("audio capture FAILED: " + lastError);
                running = false;
                return;
            }

            formatKnown = true;
            int hrS = ac.Start();
            if (hrS != 0) {
                lastError = "start " + Hex(hrS);
                CtlLog.Now("audio capture start failed " + Hex(hrS) + " on " + lastDevice);
                running = false;
                return;
            }
            lastError = "";
            CtlLog.Now("audio capture running: " + lastDevice + " " + sampleRate + "Hz " + channels + "ch " + bits + "bit");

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
                            CtlLog.Now("audio capture STALLED: " + lastError + " on " + lastDevice);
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
                        CtlLog.Now("audio capture recovered on " + lastDevice);
                    }
                }
                cap.ReleaseBuffer(frames);
            }
        } catch (System.Exception ex) {
            lastError = ex.GetType().Name + ": " + ex.Message;
            CtlLog.Now("audio capture EXCEPTION: " + lastError);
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
        // a copy of a file is not text. Explorer puts the file's path on the clipboard as
        // text as well, and that path must not arrive on the phone as something to paste.
        bool fileCopy = false;
        try { fileCopy = System.Windows.Forms.Clipboard.ContainsFileDropList(); } catch { }
        if (!fileCopy) { try { fileCopy = ClipStore.LooksLikeFile(t); } catch { } }
        if (fileCopy) { lastInfo = "file copy skipped"; return; }
        if (lastApplied.Length > 0 && t == lastApplied) { lastInfo = "loop skip"; return; }
        if (t.Length > MaxChars) {
            lastInfo = "too large " + t.Length;
            try { Srv.PushToPhone("C! " + t.Length); } catch { }
            return;
        }
        lastInfo = "sent " + t.Length;
        try { Srv.PushToPhone("C " + Escape(t)); } catch { }
    }
}

public class CaptureService {

    // The clipboard is a Windows thing, so the wiring lives here and the store stays
    // portable: one place reads, one place writes, and the history logic is shared.
    static bool clipWired = false;
    public static void WireClipboard() {
        if (clipWired) { return; }
        clipWired = true;
        // a file copied in Explorer also puts its path in the text clipboard, so the text
        // reader alone cannot tell a copy of a file from a copy of a sentence. The file
        // list is the honest signal: when it is there, this is a file copy.
        ClipStore.Probe = delegate() {
            try {
                if (System.Windows.Forms.Clipboard.ContainsFileDropList()) {
                    System.Collections.Specialized.StringCollection sc = System.Windows.Forms.Clipboard.GetFileDropList();
                    if (sc != null && sc.Count > 0) {
                        ClipStore.Snap s = new ClipStore.Snap();
                        s.Kind = "file";
                        s.Text = sc[0];
                        return s;
                    }
                }
                if (System.Windows.Forms.Clipboard.ContainsText()) {
                    ClipStore.Snap t = new ClipStore.Snap();
                    t.Kind = "text";
                    t.Text = System.Windows.Forms.Clipboard.GetText();
                    return t;
                }
            } catch { }
            return null;
        };
        ClipStore.Reader = delegate() {
            try {
                if (!System.Windows.Forms.Clipboard.ContainsText()) { return null; }
                return System.Windows.Forms.Clipboard.GetText();
            } catch { return null; }
        };
        ClipStore.Writer = delegate(string t) {
            try { System.Windows.Forms.Clipboard.SetText(t == null ? "" : t); } catch { }
        };
        try { ClipStore.StartPoller(); } catch { }
    }

    [System.Runtime.InteropServices.DllImport("winmm.dll")] static extern int timeBeginPeriod(int ms);
    [System.Runtime.InteropServices.DllImport("winmm.dll")] static extern int timeEndPeriod(int ms);
    static bool hiRes = false;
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
    // 960/50 is the setting that kept his machine at its old cost. 1280/60 looked sharper
    // but the decode on his phone pushed the PC to 40%, so sharpness does not get to win by
    // default: the phone asks for more with /quality, and the value sticks in state.json.
    static volatile int targetW = 960;
    static volatile int quality = 50;
    // 60 is the ceiling, not a target: the loop still sleeps only what is left of
    // 1000/60 and never sleeps at all when capture itself takes longer than that
    static volatile int maxFps = 30;
    static volatile int monitor = 0;
    // a recording needs frames even when no phone is watching the mirror
    public static volatile bool RecWanted = false;
    // recording quality: width 0 means the screen's own width, q is the jpeg level,
    // fps the ceiling. Separate from the stream settings so a recording is not
    // limited to the small picture the phone mirror uses.
    // the default is 720p at the lower of the two jpeg levels: the full screen at 92
    // could not be captured and encoded fast enough, which is where the judder came from
    public static volatile int RecTargetW = 1280;
    public static volatile int RecQ = 80;
    public static volatile int RecFps = 30;
    // the recording's own pointer switch. There is one capture for both the stream and the
    // recording, so a pointer asked for by either one is painted into the frame.
    public static volatile bool RecCursorOn = true;
    static int frameW = 0, frameH = 0, srcW = 0, srcH = 0;
    static long frameNo = 0;
    static double capMs = 0, encMs = 0, fps = 0;
    // what the capture loop is actually doing, for /status: the period it was given, the
    // period it really achieved, and the last thing the adaptor decided
    static double periodMs = 0;
    static volatile int capBudget = 0;
    static string adaptNote = "hold";
    // the tick the frame now on the wire was captured, and the tick it was published
    static volatile int pendCapTick = 0;
    static volatile int frameCapTick = 0;
    static volatile int framePubTick = 0;
    public static int FrameCapTick() { return frameCapTick; }
    public static int FramePubTick() { return framePubTick; }
    public static int EncMsNow() { return (int)encMs; }
    public static int PeriodMs() { try { return (int)System.Math.Round(periodMs); } catch { return 0; } }
    public static int BudgetMs() { return capBudget; }
    public static string AdaptNote() { return adaptNote; }
    public static long SkipCount() { return skippedFrames; }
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

    // the ceiling he can change at runtime, and the number the adaptor is allowed to use
    static volatile int fpsCap = 30;
    public static void SetFps(int f) {
        if (f < 5) { f = 5; }
        if (f > 60) { f = 60; }
        fpsCap = f;
        if (maxFps > fpsCap) { maxFps = fpsCap; }
    }
    public static int FpsCap() { return fpsCap; }
    public static int FpsNow() { return maxFps; }

    // The queue is the truth: if frames are piling up while a write is in flight, sending
    // fewer of them is better than sending them late. It climbs back when the queue is quiet.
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
    // force the next capture to be encoded even if the picture has not changed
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

    // the three numbers the phone's diagnostics line shows, on their own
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
        try { WireClipboard(); } catch { }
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

    [System.Runtime.InteropServices.StructLayout(System.Runtime.InteropServices.LayoutKind.Sequential)]
    struct CURSPOT { public int X; public int Y; }
    struct ICONINFO {
        public int fIcon; public int xHotspot; public int yHotspot;
        public System.IntPtr hbmMask; public System.IntPtr hbmColor;
    }
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool GetIconInfo(System.IntPtr hIcon, out ICONINFO piconinfo);
    struct CURSORINFO { public int cbSize; public int flags; public System.IntPtr hCursor; public CURSPOT ptScreenPos; }
    [System.Runtime.InteropServices.DllImport("user32.dll", EntryPoint = "GetCursorPos")] static extern bool GetCursorPos2(out CURSPOT p);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool GetCursorInfo(ref CURSORINFO pci);
    [System.Runtime.InteropServices.DllImport("user32.dll")] static extern bool DrawIconEx(System.IntPtr hdc, int x, int y,
        System.IntPtr hIcon, int cx, int cy, int istep, System.IntPtr hbrFlickerFree, int diFlags);

    // The pointer is not part of a screen blit: Windows draws it on top of the desktop, not
    // into the DC we copy. With the setting on, the arrow is painted into the frame here so
    // the phone shows where the mouse is. Off by default: it costs a little per frame and
    // some people want the pointer out of the picture.
    // where the pointer is inside the captured rectangle, and the handle to draw
    // what the pointer code did, once a second at most, with the numbers that decide it
    public static long CursorSamples = 0, CursorDrawn = 0, CursorMissed = 0;
    static void CursorLog(bool drew, string why) {
        if (drew) { CursorDrawn++; } else { CursorMissed++; }
        CtlLog.Tick("cursor", (drew ? "cursor drawn: " : "cursor not drawn: ") + why +
            " | samples=" + CursorSamples + " drawn=" + CursorDrawn + " missed=" + CursorMissed);
    }

    static bool PointerAt(System.Drawing.Rectangle r, int w, int h, out int x, out int y, out System.IntPtr hcur) {
        x = 0; y = 0; hcur = System.IntPtr.Zero;
        try {
            CursorSamples++;
            CURSORINFO ci = new CURSORINFO();
            ci.cbSize = System.Runtime.InteropServices.Marshal.SizeOf(typeof(CURSORINFO));
            if (!GetCursorInfo(ref ci)) { CursorLog(false, "GetCursorInfo failed"); return false; }
            if ((ci.flags & 1) == 0) { CursorLog(false, "cursor hidden (flags=" + ci.flags + ")"); return false; }  // CURSOR_SHOWING
            CURSPOT p;
            if (!GetCursorPos2(out p)) { CursorLog(false, "GetCursorPos failed"); return false; }
            // the hotspot is what turns the pointer's position into the icon's corner
            int hx = 0, hy = 0;
            ICONINFO ii;
            if (GetIconInfo(ci.hCursor, out ii)) {
                hx = ii.xHotspot; hy = ii.yHotspot;
                try { if (ii.hbmMask != System.IntPtr.Zero) { DeleteObject(ii.hbmMask); } } catch { }
                try { if (ii.hbmColor != System.IntPtr.Zero) { DeleteObject(ii.hbmColor); } } catch { }
            }
            bool inside = Pointer.XY(p.X, p.Y, hx, hy, r.X, r.Y, r.Width, r.Height, w, h, out x, out y);
            string nums = "cursor " + p.X + "," + p.Y + " hotspot " + hx + "," + hy +
                          " rect " + r.X + "," + r.Y + " " + r.Width + "x" + r.Height +
                          " frame " + w + "x" + h + " -> " + x + "," + y;
            if (!inside) { CursorLog(false, "outside the frame: " + nums); return false; }
            hcur = ci.hCursor;
            CursorLog(true, nums);
            return true;
        } catch { return false; }
    }

    // The DC the screen was just blitted into. Painting the pointer here, into the same
    // pixels the frame is made of, is the reliable way: a bitmap that comes back from
    // Image.FromHbitmap carries a transparent alpha channel, and drawing onto that surface
    // can leave the pointer invisible once the frame is turned into a JPEG.
    static bool DrawPointerDC(System.IntPtr hdc, System.Drawing.Rectangle r, int w, int h) {
        if (hdc == System.IntPtr.Zero) { return false; }
        int x, y; System.IntPtr hcur;
        if (!PointerAt(r, w, h, out x, out y, out hcur)) { return false; }
        bool ok = false;
        try { ok = DrawIconEx(hdc, x, y, hcur, 0, 0, 0, System.IntPtr.Zero, 0x0003); } catch { ok = false; }
        if (!ok) { CtlLog.Tick("cursordraw", "DrawIconEx into the frame DC failed at " + x + "," + y); }
        return ok;
    }

    static void DrawPointer(System.Drawing.Bitmap bmp, System.Drawing.Rectangle r) {
        if (bmp == null) { return; }
        int x, y; System.IntPtr hcur;
        if (!PointerAt(r, bmp.Width, bmp.Height, out x, out y, out hcur)) { return; }
        try {
            using (System.Drawing.Graphics g = System.Drawing.Graphics.FromImage(bmp)) {
                System.IntPtr hdc = g.GetHdc();
                bool ok = false;
                try { ok = DrawIconEx(hdc, x, y, hcur, 0, 0, 0, System.IntPtr.Zero, 0x0003); }
                finally { g.ReleaseHdc(hdc); }
                if (!ok) { CtlLog.Tick("cursordraw", "DrawIconEx into the bitmap failed at " + x + "," + y); }
            }
        } catch { }
    }


    static void CaptureLoop() {
        while (running) {
            if (paused || SessionLock.Stop()) { System.Threading.Thread.Sleep(120); continue; }
            // a fallback picture request counts as a reason to capture even with no stream
            if (viewersOnly && Streamer.Active() == 0 && !shotWanted && !RecWanted) {
                // nothing is watching and nothing is recording: no capture, no encode,
                // and the system timer goes back to its normal resolution
                if (hiRes) { try { timeEndPeriod(1); } catch { } hiRes = false; }
                System.Threading.Thread.Sleep(250);
                continue;
            }
            if (!hiRes) { try { timeBeginPeriod(1); } catch { } hiRes = true; }
            long t0 = System.Environment.TickCount;
            try {
                System.Drawing.Rectangle r = GetBounds();
                int bw = r.Width, bh = r.Height;
                // the display he picked is not attached. Never quietly capture a different
                // one: push a marked frame that names the display that is missing.
                if (bw <= 0 || bh <= 0) { MissingFrame(); System.Threading.Thread.Sleep(400); continue; }

                FrameBuf buf;
                lock (qSync) { buf = freeBuf; freeBuf = null; }

                int tw = RecWanted ? RecTargetW : targetW;
                if (tw <= 0 || tw > bw) { tw = bw; }
                int th = (int)System.Math.Round((double)bh * tw / bw);
                if (th < 1) { th = 1; }

                bool done = false;
                bool drewPointer = false;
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
                // the combined frame is already built from every display. The single-monitor
                // blit below reads from the primary display's DC only, so running it here
                // overwrote the composed frame with screen 1 plus black - which is exactly
                // what "both screens" showed.
                if (!done && srcDC != System.IntPtr.Zero) {
                    if (memDC == System.IntPtr.Zero) { memDC = CreateCompatibleDC(srcDC); }
                    if (memDC != System.IntPtr.Zero) {
                        // Take the display at its own size, 1:1, and let the encoder do the one
                        // downscale. Downscaling here with HALFTONE cost more per frame than
                        // capturing both displays at once: a 1920x1080 HALFTONE shrink every
                        // frame is the slowest thing in the loop, and the combined path never
                        // pays it because it blits 1:1 and scales once in the encoder.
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
                                // the pointer goes into the same pixels the screen was just
                                // drawn into, before the frame is copied out of the DC
                                bool wantP = (Srv.I != null && Srv.I.CursorOn) || (RecWanted && RecCursorOn);
                                // only a pointer that really went in counts as drawn: a
                                // refused DrawIconEx must leave the bitmap path open
                                if (wantP) { drewPointer = DrawPointerDC(memDC, r, dw, dh); }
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

                bool wantPointer = (Srv.I != null && Srv.I.CursorOn) || (RecWanted && RecCursorOn);
                if (wantPointer && !drewPointer && buf != null && buf.bmp != null) { DrawPointer(buf.bmp, r); }
                drewPointer = false;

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
                // once a second, let the queue decide how many frames we are allowed
                int nowTick = System.Environment.TickCount;
                if (unchecked(nowTick - lastAdaptTick) >= 1000) {
                    lastAdaptTick = nowTick;
                    Adapt();
                }
                int budget = 1000 / System.Math.Max(1, maxFps);
                // 3.1.16 halved this whenever capture and encode each looked cheap on their
                // own. At 1920x1080 the two stages together cost more than the halved period,
                // so the loop stopped keeping up and the published rate fell through the
                // floor. The rate he actually gets is worth more than a few ms of latency:
                // the cap stays at 1000/maxFps and only the capture cost is subtracted.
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
                int tw = RecWanted ? RecTargetW : targetW;
                int q = RecWanted ? RecQ : quality;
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
                        // Bilinear on a big shrink is what makes a shared screen look soft and
                        // aliased. A real shrink (more than a quarter off) gets the good filter;
                        // a light one keeps the cheap one, because there the two look the same.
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

public class ClipHidden : System.Windows.Forms.Form {
    protected override void WndProc(ref System.Windows.Forms.Message m) {
        if (m.Msg == 0x031D) {
            try { ClipWatch.OnUpdate(); } catch { }
        }
        base.WndProc(ref m);
    }
}

}
