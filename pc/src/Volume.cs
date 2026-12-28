// The volume arithmetic lives on its own so both builds compile the same code and the
// test harness can check the numbers without a sound card.
public static class VolStep {
    // ten percent per press, snapped to a multiple of ten
    public static int Next(int pct, bool up) {
        if (pct < 0) { pct = 0; }
        if (pct > 100) { pct = 100; }
        if (up) {
            int t = ((pct / 10) + 1) * 10;
            return t > 100 ? 100 : t;
        }
        int d = ((pct - 1) / 10) * 10;
        return d < 0 ? 0 : d;
    }
}
