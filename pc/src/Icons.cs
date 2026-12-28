using System;
using System.IO;
using System.Reflection;

namespace ScreenLink {
    // The eight icons travel inside the exe, one png and one multi-size ico per colour.
    // Nothing is drawn at run time: what the program shows is a file that shipped with it.
    public static class AppIcons {
        public static readonly string[] Names = { "amber", "blue", "green", "violet", "pink", "cyan", "red", "slate" };

        public static bool Known(string n) {
            if (n == null) { return false; }
            for (int i = 0; i < Names.Length; i++) { if (Names[i] == n) { return true; } }
            return false;
        }

        static byte[] Res(string acc, string ext) {
            string want = "res.icon-" + (Known(acc) ? acc : "amber") + "." + ext;
            try {
                Assembly a = Assembly.GetExecutingAssembly();
                using (Stream s = a.GetManifestResourceStream(want)) {
                    if (s == null) { return null; }
                    using (MemoryStream m = new MemoryStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = s.Read(buf, 0, buf.Length)) > 0) { m.Write(buf, 0, n); }
                        return m.ToArray();
                    }
                }
            } catch { return null; }
        }

        public static byte[] Png(string acc) { return Res(acc, "png"); }
        // the plain program mark that always ships, whatever colour is picked: the last
        // answer for /icon.png so a page never gets a broken picture instead of an icon
        public static byte[] Plain() { return Res("", "png"); }
        public static byte[] Ico(string acc) { return Res(acc, "ico"); }
    }
}
