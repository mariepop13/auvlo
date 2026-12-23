package io.github.mariepop13.auvlo.art;

/** Three deliberate click activations, with no cadence or gesture requirement. */
final class BubbleTaps {
    static final int REQUIRED = 3;
    private int count;
    private boolean pressed;
    private float x, y;

    int count() { return count; }

    boolean press(boolean withinTarget, float x, float y) {
        pressed = withinTarget && count < REQUIRED;
        this.x = x;
        this.y = y;
        return pressed;
    }

    void move(float x, float y, float slop) {
        if (pressed && Math.hypot(x - this.x, y - this.y) > slop) pressed = false;
    }

    boolean release(boolean completed) {
        boolean click = pressed && completed;
        pressed = false;
        return click;
    }

    void cancel() { pressed = false; }

    boolean click() {
        cancel();
        if (count == REQUIRED) return false;
        count++;
        return true;
    }
}
