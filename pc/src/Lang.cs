using System;

namespace ScreenLink {

// Everything the program says outside the page: the tray menu, the message boxes and the
// panel shown when the web runtime is missing. Arabic is the default; English is the
// option. The pages carry their own text, and the log file stays English on purpose.
public static class Lang {
    public static string Code = "ar";

    public static bool IsArabic { get { return Code != "en"; } }

    public static string T(string ar, string en) { return IsArabic ? ar : en; }
}
}
