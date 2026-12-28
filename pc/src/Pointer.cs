using System;

namespace ScreenLink {
    // Where the mouse pointer goes inside a captured frame. This is arithmetic only, with
    // no Windows calls, so it can be checked on a machine that has no screen to point at.
    public static class Pointer {
        // px,py      : the pointer on the desktop, in screen pixels
        // hx,hy      : the icon's hotspot, in icon pixels (the tip of the arrow)
        // rx,ry,rw,rh: the part of the screen that was captured
        // w,h        : the frame that was made out of it
        // The old code subtracted the pointer's own screen position instead of the
        // hotspot, so the result collapsed to (-rx,-ry) - the arrow sat in the corner of
        // the frame, or was thrown away as "outside" on any screen that is not at 0,0.
        public static bool XY(int px, int py, int hx, int hy, int rx, int ry, int rw, int rh,
                              int w, int h, out int x, out int y) {
            x = 0; y = 0;
            if (rw <= 0 || rh <= 0 || w <= 0 || h <= 0) { return false; }
            double kx = (double)w / rw, ky = (double)h / rh;
            int fx = (int)Math.Round((px - rx) * kx) - (int)Math.Round(hx * kx);
            int fy = (int)Math.Round((py - ry) * ky) - (int)Math.Round(hy * ky);
            x = fx; y = fy;
            // a pointer just off the edge still has a corner in the picture
            return (fx > -64 && fy > -64 && fx < w + 64 && fy < h + 64);
        }
    }
}
