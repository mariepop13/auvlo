// Adapted for Skydroid from nOS setup. Copyright 2026 Fun Limited Liability Company.
// SPDX-License-Identifier: Apache-2.0
package io.github.mariepop13.auvlo.art;

import android.content.Context;
import android.os.Build;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.Button;
import io.github.mariepop13.auvlo.R;

/** Only the pouch changes the onboarding state. The other scenes are illustrations. */
final class SkyView extends KineticView {
    enum Scene { WELCOME, SIGN_IN, ACCESS, HOME }
    interface Listener {
        void progress(UnwrapMotion motion);
        default void bubbleProgress(int count) {}
        void failed();
    }

    private final UnwrapMotion motion;
    private final Scene scene;
    private final UnwrapRenderer renderer;
    private final AppOrbit orbit;
    private final Listener listener;
    private final int slop;
    private final BubbleTaps bubble;
    private float startX, startY;
    private boolean moved;

    SkyView(Context context, Scene scene, Listener listener) {
        super(context);
        this.scene = scene;
        this.listener = listener;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        bubble = scene == Scene.WELCOME ? new BubbleTaps() : null;
        motion = new UnwrapMotion(getResources().getDisplayMetrics().density, scene != Scene.WELCOME, bubble != null);
        renderer = new UnwrapRenderer(getResources(), motion, scene, R.drawable.auvlo_manta, error -> post(() -> {
            Log.w("Auvlo", "Could not render artwork: " + error);
            if (isAttachedToWindow()) listener.failed();
        }));
        orbit = renderer.orbit;
        setRenderer(renderer);
        setRenderMode(RENDERMODE_WHEN_DIRTY);
        if (scene == Scene.WELCOME) {
            setFocusable(true);
            setContentDescription(context.getString(R.string.meet_auvie));
            setOnClickListener(v -> {
                if (bubble != null) {
                    if (!bubble.click()) return;
                    int count = bubble.count();
                    listener.bubbleProgress(count);
                    if (count < BubbleTaps.REQUIRED) {
                        setStateDescription(context.getString(R.string.intro_tap_progress, count));
                        synchronized (motion) { motion.pressBubble(count); }
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                        requestRender();
                        return;
                    }
                }
                synchronized (motion) {
                    if (motion.opening()) return;
                    motion.open();
                }
                begin();
            });
        } else {
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
    }

    void setLive(boolean live) {
        renderer.live = live;
        requestRender();
    }

    void position(float centerY, float diameter) {
        synchronized (motion) { motion.layout(centerY, diameter); }
        requestRender();
    }

    @Override public CharSequence getAccessibilityClassName() {
        return isClickable() ? Button.class.getName() : android.widget.ImageView.class.getName();
    }

    @Override boolean needsFrames() { return motion.needsFrames(); }

    @Override void tick(float ms, boolean animate) {
        boolean landed = motion.landed();
        synchronized (motion) {
            motion.advance(ms, animate);
            if (orbit != null) orbit.advance(ms * .001f, animate);
        }
        if (scene != Scene.WELCOME) return;
        if (!landed && motion.landed() && animate) performHapticFeedback(HapticFeedbackConstants.GESTURE_END);
        if (motion.opening()) listener.progress(motion);
    }

    private void settle() {
        setClickable(false);
        setFocusable(false);
        setContentDescription(null);
        if (bubble != null) setStateDescription(null);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void rest() {
        pauseFrames();
        synchronized (motion) { motion.rest(); }
        settle();
        listener.progress(motion);
        requestRender();
    }

    void advanceIntro() {
        synchronized (motion) { motion.advanceIntro(); }
    }

    private void begin() {
        settle();
        performHapticFeedback(HapticFeedbackConstants.CONFIRM);
        listener.progress(motion);
        restart();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (bubble != null && event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN) bubble.cancel();
        return super.onTouchEvent(event);
    }

    @Override boolean grab(float x, float y) {
        if (bubble != null) {
            synchronized (motion) { return bubble.press(motion.bubbleHit(x, y), x, y); }
        }
        if (scene == Scene.HOME) return false;
        startX = x;
        startY = y;
        moved = false;
        boolean grip;
        synchronized (motion) {
            if (orbit != null && orbit.touch(x, y)) return true;
            grip = motion.down(x, y);
            if (!motion.holding()) return false;
        }
        if (grip) performHapticFeedback(HapticFeedbackConstants.GESTURE_START);
        return true;
    }

    @Override void drag(float x, float y) {
        if (bubble != null) {
            bubble.move(x, y, slop);
            return;
        }
        if (Math.hypot(x - startX, y - startY) > slop) moved = true;
        if (!moved && scene != Scene.WELCOME) return;
        int tick = (int) (motion.torn() * 10);
        boolean opened;
        synchronized (motion) {
            if (orbit != null && orbit.holding()) {
                orbit.drag(x, y);
                return;
            }
            opened = motion.move(x, y);
        }
        if (opened) begin();
        else if (tick != (int) (motion.torn() * 10)) {
            performHapticFeedback(Build.VERSION.SDK_INT >= 34
                ? HapticFeedbackConstants.SEGMENT_FREQUENT_TICK : HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    @Override void lift(float vx, float vy, boolean released) {
        if (bubble != null) {
            if (bubble.release(released)) performClick();
            return;
        }
        synchronized (motion) {
            if (orbit != null && orbit.holding()) {
                orbit.release(moved ? vx : 0, moved ? vy : 0, !moved && released);
                return;
            }
            motion.up(moved ? vx : 0, moved ? vy : 0);
            if (!moved && released && scene != Scene.WELCOME) motion.replay();
        }
        if (!moved && released && scene == Scene.WELCOME) performClick();
    }
}
