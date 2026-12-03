package dev.rollout.sdk;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Metric sums waiting to be sent: count, sum and sum of squares per (flag version, variation, metric), which is all
 * the server's statistics need. Exposures ("$exposure") count users: each user once per split, remembered for the
 * last {@value #REMEMBERED_USERS} users seen, so a user evaluated a thousand times is one exposure.
 */
final class Events {

    static final String EXPOSURE = "$exposure";
    static final int REMEMBERED_USERS = 50_000;
    /** Past this many distinct sums waiting (the server has been unreachable for long), new ones are dropped. */
    static final int MAX_PENDING = 10_000;

    record Summary(String flag, long version, int variation, String metric, long n, double sum, double sumSq) {}

    private record Key(String flag, long version, int variation, String metric) {}

    private Map<Key, double[]> pending = new HashMap<>();
    private final Map<String, Boolean> seen = new LinkedHashMap<>(1024, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > REMEMBERED_USERS;
        }
    };
    private long dropped;

    synchronized void add(String flag, long version, int variation, String metric, double value) {
        Key k = new Key(flag, version, variation, metric);
        double[] s = pending.get(k);
        if (s == null) {
            if (pending.size() >= MAX_PENDING) {
                dropped++;
                return;
            }
            s = new double[3];
            pending.put(k, s);
        }
        s[0] += 1;
        s[1] += value;
        s[2] += value * value;
    }

    /** {@code splitId} changes whenever the split does, so a new split counts its users afresh. */
    synchronized void exposure(String flag, long version, int variation, int splitId, String contextKey) {
        if (seen.put(flag + '\u0000' + splitId + '\u0000' + contextKey, Boolean.TRUE) == null) {
            add(flag, version, variation, EXPOSURE, 1);
        }
    }

    synchronized List<Summary> drain() {
        List<Summary> out = new ArrayList<>(pending.size());
        pending.forEach((k, s) ->
                out.add(new Summary(k.flag(), k.version(), k.variation(), k.metric(), (long) s[0], s[1], s[2])));
        pending = new HashMap<>();
        return out;
    }

    /** Puts back sums that could not be sent, to go with the next report. */
    synchronized void restore(List<Summary> unsent) {
        for (Summary s : unsent) {
            Key k = new Key(s.flag(), s.version(), s.variation(), s.metric());
            double[] sums = pending.get(k);
            if (sums == null) {
                if (pending.size() >= MAX_PENDING) {
                    dropped++;
                    continue;
                }
                sums = new double[3];
                pending.put(k, sums);
            }
            sums[0] += s.n();
            sums[1] += s.sum();
            sums[2] += s.sumSq();
        }
    }

    synchronized long dropped() {
        return dropped;
    }
}
