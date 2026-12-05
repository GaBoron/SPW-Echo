package dev.gaboron.echo.december;

import org.junit.Test;

import java.util.IdentityHashMap;
import java.util.Random;

import static org.junit.Assert.assertTrue;

public class LeafFallTest {
    @Test public void leafCentersOnlyDescendAtDifferentFrameRatesAndAfterStalls() {
        var frameSteps = new double[]{1.0 / 144, 1.0 / 60, 1.0 / 30, 0.23, 6.1, 18};
        int peakCount = 0;
        for (double step : frameSteps) {
            for (int seed = 0; seed < 12; seed++) {
                var fall = new LeafFall(new Random(seed));
                var first = fall.advanceTo(0).getFirst();
                assertTrue(first.yAt(first.progressAt(0)) < 0);
                var previousPositions = new IdentityHashMap<LeafFlight, Float>();
                for (double time = 0; time < 140; time += step) {
                    var leaves = fall.advanceTo(time);
                    assertTrue(leaves.size() >= 1 && leaves.size() <= 3);
                    peakCount = Math.max(peakCount, leaves.size());
                    previousPositions.keySet().retainAll(leaves);
                    for (var leaf : leaves) {
                        double progress = leaf.progressAt(time);
                        assertTrue(progress >= 0 && progress < 1);
                        assertTrue(leaf.yAt(0) < 0 && leaf.yAt(1) > 1);
                        float y = leaf.yAt(progress);
                        Float previousY = previousPositions.put(leaf, y);
                        assertTrue(previousY == null || y > previousY);
                        assertTrue(leaf.xAt(progress) > 0 && leaf.xAt(progress) < 1);
                    }
                }
            }
        }
        assertTrue(peakCount == 3);
    }
}
