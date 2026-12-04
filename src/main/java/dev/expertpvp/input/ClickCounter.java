package dev.expertpvp.input;

/** Bounded, allocation-free rolling window of actual GLFW press events. */
public final class ClickCounter {
    private final long[][] clicks = {new long[2048], new long[2048]};
    private final int[] head = new int[2], size = new int[2];

    public void press(int button, long now) {
        if (button < 0 || button > 1) return;
        int tail = (head[button] + size[button]) % clicks[button].length;
        clicks[button][tail] = now;
        if (size[button] == clicks[button].length) head[button] = (head[button] + 1) % clicks[button].length;
        else size[button]++;
    }
    public double cps(int button, long now, double seconds) {
        long threshold = now - (long)(seconds * 1_000_000_000L);
        while (size[button] > 0 && clicks[button][head[button]] <= threshold) {
            head[button] = (head[button] + 1) % clicks[button].length; size[button]--;
        }
        return size[button] / seconds;
    }
    public void clear() { head[0] = head[1] = size[0] = size[1] = 0; }
}
