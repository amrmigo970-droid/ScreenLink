using System;
using System.IO;
using System.IO.Compression;

namespace ScreenLink {
    // The QR the welcome screen shows is drawn here, in the program, from the address the
    // program is actually listening on. It is never fetched from the internet: the machine
    // may have no internet at all, and a picture from a web service would be a code that
    // cannot be checked against anything.
    //
    // Byte mode, error correction level M, versions 1..10 (enough for a LAN URL), all eight
    // masks tried with the standard penalty score.
    public static class Qr {
        // level M tables, versions 1..10
        static readonly int[] EcPerBlock = { 0, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26 };
        static readonly int[] G1Count = { 0, 1, 1, 1, 2, 2, 4, 4, 2, 3, 4 };
        static readonly int[] G1Data = { 0, 16, 28, 44, 32, 43, 27, 31, 38, 36, 43 };
        static readonly int[] G2Count = { 0, 0, 0, 0, 0, 0, 0, 0, 2, 2, 1 };
        static readonly int[] G2Data = { 0, 0, 0, 0, 0, 0, 0, 0, 39, 37, 44 };
        static readonly int[][] Align = { null,
            null, new int[] { 6, 18 }, new int[] { 6, 22 }, new int[] { 6, 26 }, new int[] { 6, 30 },
            new int[] { 6, 34 }, new int[] { 6, 22, 38 }, new int[] { 6, 24, 42 },
            new int[] { 6, 26, 46 }, new int[] { 6, 28, 50 } };

        // ---- public entry points ----

        // the module matrix, dark = true, without any quiet zone
        public static bool[,] Matrix(string text) {
            if (text == null) { text = ""; }
            byte[] data = new byte[text.Length];
            for (int i = 0; i < text.Length; i++) { data[i] = (byte)text[i]; }
            int v = PickVersion(data.Length);
            if (v < 0) { return null; }
            bool[] bits = Bitstream(data, v);
            byte[][] blocks = SplitBlocks(bits, v, out byte[][] ecBlocks);
            byte[] all = Interleave(blocks, ecBlocks);
            int size = v * 4 + 17;
            bool[,] m = new bool[size, size];
            bool[,] fn = new bool[size, size];
            DrawFunction(m, fn, v);
            Place(m, fn, all);
            int best = 0;
            int bestScore = int.MaxValue;
            bool[,] bestM = null;
            for (int mask = 0; mask < 8; mask++) {
                bool[,] t = (bool[,])m.Clone();
                ApplyMask(t, fn, mask);
                DrawFormat(t, fn, mask);
                int sc = Penalty(t);
                if (sc < bestScore) { bestScore = sc; best = mask; bestM = t; }
            }
            return bestM;
        }

        // a PNG of the matrix, scaled up, with the quiet zone a phone camera needs
        public static byte[] Png(string text, int targetPx) {
            bool[,] m = Matrix(text);
            if (m == null) { return null; }
            int n = m.GetLength(0);
            int quiet = 4;
            int scale = targetPx / (n + quiet * 2);
            if (scale < 2) { scale = 2; }
            int dim = (n + quiet * 2) * scale;
            byte[] raw = new byte[(dim + 1) * dim];
            int p = 0;
            for (int y = 0; y < dim; y++) {
                raw[p++] = 0;
                int my = y / scale - quiet;
                for (int x = 0; x < dim; x++) {
                    int mx = x / scale - quiet;
                    bool dark = my >= 0 && mx >= 0 && my < n && mx < n && m[my, mx];
                    raw[p++] = dark ? (byte)0 : (byte)255;
                }
            }
            return PngBytes(raw, dim, dim);
        }

        // ---- data ----

        static int PickVersion(int len) {
            for (int v = 1; v <= 10; v++) {
                int cap = DataCodewords(v) * 8;
                int need = 4 + (v <= 9 ? 8 : 16) + len * 8;
                if (need <= cap) { return v; }
            }
            return -1;
        }

        static int DataCodewords(int v) {
            return G1Count[v] * G1Data[v] + G2Count[v] * G2Data[v];
        }

        static bool[] Bitstream(byte[] data, int v) {
            int cap = DataCodewords(v) * 8;
            bool[] bits = new bool[cap];
            int p = 0;
            Action<int, int> put = delegate(int val, int n) {
                for (int i = n - 1; i >= 0; i--) { if (p < cap) { bits[p++] = ((val >> i) & 1) == 1; } }
            };
            put(4, 4);                                  // byte mode
            put(data.Length, v <= 9 ? 8 : 16);
            for (int i = 0; i < data.Length; i++) { put(data[i], 8); }
            int term = cap - p; if (term > 4) { term = 4; }
            put(0, term);
            while (p % 8 != 0) { bits[p++] = false; }
            bool flip = true;
            while (p < cap) {
                put(flip ? 0xEC : 0x11, 8);
                flip = !flip;
            }
            return bits;
        }

        static byte[][] SplitBlocks(bool[] bits, int v, out byte[][] ecBlocks) {
            int g1 = G1Count[v], g2 = G2Count[v], d1 = G1Data[v], d2 = G2Data[v];
            int ecLen = EcPerBlock[v];
            int nb = g1 + g2;
            byte[][] data = new byte[nb][];
            int p = 0;
            for (int b = 0; b < nb; b++) {
                int len = b < g1 ? d1 : d2;
                data[b] = new byte[len];
                for (int i = 0; i < len; i++) {
                    int val = 0;
                    for (int k = 0; k < 8; k++) { val = (val << 1) | (bits[p++] ? 1 : 0); }
                    data[b][i] = (byte)val;
                }
            }
            ecBlocks = new byte[nb][];
            for (int b = 0; b < nb; b++) { ecBlocks[b] = Rs(data[b], ecLen); }
            return data;
        }

        static byte[] Interleave(byte[][] data, byte[][] ec) {
            int nb = data.Length;
            int maxData = 0;
            for (int b = 0; b < nb; b++) { if (data[b].Length > maxData) { maxData = data[b].Length; } }
            int ecLen = nb > 0 ? ec[0].Length : 0;
            int total = 0;
            for (int b = 0; b < nb; b++) { total += data[b].Length + ec[b].Length; }
            byte[] outp = new byte[total];
            int p = 0;
            for (int i = 0; i < maxData; i++) {
                for (int b = 0; b < nb; b++) { if (i < data[b].Length) { outp[p++] = data[b][i]; } }
            }
            for (int i = 0; i < ecLen; i++) {
                for (int b = 0; b < nb; b++) { if (i < ec[b].Length) { outp[p++] = ec[b][i]; } }
            }
            return outp;
        }

        // ---- reed solomon over GF(256), primitive polynomial 0x11D ----

        static byte[] GfExp = null;
        static byte[] GfLog = null;

        static void GfInit() {
            if (GfExp != null) { return; }
            GfExp = new byte[512];
            GfLog = new byte[256];
            int x = 1;
            for (int i = 0; i < 255; i++) {
                GfExp[i] = (byte)x;
                GfLog[x] = (byte)i;
                x <<= 1;
                if ((x & 0x100) != 0) { x ^= 0x11D; }
            }
            for (int i = 255; i < 512; i++) { GfExp[i] = GfExp[i - 255]; }
        }

        static byte GfMul(int a, int b) {
            if (a == 0 || b == 0) { return 0; }
            return GfExp[GfLog[a] + GfLog[b]];
        }

        public static byte[] Rs(byte[] data, int ecLen) {
            GfInit();
            byte[] gen = new byte[ecLen];
            gen[ecLen - 1] = 1;
            int root = 1;
            for (int i = 0; i < ecLen; i++) {
                for (int j = 0; j < ecLen; j++) {
                    gen[j] = GfMul(gen[j], root);
                    if (j + 1 < ecLen) { gen[j] ^= gen[j + 1]; }
                }
                root = GfMul(root, 2);
            }
            byte[] rem = new byte[ecLen];
            for (int i = 0; i < data.Length; i++) {
                int factor = data[i] ^ rem[0];
                for (int j = 0; j < ecLen - 1; j++) { rem[j] = rem[j + 1]; }
                rem[ecLen - 1] = 0;
                for (int j = 0; j < ecLen; j++) {
                    if (factor != 0) { rem[j] ^= GfMul(gen[j], factor); }
                }
            }
            return rem;
        }

        // ---- module placement ----

        static void SetFn(bool[,] m, bool[,] fn, int r, int c, bool dark) {
            m[r, c] = dark;
            fn[r, c] = true;
        }

        static void DrawFunction(bool[,] m, bool[,] fn, int v) {
            int size = v * 4 + 17;
            for (int i = 0; i < size; i++) {
                SetFn(m, fn, 6, i, i % 2 == 0);
                SetFn(m, fn, i, 6, i % 2 == 0);
            }
            Finder(m, fn, 0, 0);
            Finder(m, fn, 0, size - 7);
            Finder(m, fn, size - 7, 0);
            int[] al = Align[v];
            if (al != null) {
                for (int a = 0; a < al.Length; a++) {
                    for (int b = 0; b < al.Length; b++) {
                        int r = al[a], c = al[b];
                        bool near = (r <= 8 && c <= 8) || (r <= 8 && c >= size - 9) || (r >= size - 9 && c <= 8);
                        if (near) { continue; }
                        for (int dr = -2; dr <= 2; dr++) {
                            for (int dc = -2; dc <= 2; dc++) {
                                int rr = r + dr, cc = c + dc;
                                bool dark = Math.Abs(dr) == 2 || Math.Abs(dc) == 2 || (dr == 0 && dc == 0);
                                SetFn(m, fn, rr, cc, dark);
                            }
                        }
                    }
                }
            }
            // reserve the format areas and the dark module
            for (int i = 0; i < 9; i++) {
                if (!fn[8, i]) { SetFn(m, fn, 8, i, false); }
                if (!fn[i, 8]) { SetFn(m, fn, i, 8, false); }
            }
            for (int i = 0; i < 8; i++) {
                SetFn(m, fn, 8, size - 1 - i, false);
                SetFn(m, fn, size - 1 - i, 8, false);
            }
            SetFn(m, fn, size - 8, 8, true);
            if (v >= 7) {
                int bits = VersionBits(v);
                for (int i = 0; i < 18; i++) {
                    bool bit = ((bits >> i) & 1) == 1;
                    int r = i / 3, c = i % 3;
                    SetFn(m, fn, r, size - 11 + c, bit);
                    SetFn(m, fn, size - 11 + c, r, bit);
                }
            }
        }

        static void Finder(bool[,] m, bool[,] fn, int r0, int c0) {
            for (int dr = -1; dr <= 7; dr++) {
                for (int dc = -1; dc <= 7; dc++) {
                    int r = r0 + dr, c = c0 + dc;
                    if (r < 0 || c < 0 || r >= m.GetLength(0) || c >= m.GetLength(0)) { continue; }
                    bool dark;
                    if (dr < 0 || dc < 0 || dr > 6 || dc > 6) { dark = false; }
                    else if (dr == 0 || dc == 0 || dr == 6 || dc == 6) { dark = true; }
                    else if (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4) { dark = true; }
                    else { dark = false; }
                    SetFn(m, fn, r, c, dark);
                }
            }
        }

        static void Place(bool[,] m, bool[,] fn, byte[] data) {
            int size = m.GetLength(0);
            int bit = 0;
            int total = data.Length * 8;
            for (int right = size - 1; right >= 1; right -= 2) {
                if (right == 6) { right = 5; }
                for (int vert = 0; vert < size; vert++) {
                    for (int j = 0; j < 2; j++) {
                        int c = right - j;
                        bool upward = ((right + 1) & 2) == 0;
                        int r = upward ? size - 1 - vert : vert;
                        if (fn[r, c]) { continue; }
                        bool dark = false;
                        if (bit < total) { dark = ((data[bit >> 3] >> (7 - (bit & 7))) & 1) == 1; }
                        m[r, c] = dark;
                        bit++;
                    }
                }
            }
        }

        static void ApplyMask(bool[,] m, bool[,] fn, int mask) {
            int size = m.GetLength(0);
            for (int r = 0; r < size; r++) {
                for (int c = 0; c < size; c++) {
                    if (fn[r, c]) { continue; }
                    bool flip;
                    switch (mask) {
                        case 0: flip = ((r + c) & 1) == 0; break;
                        case 1: flip = (r & 1) == 0; break;
                        case 2: flip = c % 3 == 0; break;
                        case 3: flip = (r + c) % 3 == 0; break;
                        case 4: flip = ((r / 2) + (c / 3)) % 2 == 0; break;
                        case 5: flip = (r * c) % 2 + (r * c) % 3 == 0; break;
                        case 6: flip = (((r * c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                        default: flip = (((r + c) % 2) + ((r * c) % 3)) % 2 == 0; break;
                    }
                    if (flip) { m[r, c] = !m[r, c]; }
                }
            }
        }

        static int VersionBits(int v) {
            int rem = v << 12;
            for (int i = 17; i >= 12; i--) {
                if (((rem >> i) & 1) == 1) { rem ^= 0x1F25 << (i - 12); }
            }
            return (v << 12) | (rem & 0xFFF);
        }

        static void DrawFormat(bool[,] m, bool[,] fn, int mask) {
            int size = m.GetLength(0);
            int ecBits = 0; // level M
            int val = (ecBits << 3) | mask;
            int rem = val << 10;
            for (int i = 14; i >= 10; i--) {
                if (((rem >> i) & 1) == 1) { rem ^= 0x537 << (i - 10); }
            }
            int bits = ((val << 10) | (rem & 0x3FF)) ^ 0x5412;
            for (int i = 0; i < 15; i++) {
                // the first format module holds the most significant bit
                bool bit = ((bits >> (14 - i)) & 1) == 1;
                // top left
                if (i < 6) { m[8, i] = bit; }
                else if (i < 8) { m[8, i + 1] = bit; }
                else if (i == 8) { m[7, 8] = bit; }
                else { m[14 - i, 8] = bit; }
                // the copy that runs down the left and along the top right
                if (i < 8) { m[size - 1 - i, 8] = bit; }
                else { m[8, size - 15 + i] = bit; }
            }
            m[size - 8, 8] = true;
        }

        static int Penalty(bool[,] m) {
            int size = m.GetLength(0);
            int score = 0;
            // runs of five or more
            for (int r = 0; r < size; r++) {
                int run = 1;
                for (int c = 1; c < size; c++) {
                    if (m[r, c] == m[r, c - 1]) { run++; }
                    else { if (run >= 5) { score += 3 + (run - 5); } run = 1; }
                }
                if (run >= 5) { score += 3 + (run - 5); }
            }
            for (int c = 0; c < size; c++) {
                int run = 1;
                for (int r = 1; r < size; r++) {
                    if (m[r, c] == m[r - 1, c]) { run++; }
                    else { if (run >= 5) { score += 3 + (run - 5); } run = 1; }
                }
                if (run >= 5) { score += 3 + (run - 5); }
            }
            // 2x2 blocks of one colour
            for (int r = 0; r < size - 1; r++) {
                for (int c = 0; c < size - 1; c++) {
                    bool v = m[r, c];
                    if (m[r, c + 1] == v && m[r + 1, c] == v && m[r + 1, c + 1] == v) { score += 3; }
                }
            }
            // finder-like patterns
            int[] pat = { 1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0 };
            int[] pat2 = { 0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1 };
            for (int r = 0; r < size; r++) {
                for (int c = 0; c + 10 < size; c++) {
                    bool a = true, b = true;
                    for (int k = 0; k < 11; k++) {
                        bool bit = m[r, c + k];
                        if (bit != (pat[k] == 1)) { a = false; }
                        if (bit != (pat2[k] == 1)) { b = false; }
                    }
                    if (a) { score += 40; }
                    if (b) { score += 40; }
                }
            }
            for (int c = 0; c < size; c++) {
                for (int r = 0; r + 10 < size; r++) {
                    bool a = true, b = true;
                    for (int k = 0; k < 11; k++) {
                        bool bit = m[r + k, c];
                        if (bit != (pat[k] == 1)) { a = false; }
                        if (bit != (pat2[k] == 1)) { b = false; }
                    }
                    if (a) { score += 40; }
                    if (b) { score += 40; }
                }
            }
            int dark = 0;
            for (int r = 0; r < size; r++) { for (int c = 0; c < size; c++) { if (m[r, c]) { dark++; } } }
            int pct = dark * 100 / (size * size);
            int k5 = Math.Abs(pct - 50) / 5;
            score += k5 * 10;
            return score;
        }

        // ---- a small PNG writer: grey 8 bit, no external image library ----

        static byte[] PngBytes(byte[] raw, int w, int h) {
            byte[] idat;
            using (MemoryStream ms = new MemoryStream()) {
                ms.WriteByte(0x78); ms.WriteByte(0x9C);
                using (DeflateStream ds = new DeflateStream(ms, CompressionMode.Compress, true)) {
                    ds.Write(raw, 0, raw.Length);
                }
                uint a = Adler32(raw);
                ms.WriteByte((byte)(a >> 24)); ms.WriteByte((byte)(a >> 16));
                ms.WriteByte((byte)(a >> 8)); ms.WriteByte((byte)a);
                idat = ms.ToArray();
            }
            using (MemoryStream o = new MemoryStream()) {
                o.Write(new byte[] { 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A }, 0, 8);
                byte[] ihdr = new byte[13];
                ihdr[0] = (byte)(w >> 24); ihdr[1] = (byte)(w >> 16); ihdr[2] = (byte)(w >> 8); ihdr[3] = (byte)w;
                ihdr[4] = (byte)(h >> 24); ihdr[5] = (byte)(h >> 16); ihdr[6] = (byte)(h >> 8); ihdr[7] = (byte)h;
                ihdr[8] = 8; ihdr[9] = 0; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
                Chunk(o, "IHDR", ihdr);
                Chunk(o, "IDAT", idat);
                Chunk(o, "IEND", new byte[0]);
                return o.ToArray();
            }
        }

        static void Chunk(Stream o, string type, byte[] data) {
            byte[] len = new byte[4];
            len[0] = (byte)(data.Length >> 24); len[1] = (byte)(data.Length >> 16);
            len[2] = (byte)(data.Length >> 8); len[3] = (byte)data.Length;
            o.Write(len, 0, 4);
            byte[] t = new byte[4];
            for (int i = 0; i < 4; i++) { t[i] = (byte)type[i]; }
            o.Write(t, 0, 4);
            o.Write(data, 0, data.Length);
            uint crc = Crc32(data, Crc32(t, 0xFFFFFFFFU));
            crc ^= 0xFFFFFFFFU;
            o.WriteByte((byte)(crc >> 24)); o.WriteByte((byte)(crc >> 16));
            o.WriteByte((byte)(crc >> 8)); o.WriteByte((byte)crc);
        }

        static uint[] CrcTable = null;

        static uint Crc32(byte[] buf, uint crc) {
            if (CrcTable == null) {
                CrcTable = new uint[256];
                for (uint n = 0; n < 256; n++) {
                    uint c = n;
                    for (int k = 0; k < 8; k++) {
                        c = (c & 1) != 0 ? (0xEDB88320U ^ (c >> 1)) : (c >> 1);
                    }
                    CrcTable[n] = c;
                }
            }
            for (int i = 0; i < buf.Length; i++) {
                crc = CrcTable[(crc ^ buf[i]) & 0xFF] ^ (crc >> 8);
            }
            return crc;
        }

        static uint Adler32(byte[] buf) {
            uint a = 1, b = 0;
            for (int i = 0; i < buf.Length; i++) {
                a = (a + buf[i]) % 65521;
                b = (b + a) % 65521;
            }
            return (b << 16) | a;
        }
    }
}
