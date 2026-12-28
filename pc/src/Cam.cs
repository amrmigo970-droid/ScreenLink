using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace ScreenLink {


// The phone's camera, as the PC sees it: the phone POSTs JPEG frames, this keeps the last
// one, and the PC page shows them as one MJPEG stream. Same shape as the screen mirror in
// the other direction, so there is one idea in the program instead of two.
public class CamStore {
    static readonly object sync = new object();
    static byte[] latest = new byte[0];
    static long seq = 0;
    static int frames = 0;
    static int w = 0, h = 0;
    static string facing = "";
    static int lastTick = 0;
    static int firstTick = 0;
    static int winStart = 0, winCount = 0;
    static double fps = 0;
    static string err = "";
    // how many camera frames the PC turned away because it was closed, and when the last
    // one arrived: the card uses it to say the phone is still sending instead of guessing
    static int refused = 0;
    static int refusedTick = 0;
    // the camera switch on the PC. The phone reads it from /cam/info so it can stop
    // capturing instead of finding out from a refused frame
    public static bool Want = true;

    public static void Put(byte[] jpg, string face, int fw, int fh) {
        if (jpg == null || jpg.Length == 0) { return; }
        lock (sync) {
            int now = System.Environment.TickCount;
            latest = jpg;
            seq++;
            frames++;
            if (fw > 0) { w = fw; }
            if (fh > 0) { h = fh; }
            if (face != null && face.Length > 0) { facing = face; }
            lastTick = now;
            if (firstTick == 0) { firstTick = now; }
            if (winStart == 0) { winStart = now; winCount = 0; }
            winCount++;
            if (now - winStart >= 1000) {
                fps = Math.Round(winCount * 1000.0 / (now - winStart), 1);
                winStart = now; winCount = 0;
            }
            err = "";
        }
    }

    public static void Fail(string why) { lock (sync) { err = why == null ? "" : why; } }

    public static void Refuse() {
        lock (sync) { refused++; refusedTick = System.Environment.TickCount; }
    }

    public static readonly object SyncRoot = sync;
    public static byte[] Peek(out long s) { lock (sync) { s = seq; return latest; } }
    // caller holds SyncRoot
    public static byte[] PeekLocked(out long s) { s = seq; return latest; }

    public static void Clear() {
        lock (sync) {
            latest = new byte[0];
            seq++;
            frames = 0; w = 0; h = 0; facing = ""; fps = 0;
            lastTick = 0; firstTick = 0; winStart = 0; winCount = 0;
        }
    }

    // the tick the newest frame arrived: a recording needs the moment the picture was
    // taken, not the moment the writing loop happened to look at it
    public static int Stamp() { lock (sync) { return lastTick; } }

    public static int AgeMs() {
        lock (sync) {
            if (lastTick == 0) { return -1; }
            return unchecked(System.Environment.TickCount - lastTick);
        }
    }

    public static bool On() { int a = AgeMs(); return (a >= 0 && a < 5000); }

    public static string InfoJson() {
        lock (sync) {
            int age = (lastTick == 0) ? -1 : unchecked(System.Environment.TickCount - lastTick);
            return "{\"ok\":true,\"on\":" + ((age >= 0 && age < 5000) ? "true" : "false") +
                   ",\"facing\":\"" + facing.Replace("\"", "'") + "\"" +
                   ",\"w\":" + w + ",\"h\":" + h + ",\"frames\":" + frames +
                   ",\"fps\":" + fps.ToString(System.Globalization.CultureInfo.InvariantCulture) +
                   ",\"camon\":" + (Want ? "true" : "false") +
                   ",\"ageMs\":" + age + ",\"viewers\":" + CamStreamer.Active() +
                   ",\"refused\":" + refused +
                   ",\"refusedAgeMs\":" + ((refusedTick == 0) ? -1 : unchecked(System.Environment.TickCount - refusedTick)) +
                   ",\"err\":\"" + err.Replace("\"", "'") + "\"}";
        }
    }
}

public class CamStreamer {
    static int active = 0;
    static readonly List<System.Net.Sockets.NetworkStream> live = new List<System.Net.Sockets.NetworkStream>();
    static readonly object liveSync = new object();

    public static int Active() { return active; }

    // a code change logs everything out, this included
    public static void DropAll() {
        List<System.Net.Sockets.NetworkStream> copy;
        lock (liveSync) { copy = new List<System.Net.Sockets.NetworkStream>(live); live.Clear(); }
        for (int i = 0; i < copy.Count; i++) { try { copy[i].Close(); } catch { } }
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
            byte[] head = Encoding.ASCII.GetBytes(
                "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                "Cache-Control: no-store, no-cache\r\nPragma: no-cache\r\nConnection: close\r\n\r\n");
            s.Write(head, 0, head.Length);
            s.Flush();
            long lastSeq = -1;
            byte[] lastFrame = null;
            int lastSend = 0;
            int start = System.Environment.TickCount;
            while (true) {
                if (System.Environment.TickCount - start > 3600000) { break; }
                byte[] f;
                long sq;
                lock (CamStore.SyncRoot) { f = CamStore.PeekLocked(out sq); }
                if (f == null || f.Length == 0 || sq == lastSeq) {
                    // the camera was closed: end the stream here instead of repeating the
                    // last picture. Repeating it was what kept a dead frame on the page
                    if (!CamStore.On()) { break; }
                    // no new picture: repeat the last one so the browser's <img> keeps its
                    // connection and does not go blank while the camera is still
                    if (lastFrame == null) {
                        System.Threading.Thread.Sleep(120);
                        continue;
                    }
                    if (System.Environment.TickCount - lastSend < 1000) {
                        System.Threading.Thread.Sleep(60);
                        continue;
                    }
                    f = lastFrame;
                } else {
                    lastSeq = sq;
                    lastFrame = f;
                }
                lastSend = System.Environment.TickCount;
                byte[] h = Encoding.ASCII.GetBytes("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.Length + "\r\n\r\n");
                byte[] one = new byte[h.Length + f.Length + 2];
                Buffer.BlockCopy(h, 0, one, 0, h.Length);
                Buffer.BlockCopy(f, 0, one, h.Length, f.Length);
                one[one.Length - 2] = 13;
                one[one.Length - 1] = 10;
                s.Write(one, 0, one.Length);
                s.Flush();
            }
        } catch { }
        finally {
            System.Threading.Interlocked.Decrement(ref active);
            lock (liveSync) { live.Remove(s); }
            try { s.Close(); } catch { }
        }
    }
}
}
