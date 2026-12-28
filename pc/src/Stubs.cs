using System;
using System.Collections.Generic;

namespace ScreenLink {

// Test-only stand-ins for the Windows-only classes, so the HTTP layer can run
// and be exercised on a machine that has no screen, no audio device and no clipboard.

public class CaptureService {
    static int mon = 0;
    public static bool noFrame = false;
    public static bool RecWanted = false;
    public static volatile int RecTargetW = 1280;
    public static volatile int RecQ = 80;
    public static volatile int RecFps = 30;
    public static volatile bool RecCursorOn = true;
    public static void MakeDpiAware() { }
    public static void Start() { }
    public static void SetQuality(int w, int q) { }
    public static void Pause() { }
    public static void Resume() { }
    public static void Invalidate() { }
    public static bool Capturing() { return true; }
    public static byte[] Latest() { long sq; return FrameStore.Peek(out sq); }
    public static byte[] ShotPng() { return new byte[] { 137, 80, 78, 71 }; }
    public static string Stats() {
        string fr = noFrame ? "\"frameAt\":\"\",\"frameAgeMs\":-1" : "\"frameAt\":\"2026-12-25T17:00:00.000Z\",\"frameAgeMs\":1200";
        return "{\"capw\":960,\"caph\":540,\"srcw\":1920,\"srch\":1080,\"srcx\":0,\"srcy\":0,\"frames\":10,\"ms\":3,\"capms\":4,\"capfps\":18,\"cpu\":2,\"skip\":1,\"mon\":" + mon + "," + fr + ",\"monitors\":[]}";
    }
    public static void SetMonitor(int m) { mon = m; }
    public static int CapFps() { return 18; }
    public static int CapMsValue() { return 4; }
    public static int Quality() { return 55; }
    public static void SetFps(int f) { }
    public static int FpsCap() { return 30; }
    public static int FpsNow() { return 30; }
    public static int FrameCapTick() { return unchecked(System.Environment.TickCount - 24); }
    public static int FramePubTick() { return unchecked(System.Environment.TickCount - 12); }
    public static int EncMsNow() { return 3; }
    public static int PeriodMs() { return 33; }
    public static int WidthNow() { return 1280; }
    public static int BudgetMs() { return 33; }
    public static string AdaptNote() { return "hold 30 fps"; }
    public static long SkipCount() { return 1; }
    public static void Adapt() { }
    public static int MonitorCount() { return 2; }
    public static string MonitorsJson() {
        return "[{\"i\":1,\"x\":0,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":true},{\"i\":2,\"x\":1920,\"y\":0,\"w\":1600,\"h\":900,\"primary\":false}]";
    }
    public static int[] SelBounds() { return new int[] { 0, 0, 1920, 1080 }; }
    public static string DisplaysJson() {
        return "[{\"i\":1,\"dev\":\"DISPLAY1\",\"x\":0,\"y\":0,\"w\":1920,\"h\":1080,\"primary\":true,\"ok\":true},{\"i\":2,\"dev\":\"DISPLAY2\",\"x\":1920,\"y\":0,\"w\":1600,\"h\":900,\"primary\":false,\"ok\":true}]";
    }
    public static void ProbeDisplays() { }
    public static void LogLine(string m) { }
}

public class SessionLock {
    public static bool Stop() { return false; }
    public static void Do() { }
    public static void Restart() { }
    public static void Shutdown() { }
    public static string Fields() { return "\"lock\":false,\"lockAt\":0,\"lockInfo\":\"\""; }
}

public class Vol {
    public static int LastPct() { return 40; }
    public static bool LastMute() { return false; }
}
public class Input {
    public static void Move(double x, double y, int bx, int by, int bw, int bh) { }
    public static bool Click(double x, double y, int bx, int by, int bw, int bh, string b) { return NormButton(b) != null; }
    public static bool Button(double x, double y, int bx, int by, int bw, int bh, string b, bool down) { return NormButton(b) != null; }
    public static string ClickAt(double x,double y,int bx,int by,int bw,int bh,string b) { return NormButton(b) == null ? "fail:button" : "ok"; }
    public static string ButtonAt(double x,double y,int bx,int by,int bw,int bh,string b,bool d) { return NormButton(b) == null ? "fail:button" : "ok"; }
    public static string ClickHereAt(string b) { return NormButton(b) == null ? "fail:button" : "ok"; }
    public static string ButtonHereAt(string b,bool d) { return NormButton(b) == null ? "fail:button" : "ok"; }
    public static bool ClickHere(string b) { return NormButton(b) != null; }
    public static bool ButtonHere(string b, bool down) { return NormButton(b) != null; }
    public static string CursorAt() { return "\"atx\":960,\"aty\":540"; }
    public static bool SwapButtons() { return false; }
    public static string NormButton(string raw) {
        if (raw == null) { return null; }
        string v = raw.Trim().ToLowerInvariant();
        if (v == "right" || v == "r" || v == "2" || v == "0x8" || v == "0x0008" || v == "mouseeventf_rightdown" || v == "mouseeventf_rightup") { return "right"; }
        if (v == "left" || v == "l" || v == "1" || v == "0x2" || v == "0x0002" || v == "mouseeventf_leftdown" || v == "mouseeventf_leftup") { return "left"; }
        if (v == "middle" || v == "m" || v == "3" || v == "0x4" || v == "0x0004" || v == "0x20" || v == "0x0020" || v == "mouseeventf_middledown" || v == "mouseeventf_middleup") { return "middle"; }
        return null;
    }
    public static void Wheel(int d) { }
    public static string Key(string k) { return "ok"; }
    public const int TypeMax = 4000;
    public static int TypeText(string t) { return t == null ? 0 : t.Length; }
    public static string ForegroundTitle() { return "test window"; }
    public static string Power(string a) { return "\"ok\":true,\"action\":\"" + a + "\""; }
    public static string Volume(string a) { return "\"ok\":true,\"action\":\"" + a + "\",\"level\":40,\"mute\":false,\"muted\":false,\"before\":30,\"step\":10,\"device\":\"test device\""; }
}

// the real one runs shutdown.exe and LockWorkStation; here the answer is chosen by the test
public static class Power {
    public static string Next = "ok";
    public static string Run(string action, int waitMs) {
        if (action != "lock" && action != "shutdown" && action != "restart") { return "fail:action"; }
        return Next;
    }
}

public class Clip {
    public static string GetText() { return "clip-text"; }
    public static bool SetText(string t) { return true; }
}

public class ClipWatch {
    public static string Unescape(string t) { return t; }
    public static void Start() { }
    public static void Note(string t) { }
    public static string Info() { return "idle"; }
    public static void OnUpdate() { }
}

public class AudioTap {
    static byte[] buf = new byte[48000];
    public static void Start() { }
    public static string Info() { return "{\"rate\":44100,\"ch\":2,\"bits\":16,\"on\":true,\"pkts\":7,\"bytes\":3360,\"pktAgeMs\":40,\"device\":\"test device\",\"err\":\"\"}"; }
    public static bool On() { return true; }
    public static int PktAgeMs() { return 40; }
    public static int Rate() { return 44100; }
    public static int Channels() { return 2; }
    public static int Bits() { return 16; }
    public static long Pkts() { return 7; }
    public static long Bytes() { return 3360; }
    public static string DeviceName() { return "test device"; }
    public static bool Running() { return true; }
    public static bool Stalled() { return false; }
    public static string Error() { return ""; }
    public static void Ensure() { }
    public static void ClientUp() { }
    public static int Clients() { return 0; }
    public static void ClientDown() { }
    public static int Read(byte[] b, int len) { return 0; }
}
}

// harness stand-in: the real one talks to the Windows audio stack
public class PhPlayer {
    public static bool Running() { return false; }
    public static int MixRate() { return 48000; }
    public static int MixCh() { return 2; }
    public static int MixBits() { return 32; }
    public static string Device() { return ""; }
    public static string Error() { return ""; }
    public static long OutFrames() { return 0; }
    public static long Underruns() { return 0; }
    public static void Wake() { }
    public static void Stop() { }
    public static string Info() { return "{\"running\":false,\"mixRate\":48000,\"mixCh\":2,\"mixBits\":32,\"bufferFrames\":0,\"outFrames\":0,\"underruns\":0,\"device\":\"\",\"err\":\"\"}"; }
}
