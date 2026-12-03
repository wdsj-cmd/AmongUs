package top.arcmc.amongus.sabotage;

import java.util.Arrays;
import java.util.random.RandomGenerator;

/** The three shared frequency settings for an active communications fault. */
final class CommunicationTuning {
    static final int CHANNELS = 3;
    private static final int MAX_LEVEL = 9;

    enum Signal { LOW, HIGH, ALIGNED }

    private final int[] targets = new int[CHANNELS];
    private final int[] levels = new int[CHANNELS];

    CommunicationTuning(RandomGenerator random) {
        for (int channel = 0; channel < CHANNELS; channel++) {
            int target = random.nextInt(MAX_LEVEL + 1);
            int start = random.nextInt(MAX_LEVEL);
            targets[channel] = target;
            levels[channel] = start >= target ? start + 1 : start;
        }
    }

    boolean hasSameTargets(CommunicationTuning other) {
        return other != null && Arrays.equals(targets, other.targets);
    }

    int level(int channel) {
        return levels[channel];
    }

    Signal signal(int channel) {
        int difference = levels[channel] - targets[channel];
        if (difference == 0) {
            return Signal.ALIGNED;
        }
        return difference < 0 ? Signal.LOW : Signal.HIGH;
    }

    boolean adjust(int channel, int step) {
        int previous = levels[channel];
        int updated = Math.clamp(previous + step, 0, MAX_LEVEL);
        levels[channel] = updated;
        return previous != updated;
    }

    boolean calibrated() {
        return Arrays.equals(levels, targets);
    }
}
