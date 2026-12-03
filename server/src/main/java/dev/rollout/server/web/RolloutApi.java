package dev.rollout.server.web;

import dev.rollout.server.ApiException;
import dev.rollout.server.Auth;
import dev.rollout.server.guard.Experiments;
import dev.rollout.server.guard.RolloutService;
import dev.rollout.server.guard.RolloutSpec;
import dev.rollout.server.guard.RolloutState;
import dev.rollout.server.store.Rollouts;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Guarded rollouts and experiment results (admin token). */
@RestController
@RequestMapping("/api")
public class RolloutApi {

    private final RolloutService service;
    private final Rollouts rollouts;
    private final Experiments experiments;

    public RolloutApi(RolloutService service, Rollouts rollouts, Experiments experiments) {
        this.service = service;
        this.rollouts = rollouts;
        this.experiments = experiments;
    }

    @PostMapping("/flags/{key}/rollout")
    @ResponseStatus(HttpStatus.CREATED)
    public RolloutState start(
            @PathVariable String key, @RequestBody RolloutSpec spec, @RequestAttribute(Auth.ACTOR) String actor) {
        return service.start(key, spec, actor);
    }

    @GetMapping("/flags/{key}/rollout")
    public RolloutState rollout(@PathVariable String key) {
        return rollouts.get(key).orElseThrow(() -> ApiException.notFound("flag " + key + " has no guarded rollout"));
    }

    @PostMapping("/flags/{key}/rollout/abort")
    public RolloutState abort(@PathVariable String key, @RequestAttribute(Auth.ACTOR) String actor) {
        return service.abort(key, actor);
    }

    /** Every flag's latest guarded rollout, newest first. */
    @GetMapping("/rollouts")
    public List<RolloutState> rollouts() {
        return rollouts.all();
    }

    @GetMapping("/flags/{key}/results")
    public Experiments.Results results(@PathVariable String key, @RequestParam(required = false) Integer control) {
        return experiments.results(key, control);
    }
}
