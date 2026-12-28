using System;
using System.Collections.Generic;
using System.Text;

namespace ScreenLink {

// The Windows clipboard, mirrored: the last 8 pieces of text, newest first. Text only, and
// only while the mirror is on. The Windows side hands in the reader and the writer, so this
// class stays testable on a machine that has no clipboard at all.
public class ClipStore {
    public class Item {
        public int Id;
        public string Text;
        public string At;
        public string Src;
        public string Kind;     // "text" - the clipboard screen is for text
    }

    // what the Windows side saw on the clipboard: a file copy is not text, even though
    // Explorer also puts the path there as text
    public class Snap {
        public string Kind;     // "text" or "file"
        public string Text;
    }

    static readonly object sync = new object();
    static readonly List<Item> items = new List<Item>();
    static int nextId = 0;
    static volatile bool mirror = true;
    static int lastTick = 0;
    static string lastSeen = "";

    // set by the Windows side: read the clipboard / put text on it
    public static System.Func<string> Reader = null;
    public static System.Func<Snap> Probe = null;
    public static System.Action<string> Writer = null;

    // file copies are kept out of the text history, but counted, so a copy that leaves no
    // row is still something we can point at instead of losing silently
    static int filesSkipped = 0;
    static string lastFile = "";
    static string lastFileAt = "";
    public static int FilesSkipped() { lock (sync) { return filesSkipped; } }

    // a single line that is a real path on this machine is a file copy, not text to paste
    public static bool LooksLikeFile(string t) {
        if (t == null) { return false; }
        t = t.Trim();
        if (t.Length < 3 || t.Length > 1024) { return false; }
        if (t.IndexOf('\n') >= 0 || t.IndexOf('\r') >= 0) { return false; }
        try {
            if (!System.IO.Path.IsPathRooted(t)) { return false; }
            return System.IO.File.Exists(t) || System.IO.Directory.Exists(t);
        } catch { return false; }
    }

    public static bool MirrorOn() { return mirror; }
    public static void SetMirror(bool on) { mirror = on; }

    public static int Count() { lock (sync) { return items.Count; } }

    public static void Clear() { lock (sync) { items.Clear(); } }

    // one entry, newest first, and never the same text twice in a row
    static void Add(string text, string src, string kind) {
        if (text == null) { return; }
        text = text.Replace("\0", "");
        if (text.Trim().Length == 0) { return; }
        lock (sync) {
            if (items.Count > 0 && items[0].Text == text) { return; }
            for (int i = 1; i < items.Count; i++) {
                if (items[i].Text == text) { items.RemoveAt(i); break; }
            }
            Item it = new Item();
            nextId++;
            it.Id = nextId;
            it.Text = text;
            it.At = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss");
            it.Src = src;
            it.Kind = (kind == null || kind.Length == 0) ? "text" : kind;
            items.Insert(0, it);
            while (items.Count > 8) { items.RemoveAt(items.Count - 1); }
        }
    }

    // what the poller calls when the clipboard text has changed
    public static void Saw(string text) {
        if (!mirror || text == null) { return; }
        if (text == lastSeen) { return; }
        lastSeen = text;
        lastTick = System.Environment.TickCount;
        if (LooksLikeFile(text)) { SawFile(text); return; }
        Add(text, "pc", "text");
    }

    // a copy of a file on the PC: counted, never a row in the text history
    static void SawFile(string path) {
        lock (sync) {
            filesSkipped++;
            lastFile = path == null ? "" : path;
            lastFileAt = DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss");
        }
    }

    // the richer form, when the Windows side can tell us what kind of copy it was
    public static void SawSnap(Snap s) {
        if (!mirror || s == null) { return; }
        if (s.Kind == "file") {
            if (s.Text == lastSeen) { return; }
            lastSeen = s.Text;
            lastTick = System.Environment.TickCount;
            SawFile(s.Text);
            return;
        }
        Saw(s.Text);
    }

    // the phone pushing text: it goes on the Windows clipboard and into the history
    public static int Push(string text) {
        if (text == null) { text = ""; }
        lastSeen = text;
        Add(text, "phone", "text");
        System.Action<string> w = Writer;
        if (w != null) { try { w(text); } catch { } }
        lock (sync) { return (items.Count > 0) ? items[0].Id : 0; }
    }

    public static string GetJson(int id) {
        lock (sync) {
            for (int i = 0; i < items.Count; i++) {
                if (items[i].Id == id) {
                    return "{\"ok\":true,\"id\":" + items[i].Id + ",\"chars\":" + items[i].Text.Length +
                           ",\"at\":\"" + items[i].At + "\",\"src\":\"" + items[i].Src +
                           "\",\"kind\":\"" + items[i].Kind +
                           "\",\"text\":\"" + Esc(items[i].Text) + "\"}";
                }
            }
        }
        return "{\"ok\":false,\"error\":\"no such item\"}";
    }

    public static string HistoryJson() {
        StringBuilder sb = new StringBuilder();
        sb.Append("{\"ok\":true,\"mirror\":").Append(mirror ? "true" : "false");
        lock (sync) {
            sb.Append(",\"count\":").Append(items.Count);
            sb.Append(",\"filesSkipped\":").Append(filesSkipped);
            sb.Append(",\"lastFile\":\"").Append(Esc(lastFile)).Append("\"");
            sb.Append(",\"lastFileAt\":\"").Append(lastFileAt).Append("\"");
            sb.Append(",\"items\":[");
            for (int i = 0; i < items.Count; i++) {
                if (i > 0) { sb.Append(","); }
                string t = items[i].Text;
                bool cut = t.Length > 400;
                if (cut) { t = t.Substring(0, 400); }
                sb.Append("{\"id\":").Append(items[i].Id);
                sb.Append(",\"chars\":").Append(items[i].Text.Length);
                sb.Append(",\"cut\":").Append(cut ? "true" : "false");
                sb.Append(",\"at\":\"").Append(items[i].At).Append("\"");
                sb.Append(",\"src\":\"").Append(items[i].Src).Append("\"");
                sb.Append(",\"kind\":\"").Append(items[i].Kind).Append("\"");
                sb.Append(",\"text\":\"").Append(Esc(t)).Append("\"}");
            }
            sb.Append("]}");
        }
        return sb.ToString();
    }

    public static string Esc(string v) {
        if (v == null) { return ""; }
        StringBuilder sb = new StringBuilder(v.Length + 16);
        for (int i = 0; i < v.Length; i++) {
            char c = v[i];
            if (c == '"') { sb.Append("\\\""); }
            else if (c == '\\') { sb.Append("\\\\"); }
            else if (c == '\n') { sb.Append("\\n"); }
            else if (c == '\r') { sb.Append("\\r"); }
            else if (c == '\t') { sb.Append("\\t"); }
            else if (c < 32) { sb.Append(' '); }
            else { sb.Append(c); }
        }
        return sb.ToString();
    }

    // a light poll: 700 ms is fast enough to feel live and slow enough to cost nothing
    public static void StartPoller() {
        System.Threading.Thread t = new System.Threading.Thread(Loop);
        t.IsBackground = true;
        try { t.SetApartmentState(System.Threading.ApartmentState.STA); } catch { }
        t.Start();
    }

    static void Loop() {
        while (true) {
            try {
                if (mirror && Probe != null) {
                    Snap sp = null;
                    try { sp = Probe(); } catch { sp = null; }
                    if (sp != null) { SawSnap(sp); }
                } else if (mirror && Reader != null) {
                    string txt = null;
                    try { txt = Reader(); } catch { txt = null; }
                    if (txt != null) { Saw(txt); }
                }
            } catch { }
            System.Threading.Thread.Sleep(700);
        }
    }
}
}
