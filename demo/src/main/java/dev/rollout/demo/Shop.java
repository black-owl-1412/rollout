package dev.rollout.demo;

import dev.rollout.core.Context;
import dev.rollout.core.Evaluation;
import dev.rollout.sdk.RolloutClient;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.locks.LockSupport;

/**
 * The demo's traffic: shoppers searching and checking out, with two flags deciding which code runs.
 *
 * <ul>
 *   <li>{@code search-ranking}, an A/B test: the "learned" ranking converts 11 % of searches into a checkout, the
 *       "classic" one 10 %.
 *   <li>{@code new-checkout}, the release to roll out. The new checkout is faster, but it keeps a cart's lines in an
 *       array of 8: carts of 9 items or more fail (about 6 % of carts). Both versions also fail 1 % of checkouts, when
 *       the payment provider times out.
 * </ul>
 *
 * Each checkout reports {@code error} (0 or 1) and {@code latency_ms}; each search reports {@code conversion}.
 * Environment: ROLLOUT_URL, ROLLOUT_SDK_KEY, SHOP_SEARCHES_PER_SECOND (default 3,000), SHOP_USERS (default 50,000).
 */
public final class Shop {

    private static final String[] COUNTRIES = {"FR", "DE", "US", "GB", "MA", "BR", "JP", "IN"};
    private static final String[] PLANS = {"free", "free", "free", "plus", "plus", "business"};

    private final RolloutClient flags;
    private final SplittableRandom random = new SplittableRandom(2026);
    private final Context[] users;

    // Counted between two status lines.
    private long searches, checkouts, onNew, errorsNew, errorsOld;

    Shop(RolloutClient flags, int userCount) {
        this.flags = flags;
        users = new Context[userCount];
        for (int i = 0; i < userCount; i++) {
            String domain = i % 500 == 0 ? "shop.example" : "example.com"; // one in 500 is staff
            users[i] = new Context(
                    "user-" + i,
                    Map.of(
                            "email", "user-" + i + "@" + domain,
                            "country", COUNTRIES[i % COUNTRIES.length],
                            "plan", PLANS[i % PLANS.length]));
        }
    }

    void search() {
        Context user = users[random.nextInt(users.length)];
        Evaluation ranking = flags.evaluate("search-ranking", user, "classic");
        double rate = "learned".equals(ranking.value()) ? 0.11 : 0.10;
        boolean converted = random.nextDouble() < rate;
        flags.track(ranking, "conversion", converted ? 1 : 0);
        searches++;
        if (converted) checkout(user);
    }

    void checkout(Context user) {
        Evaluation release = flags.evaluate("new-checkout", user, false);
        boolean isNew = Boolean.TRUE.equals(release.value());
        int items = 1;
        while (random.nextDouble() < 0.7) items++;
        boolean failed;
        double latency;
        try {
            latency = isNew ? newCheckout(items) : oldCheckout(items);
            failed = random.nextDouble() < 0.01; // the payment provider timed out
        } catch (ArrayIndexOutOfBoundsException bug) {
            latency = 40 + 10 * random.nextDouble();
            failed = true;
        }
        flags.track(release, "error", failed ? 1 : 0);
        flags.track(release, "latency_ms", latency);
        checkouts++;
        if (isNew) {
            onNew++;
            if (failed) errorsNew++;
        } else if (failed) {
            errorsOld++;
        }
    }

    private double oldCheckout(int items) {
        return 260 + 12 * items + 80 * random.nextDouble();
    }

    /** Faster, and wrong: a fixed array of 8 lines. */
    private double newCheckout(int items) {
        int[] lines = new int[8];
        for (int i = 0; i < items; i++) lines[i] = i;
        return 200 + 10 * items + 60 * random.nextDouble();
    }

    String status(Duration over) {
        double seconds = over.toMillis() / 1000.0;
        long old = checkouts - onNew;
        String line = String.format(
                Locale.ROOT,
                "%.0f searches/s, %.0f checkouts/s; new checkout for %.1f %% of them; errors: old %s, new %s",
                searches / seconds,
                checkouts / seconds,
                checkouts == 0 ? 0 : 100.0 * onNew / checkouts,
                percent(errorsOld, old),
                percent(errorsNew, onNew));
        searches = checkouts = onNew = errorsNew = errorsOld = 0;
        return line;
    }

    private static String percent(long part, long whole) {
        return whole == 0 ? "-" : String.format(Locale.ROOT, "%.1f %%", 100.0 * part / whole);
    }

    public static void main(String[] args) {
        String url = System.getenv().getOrDefault("ROLLOUT_URL", "http://localhost:8080");
        String sdkKey = System.getenv("ROLLOUT_SDK_KEY");
        if (sdkKey == null) {
            System.err.println("set ROLLOUT_SDK_KEY");
            System.exit(2);
        }
        int perSecond = Integer.parseInt(System.getenv().getOrDefault("SHOP_SEARCHES_PER_SECOND", "3000"));
        int userCount = Integer.parseInt(System.getenv().getOrDefault("SHOP_USERS", "50000"));
        RolloutClient flags = RolloutClient.builder(url, sdkKey)
                .startWait(Duration.ofSeconds(30))
                .build();
        Runtime.getRuntime().addShutdownHook(new Thread(flags::close));
        Shop shop = new Shop(flags, userCount);
        System.out.printf("shop: %,d users, %,d searches/s, flags %s%n", userCount, perSecond, flags.status());

        long tick = 10_000_000; // 10 ms, a hundredth of the rate each time
        long next = System.nanoTime();
        long lastStatus = next;
        long version = flags.version("new-checkout");
        while (true) {
            for (int i = 0; i < perSecond / 100; i++) shop.search();
            long now = System.nanoTime();
            if (now - lastStatus >= 10_000_000_000L) {
                System.out.println("shop: " + shop.status(Duration.ofNanos(now - lastStatus)));
                lastStatus = now;
            }
            if (flags.version("new-checkout") != version) {
                version = flags.version("new-checkout");
                System.out.println("shop: new-checkout changed, now version " + version);
            }
            next += tick;
            LockSupport.parkNanos(next - System.nanoTime());
        }
    }
}
