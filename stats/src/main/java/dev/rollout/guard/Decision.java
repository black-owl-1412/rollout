package dev.rollout.guard;

import dev.rollout.stats.Comparison;

/** What the controller does after looking at a stage's data. */
public sealed interface Decision {

    /** Not enough time or data yet, and no sign of harm. */
    record Wait(String why) implements Decision {}

    /** Move to the next stage. */
    record Advance(int nextStage) implements Decision {}

    /** The last stage passed: serve the new variation to everyone. */
    record Complete() implements Decision {}

    /** A guard metric is worse with the new variation, beyond its tolerance: go back to the old one. */
    record Rollback(String metric, Comparison evidence) implements Decision {}
}
