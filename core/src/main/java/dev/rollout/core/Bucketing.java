package dev.rollout.core;

/**
 * Where a user falls in a percentage rollout: a number from 0 to 9,999 (basis points of the population).
 *
 * <p>Deterministic, so a user keeps their variation across requests, servers and SDKs; and salted per flag, so being
 * in the first 10 % of one rollout says nothing about another. Increasing a rollout from 10 % to 20 % only adds users:
 * everyone in the first 10 % stays in.
 */
public final class Bucketing {

    public static final int BUCKETS = 10_000;

    private Bucketing() {}

    public static int bucket(String flagKey, String salt, String bucketingValue) {
        int hash = Murmur3.hash32(flagKey + "." + salt + "." + bucketingValue, 0);
        return (int) (Integer.toUnsignedLong(hash) % BUCKETS);
    }
}
