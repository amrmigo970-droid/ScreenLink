using System;

namespace ScreenLink {

// The age of the newest frame pushed on the stream.
//
// It is NOT the age of the last frame that changed. The encoder deliberately does
// not re-encode a picture that has not changed, so a still desktop would otherwise
// read as stale while the stream is perfectly healthy. Every push calls Published(),
// including the keepalive re-push of an unchanged picture that the encoder makes
// every 5 s, so the age follows the stream and not the screen.
//
// What that means for a threshold: while the pipeline is alive the age stays under
// about 5.2 s (5 s keepalive plus encode time), so 7000 ms is the first value that
// can honestly be called stale. Below that it measures the keepalive, not the stream.
public static class CapClock {
    static int pubTick = 0;
    static long pubUtc = 0;

    public static void Published() {
        pubUtc = DateTime.UtcNow.Ticks;
        pubTick = System.Environment.TickCount;
    }

    // A frame went out to a viewer, on whatever path served it: the stream, a jpg,
    // a png. Control is allowed while this is recent, so the gate never has to know
    // the name of the route the picture came from.
    static int servedTick = 0;
    static bool servedEver = false;
    public static void Served() { servedTick = System.Environment.TickCount; servedEver = true; }
    public static long SinceServedMs() {
        if (!servedEver) { return -1; }
        return unchecked(System.Environment.TickCount - servedTick);
    }

    // no frame exists any more: the store was cleared, or nothing was ever sent
    public static void Reset() { pubUtc = 0; pubTick = 0; }

    // TickCount wraps every 24.9 days; unchecked int subtraction is still the right
    // answer across the wrap, which plain subtraction on a widened long would not be
    public static long AgeMs() {
        if (pubUtc == 0) { return -1; }
        return unchecked(System.Environment.TickCount - pubTick);
    }

    public static string Iso() {
        if (pubUtc == 0) { return ""; }
        return new DateTime(pubUtc, DateTimeKind.Utc).ToString("yyyy-MM-dd'T'HH:mm:ss.fff'Z'");
    }

    // the two fields as they go into the stats blob; -1 and empty mean "no frame yet"
    public static string Fields() {
        long age = AgeMs();
        if (age < 0) { return "\"frameAt\":\"\",\"frameAgeMs\":-1"; }
        return "\"frameAt\":\"" + Iso() + "\",\"frameAgeMs\":" + age;
    }
}
}
