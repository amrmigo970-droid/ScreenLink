using System;

namespace ScreenLink {

// The phone's microphone, as the PC sees it. Same shape as the camera store: the phone
// pushes blocks, this keeps the newest one, the level and the rate, and the PC page shows
// a live meter. Nothing is queued: audio that arrives late is audio nobody wants.
public class MicStore {
    static readonly object sync = new object();
    static byte[] latest = new byte[0];
    static long seq = 0;
    static long blocks = 0;
    static int rate = 16000, ch = 1;
    static int lastTick = 0;
    static double level = 0;
    static double peak = 0;
    static string err = "";
    // what the phone is really sending, so a wrong sample rate or a wrong sample format
    // can be seen in numbers instead of guessed at from the sound
    static int lastLen = 0, firstLen = 0, gapMs = 0, lastPut = 0, blocksSeen = 0;
    static long totalBytes = 0;
    static double meanAbs = 0;
    static bool mismatchLogged = false;
    static string firstHex = "";

    public static int ImpliedRate() {
        lock (sync) {
            if (gapMs <= 0 || ch <= 0 || lastLen <= 0) { return 0; }
            return (int)System.Math.Round(lastLen * 1000.0 / gapMs / (2.0 * ch));
        }
    }
    // the recorder drains this; the page only ever wants the newest block, a file wants
    // every block, in order
    static readonly System.Collections.Generic.List<byte[]> q = new System.Collections.Generic.List<byte[]>();

    public static void Put(byte[] pcm, int r, int c) {
        if (pcm == null || pcm.Length < 2) { return; }
        lock (sync) {
            int nowTick = System.Environment.TickCount;
            if (firstLen == 0) {
                firstLen = pcm.Length;
                // the first bytes of the first block, in hex: enough to tell samples from
                // a length prefix, from float, or from something compressed
                System.Text.StringBuilder hx = new System.Text.StringBuilder();
                int take = (pcm.Length < 32) ? pcm.Length : 32;
                for (int i = 0; i < take; i++) { hx.Append(pcm[i].ToString("x2")); }
                firstHex = hx.ToString();
                CtlLog.Now("mic first block: " + pcm.Length + " bytes, first 32 in hex: " + firstHex);
            }
            else if (lastPut != 0) {
                int g = unchecked(nowTick - lastPut);
                if (g > 0 && g < 2000) { gapMs = (gapMs == 0) ? g : ((gapMs * 3 + g) / 4); }
            }
            lastPut = nowTick;
            lastLen = pcm.Length;
            blocksSeen++;
            totalBytes += pcm.Length;
            latest = pcm;
            q.Add(pcm);
            while (q.Count > 400) { q.RemoveAt(0); }
            seq++;
            blocks++;
            if (r >= 8000 && r <= 48000) { rate = r; }
            if (c == 1 || c == 2) { ch = c; }
            lastTick = System.Environment.TickCount;
            // level: the loudest sample in the block, 0..1, for the meter
            double pk = 0, sum = 0;
            int n = pcm.Length / 2;
            int step = (n > 2000) ? (n / 2000) : 1;
            int seen = 0;
            for (int i = 0; i + 1 < pcm.Length; i += 2 * step) {
                short v = (short)(pcm[i] | (pcm[i + 1] << 8));
                double a = Math.Abs((double)v) / 32768.0;
                if (a > pk) { pk = a; }
                sum += a; seen++;
            }
            meanAbs = (seen > 0) ? (sum / seen) : 0;
            peak = pk;
            level = (level * 0.7) + (pk * 0.3);
            err = "";
        }
        // say once, in the log, what the phone is sending and what that implies, so a
        // mismatch with the declared rate is a number and not an opinion
        if (blocksSeen == 1 || blocksSeen % 30 == 0) {
            int imp = ImpliedRate();
            CtlLog.Tick("mic", "mic block " + lastLen + "B every " + gapMs + "ms, declared " + r + "Hz " + c +
                "ch, implied " + imp + "Hz, mean " + System.Math.Round(meanAbs, 3) +
                ", total " + totalBytes + "B in " + blocksSeen + " blocks");
        }
        if (!mismatchLogged && blocksSeen > 8) {
            int imp = ImpliedRate();
            int decl = Rate();
            if (imp > 0 && decl > 0 && System.Math.Abs(imp - decl) > (decl / 10)) {
                mismatchLogged = true;
                CtlLog.Now("mic RATE MISMATCH: the phone declares " + decl + "Hz " + Channels() +
                    "ch but " + lastLen + " bytes every " + gapMs + "ms works out to " + imp +
                    "Hz - the recording will sound wrong");
            }
        }
    }

    public static bool On() { int a = AgeMs(); return (a >= 0 && a < 3000); }
    public static int Rate() { lock (sync) { return rate; } }
    public static int Channels() { lock (sync) { return ch; } }

    // every block that arrived since the last call, oldest first
    public static byte[][] Drain() {
        lock (sync) {
            if (q.Count == 0) { return null; }
            byte[][] all = q.ToArray();
            q.Clear();
            return all;
        }
    }

    public static void Fail(string why) { lock (sync) { err = (why == null) ? "" : why; } }

    public static byte[] Peek(out long s) { lock (sync) { s = seq; return latest; } }

    public static void Clear() {
        lock (sync) {
            latest = new byte[0];
            seq++;
            blocks = 0;
            level = 0;
            peak = 0;
            lastTick = 0;
        }
    }

    public static int AgeMs() {
        lock (sync) {
            if (lastTick == 0) { return -1; }
            return unchecked(System.Environment.TickCount - lastTick);
        }
    }

    public static string InfoJson() {
        lock (sync) {
            int age = (lastTick == 0) ? -1 : unchecked(System.Environment.TickCount - lastTick);
            return "{\"ok\":true,\"on\":" + ((age >= 0 && age < 3000) ? "true" : "false") +
                   ",\"rate\":" + rate + ",\"ch\":" + ch + ",\"blocks\":" + blocks +
                   ",\"level\":" + Math.Round(level, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) +
                   ",\"peak\":" + Math.Round(peak, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) +
                   ",\"ageMs\":" + age + ",\"err\":\"" + err.Replace("\"", "'") + "\"" +
                   ",\"blockBytes\":" + lastLen + ",\"firstBlockBytes\":" + firstLen +
                   ",\"gapMs\":" + gapMs + ",\"impliedRate\":" + ImpliedRate() +
                   ",\"mean\":" + System.Math.Round(meanAbs, 3).ToString(System.Globalization.CultureInfo.InvariantCulture) +
                   ",\"totalBytes\":" + totalBytes + ",\"firstHex\":\"" + firstHex + "\"}";
        }
    }
}
}
