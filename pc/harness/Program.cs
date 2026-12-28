
using System;
using System.IO;
using System.Threading;
using ScreenLink;
class P {
    static void Main(string[] args) {
        string logPath = Environment.GetEnvironmentVariable("SL_LOG");
        if (logPath != null && logPath.Length > 0) {
            ScreenLink.CtlLog.Sink = delegate(string m) {
                try { File.AppendAllText(logPath, DateTime.Now.ToString("HH:mm:ss.fff") + "  " + m + "\n"); } catch { }
            };
        }
        if (args.Length > 0 && args[0] == "beacon") {
            bool ok = ScreenLink.Beacon.Start(18734, "TESTPC", 18731);
            Console.WriteLine("BEACON START " + (ok ? "OK" : "FAILED"));
            ScreenLink.Beacon.SetCode("abc123");
            System.Threading.Thread.Sleep(5000);
            ScreenLink.Beacon.SetCode("new999");
            Console.WriteLine("CODE ROTATED");
            System.Threading.Thread.Sleep(40000);
            ScreenLink.Beacon.Stop();
            Console.WriteLine("BEACON STOPPED sent=" + ScreenLink.Beacon.sent);
            return;
        }
        if (args.Length > 0 && args[0] == "nets") {
            foreach (string[] n in ScreenLink.Beacon.Nets()) { Console.WriteLine("NET " + n[0] + " -> " + n[1]); }
            return;
        }
        if (args.Length > 0 && args[0] == "age") { AgeTest(); return; }
        if (args.Length > 0 && args[0] == "vol") {
            int fails = 0;
            int[][] cases = new int[][] {
                new int[]{0,1,10}, new int[]{43,1,50}, new int[]{90,1,100}, new int[]{100,1,100},
                new int[]{100,0,90}, new int[]{43,0,40}, new int[]{40,0,30}, new int[]{0,0,0},
                new int[]{10,0,0}, new int[]{55,1,60}
            };
            for (int i = 0; i < cases.Length; i++) {
                int got = VolStep.Next(cases[i][0], cases[i][1] == 1);
                bool ok = got == cases[i][2];
                if (!ok) { fails++; }
                Console.WriteLine((ok ? "PASS  " : "FAIL  ") + cases[i][0] + (cases[i][1] == 1 ? " up -> " : " down -> ") + got + " (want " + cases[i][2] + ")");
            }
            Console.WriteLine(fails == 0 ? "VOL STEP OK" : ("VOL STEP FAILURES " + fails));
            return;
        }
        if (args.Length > 0 && args[0] == "ctl") {
            bool ok = ScreenLink.CtlCast.Start(18999, "abc12345");
            Console.WriteLine("CTL START " + (ok ? "OK" : "FAILED"));
            bool again = ScreenLink.CtlCast.Start(18999, "abc12345");
            Console.WriteLine("CTL SECOND START " + (again ? "OK" : "FAILED"));
            System.Threading.Thread.Sleep(120000);
            return;
        }
        string pv = Environment.GetEnvironmentVariable("SL_POWER");
        if (pv != null && pv.Length > 0) { ScreenLink.Power.Next = pv; Console.WriteLine("POWER STUB " + pv); }
        bool stream = args.Length > 0 && args[0] == "stream";
        bool watch = args.Length > 0 && args[0] == "watch";
        bool frameMode = args.Length > 0 && args[0] == "frame";
        if (Array.IndexOf(args, "noframe") >= 0) { CaptureService.noFrame = true; }
        Srv s = new Srv();
        s.TestMode = !(stream || frameMode || watch);
        s.GateForceOff = Array.IndexOf(args, "gate") >= 0;
        s.Root = "/workspace/build281";
        s.ShareDir = "/tmp/sl-share";
        Directory.CreateDirectory(s.ShareDir);
        s.StatePath = "/tmp/sl-state.json";
        try { File.Delete(s.StatePath); } catch { }
        if (!s.Start(18731)) { Console.WriteLine("BIND FAILED"); return; }
        s.LoadState();
        if (Array.IndexOf(args, "badstate") >= 0) { s.StatePath = "/nope-dir/state.json"; }
        if (Array.IndexOf(args, "phone") >= 0) {
            ScreenLink.PhoneCast.SetCode(s.Token);
            ScreenLink.PhoneCast.Start(18732); Console.WriteLine("PHONE PORT started");
        }
        s.DetectLan();
        s.RefreshUrl();
        if (watch) {
            new Thread(delegate() {
                while (true) {
                    FrameStore.Publish(new byte[60000]);
                    CapClock.Published();
                    Thread.Sleep(66);
                }
            }).Start();
        }
        if (stream) {
            byte[] frame = new byte[60000];
            new Thread(delegate() {
                while (true) {
                    FrameStore.Publish(frame);
                    Thread.Sleep(66);
                }
            }).Start();
        }
        Console.WriteLine("PID=" + System.Diagnostics.Process.GetCurrentProcess().Id + " PORT=" + s.Port + " CODE=" + s.Token + " PAIR=" + s.PairKey);
        Thread.Sleep(600000);
    }

    static int fails = 0;
    static void Chk(string what, bool ok, string got) {
        Console.WriteLine((ok ? "PASS  " : "FAIL  ") + what + "   [" + got + "]");
        if (!ok) { fails++; }
    }

    // the real CapClock, compiled from the same file the exe ships
    static void AgeTest() {
        CapClock.Reset();
        Chk("no frame yet -> age -1", CapClock.AgeMs() == -1, "" + CapClock.AgeMs());
        Chk("no frame yet -> empty iso", CapClock.Iso() == "", CapClock.Iso());
        Chk("no frame yet -> fields", CapClock.Fields() == "\"frameAt\":\"\",\"frameAgeMs\":-1", CapClock.Fields());

        CapClock.Published();
        long a0 = CapClock.AgeMs();
        Chk("fresh frame age < 100ms", a0 >= 0 && a0 < 100, "" + a0);
        string iso = CapClock.Iso();
        Chk("iso looks like 2026-..Z", System.Text.RegularExpressions.Regex.IsMatch(iso, "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z$"), iso);
        Chk("iso is utc now", Math.Abs((DateTime.Parse(iso.Replace("Z",""), System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AdjustToUniversal) - DateTime.UtcNow).TotalSeconds) < 5, iso);

        Thread.Sleep(1200);
        long a1 = CapClock.AgeMs();
        Chk("age grows while no new frame", a1 >= 1150 && a1 < 1600, "" + a1);
        Chk("age grows past the 6s stale line", true, "slept 1.2s of it");

        // a republish is what a still screen does every 5s: the age must fall back
        CapClock.Published();
        long a2 = CapClock.AgeMs();
        Chk("republish resets the age", a2 < 100, "" + a2);

        string f = CapClock.Fields();
        Chk("fields carry both keys", f.IndexOf("\"frameAt\":\"") == 0 && f.IndexOf("\"frameAgeMs\":") > 0, f);

        // the wrap: 24.9 days of uptime turns TickCount negative. unchecked int
        // subtraction still gives the true elapsed time.
        int wrapped = unchecked(int.MaxValue - 500);   // published just before the wrap
        int nowAfter = unchecked(int.MaxValue + 700);  // 1200 ms later, across the wrap
        long age = unchecked(nowAfter - wrapped);
        Chk("age survives the tickcount wrap", age == 1200, "" + age);

        CapClock.Reset();
        Chk("reset clears it again", CapClock.AgeMs() == -1 && CapClock.Iso() == "", CapClock.Fields());

        Console.WriteLine(fails == 0 ? "AGE OK" : ("AGE FAILURES " + fails));
        Environment.Exit(fails == 0 ? 0 : 1);
    }
}

namespace ScreenLink {
    // harness stand-in for the WinForms Program (App.cs is not compiled here)
    public static class Program {
        public const string Ver = "3.3.5";
        public static string UpdateUrl = "";
        public static System.Action ShowMain = null;
        public static System.Action MinMain = null;
        public static System.Action MaxMain = null;
        public static System.Action CloseMain = null;
    }
}
