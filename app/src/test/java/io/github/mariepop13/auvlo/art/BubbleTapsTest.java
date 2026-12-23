package io.github.mariepop13.auvlo.art;
import org.junit.Test;
import static org.junit.Assert.*;

public class BubbleTapsTest {
    @Test public void onlyThirdDeliberateClickCompletes() {
        BubbleTaps taps = new BubbleTaps();
        assertEquals(0, taps.count());
        assertTrue(taps.click()); // keyboard or TalkBack activate the same click gate
        assertEquals(1, taps.count());
        assertTrue(taps.click());
        assertEquals(2, taps.count());
        assertTrue(taps.click());
        assertEquals(3, taps.count());
        assertFalse(taps.click());
        assertFalse(taps.press(true, 50, 50));
    }

    @Test public void outsideDragAndCancelAreNotTaps() {
        BubbleTaps taps = new BubbleTaps();
        assertFalse(taps.press(false, 50, 50));
        assertFalse(taps.release(true));
        assertTrue(taps.press(true, 40, 40));
        taps.move(90, 40, 8);
        taps.move(40, 40, 8);
        assertFalse(taps.release(true));
        assertTrue(taps.press(true, 40, 40));
        assertFalse(taps.release(false));
        assertTrue(taps.press(true, 40, 40));
        taps.cancel();
        assertFalse(taps.release(true));
        assertEquals(0, taps.count());
        assertTrue(taps.press(true, 40, 40));
        taps.move(42, 40, 8);
        assertTrue(taps.release(true));
        assertTrue(taps.click());
        assertEquals(1, taps.count());
        assertEquals(0, new BubbleTaps().count()); // a new welcome starts a fresh tally
    }

    @Test public void rapidTapAndBurstBoundariesPreserveCompressionAndRebound() {
        for (int cadence : new int[]{0, 60, 100}) {
            UnwrapMotion m = new UnwrapMotion(1, false, true);
            UnwrapMotion.Frame f = new UnwrapMotion.Frame();
            m.resize(400, 800);
            m.layout(273, 179);
            m.pressBubble(1);
            m.advance(cadence, true);
            m.sample(f);
            float previous = f.bubblePress;
            float firstAge = f.bubbleTap;
            m.pressBubble(2);
            m.sample(f);
            assertEquals(previous, f.bubblePress, 1e-6f);
            assertEquals(firstAge, f.bubbleEarlierTap, 1e-6f);
            assertEquals(0, f.bubbleTap, 1e-6f);
            m.advance(cadence, true);
            m.sample(f);
            previous = f.bubblePress;
            firstAge = f.bubbleEarlierTap;
            float secondAge = f.bubbleTap;
            float center = f.bag.y;
            m.open();
            m.sample(f);
            assertEquals(previous, f.bubblePress, 1e-6f);
            assertEquals(firstAge, f.bubbleEarlierTap, 1e-6f);
            assertEquals(secondAge, f.bubbleTap, 1e-6f);
            assertEquals(center, f.bag.y, 1e-6f);
            assertEquals(0, f.welcomePour, 0);
            for (int time = 0; time < 510; time++) {
                m.advance(1, true);
                m.sample(f);
                assertTrue(f.bubblePress >= -.401f && f.bubblePress <= 1.001f);
            }
            assertEquals(0, f.bubblePress, 1e-6f);
            assertEquals(1, f.welcomePour, 1e-6f);
        }
    }

    @Test public void reducedMotionClearsAnInFlightTap() {
        UnwrapMotion m = new UnwrapMotion(1, false, true);
        UnwrapMotion.Frame f = new UnwrapMotion.Frame();
        m.pressBubble(1);
        m.advance(50, true);
        m.sample(f);
        assertTrue(f.bubblePress > 0);
        m.advance(0, false);
        m.sample(f);
        assertEquals(0, f.bubblePress, 0);
        assertEquals(1, f.bubbleTap, 0);
        assertEquals(1, f.bubbleEarlierTap, 0);
        assertFalse(m.opening());
    }

    @Test public void pressesCannotAutoPopAndReducedMotionReachesTheGreeting() {
        UnwrapMotion m = new UnwrapMotion(1, false, true);
        UnwrapMotion.Frame f = new UnwrapMotion.Frame();
        m.resize(400, 800);
        m.layout(273, 179);
        assertTrue(m.bubbleHit(200, 408));
        assertFalse(m.bubbleHit(0, 0));
        m.pressBubble(1);
        m.advance(120000, true);
        m.pressBubble(2);
        m.advance(120000, true);
        m.sample(f);
        assertFalse(m.opening());
        assertEquals(0, f.welcomePour, 0);
        assertEquals(0, f.cursor.radius, 0);
        assertTrue(f.bag.radius > 0);
        m.open();
        m.advance(390, true);
        m.sample(f);
        assertTrue(f.welcomePour > 0 && f.welcomePour < 1);
        assertTrue(f.cursor.radius > 0);
        m.advance(0, false);
        m.sample(f);
        assertTrue(m.done());
        assertFalse(m.bubbleHit(200, 408));
        assertEquals(0, f.bag.radius, 0);
        assertTrue(f.cursor.radius > 0);
    }
}
