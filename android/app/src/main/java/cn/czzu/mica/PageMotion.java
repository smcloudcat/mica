package cn.czzu.mica;

/** Main thread only. Coordinates are in dp. State belongs to the visible document, not to a tab. */
final class PageMotion {
    static final int BACK = -1, FORWARD = 1;
    private int edge;
    private float startX, startY, furthest, travel;
    private long started;
    private boolean hidden;

    void begin(float x, float y, float width, long now) {
        edge = width < 144 || x < 0 || x > width ? 0 : x <= 24 ? BACK : x >= width - 24 ? FORWARD : 0;
        startX = x; startY = y; started = now; furthest = 0;
    }
    void cancel() { edge = 0; }
    int swipe(float x, float y, long now, boolean released) {
        if (edge == 0) return 0;
        float inward = (startX - x) * edge, vertical = Math.abs(startY - y);
        // Once disqualified a gesture cannot re-arm by moving back to an edge.
        if (now < started || now - started > 650 || inward < -8 || inward < furthest - 18
                || vertical > 40 || vertical > 12 && vertical * 2 > inward) cancel();
        furthest = Math.max(furthest,inward);
        if (!released) return 0;
        int result = inward >= 72 && inward >= vertical * 2.5f ? edge : 0;
        cancel();
        return result;
    }

    boolean hidden() { return hidden; }
    /** Hysteresis: accumulate small deltas in one direction, and always reveal at the top. */
    boolean scroll(float y, float previous) {
        if (y <= 0) return reveal();
        float delta = y - Math.max(0,previous);
        if (hidden ? delta >= 0 : delta <= 0) { travel = 0; return false; }
        travel += Math.abs(delta);
        if (travel < (hidden ? 14 : 60)) return false;
        hidden = !hidden; travel = 0;
        return true;
    }
    boolean reveal() {
        boolean changed = hidden;
        hidden = false; travel = 0;
        return changed;
    }
}
