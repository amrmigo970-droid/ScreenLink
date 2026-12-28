using System;
using System.Collections.Generic;

namespace ScreenLink {
    // The phone's own sound, on its way to the PC's speakers. This part only keeps what
    // arrived and answers questions about it; playing it is Windows work and lives in
    // PhPlayer. Nothing here guesses a format: the rate and channels come from the phone.
    public static class PhAudio {
        static readonly object sync = new object();
        static readonly List<short> mono = new List<short>();   // interleaved, as it came
        static int srcRate = 48000, srcCh = 2;
        static long blocks = 0, bytesIn = 0, dropped = 0;
        static int lastTick = 0;
        static double level = 0, peak = 0;
        static bool wanted = false;     // the switch on the page
        static bool muted = false;
        static string err = "";

        public static bool Wanted() { lock (sync) { return wanted; } }
        public static void SetWanted(bool on) { lock (sync) { wanted = on; } }
        public static bool Muted() { lock (sync) { return muted; } }
        public static void SetMuted(bool m) { lock (sync) { muted = m; } }

        public static int Rate() { lock (sync) { return srcRate; } }
        public static int Channels() { lock (sync) { return srcCh; } }
        public static int AgeMs() {
            lock (sync) {
                if (lastTick == 0) { return -1; }
                return unchecked(Environment.TickCount - lastTick);
            }
        }
        public static bool On() { int a = AgeMs(); return (a >= 0 && a < 3000); }
        public static void Fail(string why) { lock (sync) { err = (why == null) ? "" : why; } }
        // the phone closed its sound: drop what is left so the speakers do not play stale audio
        public static void Clear() {
            lock (sync) { mono.Clear(); lastTick = 0; level = 0; peak = 0; }
        }

        public static void Put(byte[] pcm, int rate, int ch) {
            if (pcm == null || pcm.Length < 2) { return; }
            lock (sync) {
                if (rate >= 8000 && rate <= 96000) { srcRate = rate; }
                if (ch == 1 || ch == 2) { srcCh = ch; }
                int n = pcm.Length / 2;
                double pk = 0, sum = 0;
                int step = (n > 4000) ? (n / 4000) : 1;
                for (int i = 0; i + 1 < pcm.Length; i += 2 * step) {
                    short v = (short)(pcm[i] | (pcm[i + 1] << 8));
                    double a = Math.Abs((double)v) / 32768.0;
                    if (a > pk) { pk = a; }
                    sum += a;
                }
                int seen = (step > 0) ? (n / step) : 1;
                peak = pk;
                level = (level * 0.6) + ((seen > 0 ? sum / seen : 0) * 0.4);
                for (int i = 0; i + 1 < pcm.Length; i += 2) {
                    mono.Add((short)(pcm[i] | (pcm[i + 1] << 8)));
                }
                // a quarter second at 96 kHz stereo is plenty of slack; past that the PC is
                // not keeping up and old sound is worth less than the new sound
                int cap = 96000 * 2 / 4;
                while (mono.Count > cap) { mono.RemoveAt(0); dropped++; }
                blocks++;
                // whole samples only: an odd trailing byte is not sound and never plays
                bytesIn += (pcm.Length / 2) * 2;
                lastTick = Environment.TickCount;
                err = "";
            }
        }

        // the player takes what it can hold, oldest first
        public static int Take(float[] dst, int wantFrames) {
            lock (sync) {
                if (mono.Count < srcCh) { return 0; }
                int frames = mono.Count / srcCh;
                if (wantFrames > frames) { wantFrames = frames; }
                for (int f = 0; f < wantFrames; f++) {
                    int baseI = f * srcCh;
                    if (srcCh == 1) { dst[f] = mono[baseI] / 32768f; }
                    else { dst[f] = ((mono[baseI] + mono[baseI + 1]) * 0.5f) / 32768f; }
                }
                mono.RemoveRange(0, wantFrames * srcCh);
                return wantFrames;
            }
        }

        public static string Info() {
            lock (sync) {
                int age = (lastTick == 0) ? -1 : unchecked(Environment.TickCount - lastTick);
                return "{\"ok\":true,\"on\":" + ((age >= 0 && age < 3000) ? "true" : "false") +
                       ",\"wanted\":" + (wanted ? "true" : "false") +
                       ",\"muted\":" + (muted ? "true" : "false") +
                       ",\"rate\":" + srcRate + ",\"ch\":" + srcCh +
                       ",\"blocks\":" + blocks + ",\"bytes\":" + bytesIn +
                       ",\"dropped\":" + dropped +
                       ",\"queued\":" + (mono.Count / Math.Max(1, srcCh)) +
                       ",\"level\":" + Math.Round(level, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) +
                       ",\"peak\":" + Math.Round(peak, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) +
                       ",\"ageMs\":" + age +
                       ",\"err\":\"" + (err == null ? "" : err.Replace("\"", "'")) + "\"}";
            }
        }
    }
}
