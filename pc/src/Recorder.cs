using System;
using System.Collections.Generic;
using System.IO;
using System.Text;

namespace ScreenLink {


// Screen recording with no install and no ffmpeg: the JPEG frames the server already
// encodes are written straight into an MJPEG AVI. Every Windows player opens those
// (Films & TV, Media Player, VLC), and the phone's own camera frames go into the same
// container. One writer, one file format, nothing to install.
//
// C# 5 on purpose: the same file is pasted into server.ps1's inline block, which compiles
// with Add-Type at C# 5.
public class AviWriter {
    FileStream fs;
    BinaryWriter bw;
    int frameW = 0, frameH = 0, targetFps = 15;
    int frames = 0;
    long moviFourccPos = 0, moviSizePos = 0, riffSizePos = 0, avihPos = 0, strhPos = 0;
    int maxFrame = 0;
    List<int> off = new List<int>();
    List<int> len = new List<int>();
    List<int> flags = new List<int>();
    List<string> ids = new List<string>();
    string path = "";
    // audio: 0 means the file has no sound at all
    int aRate = 0, aCh = 1;
    long aHdrPos = 0, aStrhPos = 0;
    long aBytes = 0;
    int aBlocks = 0;

    public string Path { get { return path; } }
    public int Frames { get { return frames; } }
    public bool HasAudio { get { return aRate > 0; } }

    public AviWriter(string p, int w, int h, int fps, int audioRate, int audioCh) {
        path = p;
        frameW = w; frameH = h; targetFps = (fps > 0) ? fps : 15;
        aRate = (audioRate > 0) ? audioRate : 0;
        aCh = (audioCh > 0) ? audioCh : 1;
        fs = new FileStream(p, FileMode.Create, FileAccess.ReadWrite, FileShare.Read);
        bw = new BinaryWriter(fs);
        WriteHeader();
    }

    void Tag(string t) {
        byte[] b = Encoding.ASCII.GetBytes(t);
        bw.Write(b, 0, 4);
    }

    void WriteHeader() {
        Tag("RIFF"); riffSizePos = fs.Position; bw.Write((uint)0); Tag("AVI ");
        Tag("LIST"); long hdrlSizePos = fs.Position; bw.Write((uint)0); Tag("hdrl");

        Tag("avih"); bw.Write((uint)56); avihPos = fs.Position;
        bw.Write((uint)(1000000 / Math.Max(1, targetFps)));
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0x10);
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)((aRate > 0) ? 2 : 1));
        bw.Write((uint)0); bw.Write((uint)frameW); bw.Write((uint)frameH);
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0);

        // ---- video stream ----
        Tag("LIST"); long strlSizePos = fs.Position; bw.Write((uint)0); Tag("strl");
        Tag("strh"); bw.Write((uint)56); strhPos = fs.Position;
        Tag("vids"); Tag("MJPG");
        bw.Write((uint)0); bw.Write((ushort)0); bw.Write((ushort)0);
        bw.Write((uint)0);
        bw.Write((uint)1000);
        bw.Write((uint)(1000 * Math.Max(1, targetFps)));
        bw.Write((uint)0);
        bw.Write((uint)0);
        bw.Write((uint)0);
        bw.Write((uint)0xFFFFFFFF);
        bw.Write((uint)0);
        bw.Write((ushort)0); bw.Write((ushort)0);
        bw.Write((ushort)frameW); bw.Write((ushort)frameH);
        Tag("strf"); bw.Write((uint)40);
        bw.Write((uint)40); bw.Write((int)frameW); bw.Write((int)frameH);
        bw.Write((ushort)1); bw.Write((ushort)24);
        Tag("MJPG");
        bw.Write((uint)(frameW * frameH * 3));
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0);
        long afterStrl = fs.Position;
        fs.Position = strlSizePos; bw.Write((uint)(afterStrl - (strlSizePos + 4)));
        fs.Position = afterStrl;

        // ---- audio stream: PCM, the same 16-bit mono the phone sends ----
        if (aRate > 0) {
            int blockAlign = 2 * aCh;
            Tag("LIST"); long aStrlPos = fs.Position; bw.Write((uint)0); Tag("strl");
            Tag("strh"); bw.Write((uint)56); aStrhPos = fs.Position;
            Tag("auds"); Tag("PCM ");
            bw.Write((uint)0); bw.Write((ushort)0); bw.Write((ushort)0);
            bw.Write((uint)0);
            bw.Write((uint)blockAlign);
            bw.Write((uint)(aRate * blockAlign));
            bw.Write((uint)0);
            bw.Write((uint)0);
            bw.Write((uint)0);
            bw.Write((uint)0xFFFFFFFF);
            bw.Write((uint)blockAlign);
            bw.Write((ushort)0); bw.Write((ushort)0); bw.Write((ushort)0); bw.Write((ushort)0);
            Tag("strf"); bw.Write((uint)18);
            aHdrPos = fs.Position;
            bw.Write((ushort)1);
            bw.Write((ushort)aCh);
            bw.Write((uint)aRate);
            bw.Write((uint)(aRate * blockAlign));
            bw.Write((ushort)blockAlign);
            bw.Write((ushort)16);
            bw.Write((ushort)0);
            long afterAStrl = fs.Position;
            fs.Position = aStrlPos; bw.Write((uint)(afterAStrl - (aStrlPos + 4)));
            fs.Position = afterAStrl;
        }

        long afterHdrl = fs.Position;
        fs.Position = hdrlSizePos; bw.Write((uint)(afterHdrl - (hdrlSizePos + 4)));
        fs.Position = afterHdrl;

        Tag("LIST"); moviSizePos = fs.Position; bw.Write((uint)0);
        moviFourccPos = fs.Position; Tag("movi");
    }

    void Chunk(string id, byte[] data) {
        long pos = fs.Position;
        Tag(id);
        bw.Write((uint)data.Length);
        bw.Write(data, 0, data.Length);
        if ((data.Length & 1) == 1) { bw.Write((byte)0); }
        off.Add((int)(pos - moviFourccPos));
        len.Add(data.Length);
        flags.Add(0x10);
        ids.Add(id);
    }

    public void AddFrame(byte[] jpg) {
        if (jpg == null || jpg.Length == 0) { return; }
        WriteOne(jpg);
    }

    void WriteOne(byte[] jpg) {
        Chunk("00dc", jpg);
        frames++;
        if (jpg.Length > maxFrame) { maxFrame = jpg.Length; }
    }

    // One frame, with the moment the screen or the camera actually produced it. An AVI
    // plays at a fixed rate, so the file says nothing about when a frame arrived: the
    // only way the picture keeps the timing it had is to put each frame at the index its
    // real time earns, and to hold the previous picture over any gap. Writing whatever
    // the loop could grab, one per tick, made the file play at the speed of the loop.
    byte[] lastJpg = null;
    long written = 0;
    public void AddFrameAt(byte[] jpg, long msSinceStart) {
        if (jpg == null || jpg.Length == 0) { return; }
        if (msSinceStart < 0) { msSinceStart = 0; }
        long target = (long)(msSinceStart * (double)targetFps / 1000.0 + 0.5);
        if (target < written) { return; }              // late: the timeline is already past it
        byte[] hold = lastJpg;
        while (written < target && hold != null) { WriteOne(hold); written++; }
        WriteOne(jpg);
        written++;
        lastJpg = jpg;
    }

    // one block of PCM, written where it belongs in the stream
    public int AudioBytesPerSecond() { return (aRate > 0) ? (aRate * 2 * aCh) : 0; }

    // write silence up to the byte count the elapsed time asks for; one second at a time
    // is the most this will add in a single call
    public void PadAudioTo(long bytes) {
        if (aRate <= 0) { return; }
        long gap = bytes - aBytes;
        if (gap < 2) { return; }
        long cap = (long)AudioBytesPerSecond();
        if (cap <= 0) { return; }
        if (gap > cap) { gap = cap; }
        gap -= gap % (2 * aCh);
        if (gap < 2) { return; }
        Chunk("01wb", new byte[gap]);
        aBytes += gap;
    }

    public void AddAudio(byte[] pcm) {
        if (aRate <= 0 || pcm == null || pcm.Length == 0) { return; }
        Chunk("01wb", pcm);
        aBytes += pcm.Length;
        aBlocks++;
    }

    public void Close(long durationMs) {
        if (fs == null) { return; }
        long moviEnd = fs.Position;
        int n = off.Count;
        Tag("idx1");
        bw.Write((uint)(n * 16));
        for (int i = 0; i < n; i++) {
            // the id is not stored per entry; derive it from the order they were written
            Tag(ids[i]);
            bw.Write((uint)flags[i]);
            bw.Write((uint)off[i]);
            bw.Write((uint)len[i]);
        }
        long fileEnd = fs.Position;

        int rate = 1000 * Math.Max(1, targetFps);
        if (durationMs > 0 && frames > 0) {
            double r = frames * 1000.0 * 1000.0 / durationMs;
            rate = (int)Math.Round(r);
            if (rate < 1) { rate = 1; }
        }
        int usec = (int)Math.Round(1000000.0 * 1000.0 / rate);
        if (usec < 1) { usec = 1; }

        fs.Position = avihPos;
        bw.Write((uint)usec);
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0x10);
        bw.Write((uint)frames); bw.Write((uint)0); bw.Write((uint)((aRate > 0) ? 2 : 1));
        bw.Write((uint)maxFrame); bw.Write((uint)frameW); bw.Write((uint)frameH);
        bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0); bw.Write((uint)0);

        fs.Position = strhPos;
        Tag("vids"); Tag("MJPG");
        bw.Write((uint)0); bw.Write((ushort)0); bw.Write((ushort)0);
        bw.Write((uint)0);
        bw.Write((uint)1000);
        bw.Write((uint)rate);
        bw.Write((uint)0);
        bw.Write((uint)frames);
        bw.Write((uint)maxFrame);
        bw.Write((uint)0xFFFFFFFF);
        bw.Write((uint)0);
        bw.Write((ushort)0); bw.Write((ushort)0);
        bw.Write((ushort)frameW); bw.Write((ushort)frameH);

        if (aRate > 0) {
            int blockAlign = 2 * aCh;
            fs.Position = aStrhPos;
            Tag("auds"); Tag("PCM ");
            bw.Write((uint)0); bw.Write((ushort)0); bw.Write((ushort)0);
            bw.Write((uint)0);
            bw.Write((uint)blockAlign);
            bw.Write((uint)(aRate * blockAlign));
            bw.Write((uint)0);
            bw.Write((uint)(aBytes / Math.Max(1, blockAlign)));
            bw.Write((uint)4096);
            bw.Write((uint)0xFFFFFFFF);
            bw.Write((uint)blockAlign);
            bw.Write((ushort)0); bw.Write((ushort)0); bw.Write((ushort)0); bw.Write((ushort)0);
        }

        fs.Position = moviSizePos; bw.Write((uint)(moviEnd - (moviSizePos + 4)));
        fs.Position = riffSizePos; bw.Write((uint)(fileEnd - 8));

        try { bw.Flush(); } catch { }
        try { fs.Flush(true); } catch { }
        try { fs.Close(); } catch { }
        fs = null;
    }

    // what a recordings list needs out of a file nobody kept a note about
    public static bool Info(string path, out int w, out int h, out int nframes, out double secs) {
        w = 0; h = 0; nframes = 0; secs = 0;
        try {
            byte[] b = new byte[4096];
            int got = 0;
            using (FileStream f = File.OpenRead(path)) {
                int n;
                while (got < b.Length) {
                    n = f.Read(b, got, b.Length - got);
                    if (n <= 0) { break; }
                    got += n;
                }
            }
            int av = Find(b, got, "avih");
            int st = Find(b, got, "strh");
            if (av < 0 || st < 0) { return false; }
            int a = av + 8;
            nframes = (int)ReadU32(b, a + 16);
            w = (int)ReadU32(b, a + 32);
            h = (int)ReadU32(b, a + 36);
            int s = st + 8;
            int scale = (int)ReadU32(b, s + 20);
            int rate = (int)ReadU32(b, s + 24);
            int length = (int)ReadU32(b, s + 32);
            if (length > 0) { nframes = length; }
            if (rate > 0) { secs = (double)nframes * scale / rate; }
            return true;
        } catch { return false; }
    }

    static int Find(byte[] b, int len, string tag) {
        for (int i = 0; i + 4 <= len; i++) {
            if (b[i] == (byte)tag[0] && b[i + 1] == (byte)tag[1] && b[i + 2] == (byte)tag[2] && b[i + 3] == (byte)tag[3]) { return i; }
        }
        return -1;
    }

    static uint ReadU32(byte[] b, int i) {
        if (i < 0 || i + 4 > b.Length) { return 0; }
        return (uint)(b[i] | (b[i + 1] << 8) | (b[i + 2] << 16) | (b[i + 3] << 24));
    }

    public static bool JpegSize(byte[] b, out int w, out int h) {
        w = 0; h = 0;
        if (b == null || b.Length < 4) { return false; }
        if (b[0] != 0xFF || b[1] != 0xD8) { return false; }
        int i = 2;
        while (i + 9 < b.Length) {
            if (b[i] != 0xFF) { i++; continue; }
            int m = b[i + 1];
            if (m == 0xD8 || m == 0x01 || (m >= 0xD0 && m <= 0xD7)) { i += 2; continue; }
            int seg = (b[i + 2] << 8) | b[i + 3];
            if (seg < 2) { return false; }
            bool sof = (m >= 0xC0 && m <= 0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC);
            if (sof) {
                h = (b[i + 5] << 8) | b[i + 6];
                w = (b[i + 7] << 8) | b[i + 8];
                return (w > 0 && h > 0);
            }
            i += 2 + seg;
        }
        return false;
    }
}

// The one button: the phone says start, the frames the program is already handling go into
// a file in the recordings folder, the phone says stop and gets the name and the size back.
public class RecMgr {
    static readonly object sync = new object();
    static AviWriter w = null;
    static System.Threading.Thread th = null;
    static volatile bool rec = false;
    static string id = "", file = "", source = "", err = "";
    static int startTick = 0;
    static long lastSeq = -1, lastAppend = 0;
    static int fps = 15;
    static long bytes = 0;
    static int maxMinutes = 90;
    public static string Root = "";

    public static string Dir() {
        string d = "";
        try { if (System.IO.Directory.Exists("D:\\")) { d = "D:\\ScreenLink\\Recordings"; } } catch { }
        if (d.Length == 0) { d = System.IO.Path.Combine(Root.Length > 0 ? Root : ".", "Recordings"); }
        try { if (!System.IO.Directory.Exists(d)) { System.IO.Directory.CreateDirectory(d); } } catch { }
        return d;
    }

    public static bool On() { return rec; }

    public static string Start(string src, string wantName) {
        lock (sync) {
            if (rec) { return "{\"ok\":false,\"error\":\"already_recording\",\"id\":\"" + id + "\"}"; }
            string s = (src == "camera") ? "camera" : "screen";
            byte[] probe = null;
            long sq;
            if (s == "camera") { probe = CamStore.Peek(out sq); } else { probe = FrameStore.Peek(out sq); }
            int pw = 0, ph = 0;
            bool haveProbe = (probe != null && probe.Length > 0 && AviWriter.JpegSize(probe, out pw, out ph));
            string dir = Dir();
            string stamp = DateTime.Now.ToString("yyyy-MM-dd_HH-mm-ss");
            string baseName = (wantName == null) ? "" : wantName.Trim();
            for (int i = 0; i < baseName.Length; i++) {
                char c = baseName[i];
                if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_' || c == ' ')) {
                    baseName = baseName.Remove(i, 1); i--;
                }
            }
            if (baseName.Length > 40) { baseName = baseName.Substring(0, 40); }
            baseName = baseName.Replace(' ', '-');
            string name = (baseName.Length > 0) ? (baseName + "_" + stamp) : ("ScreenLink_" + stamp + "_" + s);
            string path = System.IO.Path.Combine(dir, name + ".avi");
            int aRate = 0, aCh = 1;
            bool withAudio = false;
            try { withAudio = MicStore.On(); } catch { }
            // The phone can start sending its microphone a moment after the recording
            // starts. Deciding once, at this instant, is how a recording came out with no
            // sound at all while audio was arriving a second later: the file was opened
            // without an audio stream and every block after that was thrown away.
            if (!withAudio) {
                bool wantSound = false;
                try { Srv sv0 = Srv.I; wantSound = (sv0 != null && sv0.MicAuto); } catch { }
                if (wantSound) {
                    for (int wt = 0; wt < 15 && !withAudio; wt++) {
                        System.Threading.Thread.Sleep(100);
                        try { withAudio = MicStore.On(); } catch { }
                    }
                }
            }
            try { if (withAudio) { aRate = MicStore.Rate(); aCh = MicStore.Channels(); } } catch { }
            if (withAudio && aRate <= 0) { aRate = 16000; aCh = 1; }
            try { CtlLog.Now("rec start: audio=" + withAudio + " rate=" + aRate + " ch=" + aCh + " micOn=" + MicStore.On()); } catch { }
            try {
                if (haveProbe) { w = new AviWriter(path, pw, ph, fps, aRate, aCh); }
                else { w = new AviWriter(path, 1280, 720, fps, aRate, aCh); }
            } catch (System.Exception ex) {
                w = null;
                return "{\"ok\":false,\"error\":\"open_failed\",\"detail\":\"" + ex.Message.Replace("\"", "'") + "\",\"dir\":\"" + dir.Replace("\\", "\\\\") + "\"}";
            }
            id = "rec" + System.Environment.TickCount.ToString();
            file = path; source = s; err = ""; bytes = 0;
            startTick = System.Environment.TickCount;
            lastSeq = -1; lastAppend = 0;
            rec = true;
            try { CaptureService.RecWanted = true; } catch { }
            th = new System.Threading.Thread(Loop);
            th.IsBackground = true;
            th.Start();
            return "{\"ok\":true,\"audio\":" + (withAudio ? "true" : "false") + ",\"id\":\"" + id + "\",\"source\":\"" + s + "\",\"file\":\"" + file.Replace("\\", "\\\\") +
                   "\",\"dir\":\"" + dir.Replace("\\", "\\\\") + "\",\"fallback\":" + (dir.StartsWith("D:") ? "false" : "true") + "}";
        }
    }

    static void Loop() {
        int period = 1000 / Math.Max(1, fps);
        while (rec) {
            int t0 = System.Environment.TickCount;
            try {
                byte[] f = null;
                long sq = -1;
                int fstamp = 0;
                if (source == "camera") { f = CamStore.Peek(out sq); fstamp = CamStore.Stamp(); }
                else { lock (FrameStore.Sync) { f = FrameStore.Peek(out sq); } fstamp = FrameStore.Stamp(); }
                // audio first: a block is 20 ms, the video tick is 66 ms, so several
                // blocks belong between two frames and every one of them is kept
                try {
                    byte[][] blocks = MicStore.Drain();
                    if (blocks != null) {
                        AviWriter wa = w;
                        if (wa != null) { for (int bi = 0; bi < blocks.Length; bi++) { wa.AddAudio(blocks[bi]); } }
                    }
                    // the sound has to sit where the picture says it does: if the phone is
                    // late with a block, the silence that belongs in that gap goes in, so
                    // the voice does not slide ahead of the video
                    AviWriter wp = w;
                    if (wp != null && wp.HasAudio) {
                        long need = (long)(unchecked(t0 - startTick) * (long)wp.AudioBytesPerSecond() / 1000L);
                        wp.PadAudioTo(need);
                    }
                } catch { }
                bool fresh = (f != null && f.Length > 0 && sq != lastSeq);
                bool stale = (f != null && f.Length > 0 && unchecked(t0 - (int)lastAppend) >= 2000);
                if (fresh || stale) {
                    int fw, fh;
                    if (AviWriter.JpegSize(f, out fw, out fh)) {
                        AviWriter ww = w;
                        // a fresh frame goes where its own capture time puts it; a repeat
                        // of a frame that stopped arriving goes where the clock is now
                        long at = unchecked((long)(fresh ? fstamp : t0) - startTick);
                        if (ww != null) { ww.AddFrameAt(f, at); bytes += f.Length; }
                        lastSeq = sq;
                        lastAppend = t0;
                    }
                }
                if (unchecked(t0 - startTick) > maxMinutes * 60000) { Stop(); break; }
            } catch (System.Exception ex) {
                err = ex.GetType().Name + ": " + ex.Message;
            }
            int wait = period - (System.Environment.TickCount - t0);
            if (wait > 0) { System.Threading.Thread.Sleep(wait); }
        }
    }

    public static string Stop() {
        AviWriter ww = null;
        long ms = 0;
        string fid = id, ffile = file, fsrc = source;
        lock (sync) {
            if (!rec && w == null) { return "{\"ok\":false,\"error\":\"not_recording\"}"; }
            rec = false;
            ww = w;
            w = null;
            ms = unchecked(System.Environment.TickCount - startTick);
        }
        try { if (th != null) { th.Join(1500); } } catch { }
        int frames = 0;
        try { if (ww != null) { frames = ww.Frames; ww.Close(ms); } } catch (System.Exception ex) { err = ex.Message; }
        try { CaptureService.RecWanted = false; } catch { }
        long sz = 0;
        try { sz = new System.IO.FileInfo(ffile).Length; } catch { }
        return "{\"ok\":true,\"id\":\"" + fid + "\",\"file\":\"" + ffile.Replace("\\", "\\\\") + "\",\"source\":\"" + fsrc +
               "\",\"ms\":" + ms + ",\"frames\":" + frames + ",\"bytes\":" + sz + ",\"err\":\"" + err.Replace("\"", "'") + "\"}";
    }

    public static string Status() {
        long ms = rec ? unchecked(System.Environment.TickCount - startTick) : 0;
        long sz = 0;
        try { if (file.Length > 0 && System.IO.File.Exists(file)) { sz = new System.IO.FileInfo(file).Length; } } catch { }
        return "{\"ok\":true,\"recording\":" + (rec ? "true" : "false") + ",\"id\":\"" + id + "\",\"source\":\"" + source +
               "\",\"ms\":" + ms + ",\"bytes\":" + sz + ",\"dir\":\"" + Dir().Replace("\\", "\\\\") + "\"}";
    }

    // newest first, read straight off the folder so a file copied in by hand shows up too
    public static string ListJson(int max) {
        string dir = Dir();
        System.Text.StringBuilder sb = new System.Text.StringBuilder();
        long freeBytes = 0;
        try {
            string root = System.IO.Path.GetPathRoot(dir);
            if (!string.IsNullOrEmpty(root)) { System.IO.DriveInfo di = new System.IO.DriveInfo(root); freeBytes = di.AvailableFreeSpace; }
        } catch { }
        sb.Append("{\"ok\":true,\"dir\":\"" + dir.Replace("\\", "\\\\") + "\",\"free\":" + freeBytes + ",\"items\":[");
        try {
            string[] fs = System.IO.Directory.GetFiles(dir, "*.avi");
            System.Array.Sort(fs);
            int n = 0;
            for (int i = fs.Length - 1; i >= 0; i--) {
                if (n >= max) { break; }
                System.IO.FileInfo fi = new System.IO.FileInfo(fs[i]);
                int ww, hh, fr;
                double secs;
                AviWriter.Info(fs[i], out ww, out hh, out fr, out secs);
                if (n > 0) { sb.Append(","); }
                sb.Append("{\"id\":\"" + fi.Name.Replace("\"", "'") + "\",\"name\":\"" + fi.Name.Replace("\"", "'") +
                          "\",\"file\":\"" + fs[i].Replace("\\", "\\\\").Replace("\"", "'") + "\"" +
                          ",\"bytes\":" + fi.Length + ",\"ms\":" + (long)(secs * 1000) + ",\"w\":" + ww + ",\"h\":" + hh + ",\"fps\":" + fr +
                          ",\"at\":\"" + fi.LastWriteTime.ToString("yyyy-MM-dd HH:mm:ss") + "\"}");
                n++;
            }
        } catch { }
        sb.Append("]}");
        return sb.ToString();
    }

    public static string PathOf(string nameOrId) {
        if (nameOrId == null || nameOrId.Length == 0) { return ""; }
        string just = System.IO.Path.GetFileName(nameOrId);
        if (just.Length == 0 || just.IndexOf("..") >= 0) { return ""; }
        string p = System.IO.Path.Combine(Dir(), just);
        if (!System.IO.File.Exists(p)) { return ""; }
        return p;
    }
}
}
