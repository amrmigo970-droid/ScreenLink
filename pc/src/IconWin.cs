using System;
using System.Drawing;
using System.IO;

namespace ScreenLink {
    // Turning the shipped icon into the one Windows draws for the window and the tray.
    // Separate from AppIcons so the server can be built and tested without System.Drawing.
    public static class AppIconWin {
        public static Icon Load(string acc) {
            byte[] b = AppIcons.Ico(acc);
            if (b == null) { return null; }
            try {
                using (MemoryStream ms = new MemoryStream(b)) {
                    return (Icon)new Icon(ms).Clone();
                }
            } catch { return null; }
        }
    }
}
