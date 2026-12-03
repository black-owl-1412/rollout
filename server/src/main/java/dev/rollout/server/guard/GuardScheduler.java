package dev.rollout.server.guard;

import dev.rollout.server.store.Rollouts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Checks every running guarded rollout, each in its own transaction, so one failure does not stop the others. */
@Component
class GuardScheduler {

    private static final Logger log = LoggerFactory.getLogger(GuardScheduler.class);

    private final Rollouts rollouts;
    private final RolloutService service;

    GuardScheduler(Rollouts rollouts, RolloutService service) {
        this.rollouts = rollouts;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${rollout.guard-interval-millis}")
    void tick() {
        for (String key : rollouts.running()) {
            try {
                service.check(key);
            } catch (RuntimeException e) {
                log.error("guarded rollout of {}: check failed, will retry", key, e);
            }
        }
    }
}
