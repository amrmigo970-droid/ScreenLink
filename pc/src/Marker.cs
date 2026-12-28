using System;
using System.Collections.Generic;

namespace ScreenLink {

// The pixels drawn into a display's slot when that display could not be captured.
// Pure byte math on a 32bpp buffer (B,G,R,A) with a tiny built-in font, so the exact
// picture the phone will show can be produced and checked without a screen.
public static class Marker {

    static readonly Dictionary<char, string> Font = Build();

    static Dictionary<char, string> Build() {
        Dictionary<char, string> f = new Dictionary<char, string>();
        f['A'] = "111101111101101"; f['B'] = "110101110101110"; f['C'] = "111100100100111";
        f['D'] = "110101101101110"; f['E'] = "111100111100111"; f['F'] = "111100111100100";
        f['G'] = "111100101101111"; f['H'] = "101101111101101"; f['I'] = "111010010010111";
        f['J'] = "001001001101111"; f['K'] = "101101110101101"; f['L'] = "100100100100111";
        f['M'] = "101111111101101"; f['N'] = "101111111111101"; f['O'] = "111101101101111";
        f['P'] = "111101111100100"; f['Q'] = "111101101111001"; f['R'] = "111101111110101";
        f['S'] = "111100111001111"; f['T'] = "111010010010010"; f['U'] = "101101101101111";
        f['V'] = "101101101101010"; f['W'] = "101101111111101"; f['X'] = "101101010101101";
        f['Y'] = "101101010010010"; f['Z'] = "111001010100111";
        f['0'] = "111101101101111"; f['1'] = "010110010010111"; f['2'] = "111001111100111";
        f['3'] = "111001111001111"; f['4'] = "101101111001001"; f['5'] = "111100111001111";
        f['6'] = "111100111101111"; f['7'] = "111001001001001"; f['8'] = "111101111101111";
        f['9'] = "111101111001111"; f[' '] = "000000000000000"; f['-'] = "000000111000000";
        f[':'] = "000010000010000"; f['.'] = "000000000000010"; f['/'] = "001001010100100";
        return f;
    }

    public static void Fill(byte[] px, int stride, int width, int height, int x, int y, int w, int h, string label) {
        if (px == null || stride <= 0 || width <= 0 || height <= 0) { return; }
        int x0 = x < 0 ? 0 : x;
        int y0 = y < 0 ? 0 : y;
        int x1 = x + w; if (x1 > width) { x1 = width; }
        int y1 = y + h; if (y1 > height) { y1 = height; }
        if (x1 <= x0 || y1 <= y0) { return; }

        for (int yy = y0; yy < y1; yy++) {
            int row = yy * stride;
            for (int xx = x0; xx < x1; xx++) {
                int i = row + xx * 4;
                if (i + 3 >= px.Length) { continue; }
                bool border = (xx < x0 + 5) || (xx >= x1 - 5) || (yy < y0 + 5) || (yy >= y1 - 5);
                if (border) { Set(px, i, 60, 60, 240); }
                else {
                    int band = ((xx + yy) / 26) & 1;
                    if (band == 0) { Set(px, i, 40, 40, 130); } else { Set(px, i, 22, 16, 34); }
                }
            }
        }
        if (label != null && label.Length > 0) { Text(px, stride, width, height, x0, y0, x1, y1, label); }
    }

    static void Set(byte[] px, int i, byte b, byte g, byte r) {
        px[i] = b; px[i + 1] = g; px[i + 2] = r; px[i + 3] = 255;
    }

    // 3x5 glyphs, scaled to fit the slot width, drawn centred on a dark plate so it reads
    static void Text(byte[] px, int stride, int width, int height, int x0, int y0, int x1, int y1, string s) {
        s = s.ToUpperInvariant();
        int n = s.Length;
        int cellW = 4, cellH = 6;           // glyph plus one column/row of gap
        int avail = (x1 - x0) - 24;
        int scale = avail / (n * cellW);
        if (scale < 1) { scale = 1; }
        int maxScaleH = ((y1 - y0) - 24) / cellH;
        if (maxScaleH < scale) { scale = maxScaleH; }
        if (scale > 14) { scale = 14; }
        if (scale < 1) { scale = 1; }
        int tw = n * cellW * scale;
        int th = cellH * scale;
        int tx = x0 + ((x1 - x0) - tw) / 2;
        int ty = y0 + ((y1 - y0) - th) / 2;

        // plate behind the text
        int pad = 6 * scale;
        for (int yy = ty - pad; yy < ty + th + pad; yy++) {
            if (yy < y0 || yy >= y1) { continue; }
            for (int xx = tx - pad; xx < tx + tw + pad; xx++) {
                if (xx < x0 || xx >= x1) { continue; }
                int i = yy * stride + xx * 4;
                if (i + 3 >= px.Length) { continue; }
                Set(px, i, 8, 6, 12);
            }
        }

        for (int ci = 0; ci < n; ci++) {
            string bits;
            if (!Font.TryGetValue(s[ci], out bits)) { bits = Font['-']; }
            int gx = tx + ci * cellW * scale;
            for (int ry = 0; ry < 5; ry++) {
                for (int rx = 0; rx < 3; rx++) {
                    if (bits[ry * 3 + rx] != '1') { continue; }
                    for (int sy = 0; sy < scale; sy++) {
                        for (int sx = 0; sx < scale; sx++) {
                            int xx = gx + rx * scale + sx;
                            int yy = ty + ry * scale + sy;
                            if (xx < x0 || xx >= x1 || yy < y0 || yy >= y1) { continue; }
                            int i = yy * stride + xx * 4;
                            if (i + 3 >= px.Length) { continue; }
                            Set(px, i, 235, 235, 245);
                        }
                    }
                }
            }
        }
    }
}
}
