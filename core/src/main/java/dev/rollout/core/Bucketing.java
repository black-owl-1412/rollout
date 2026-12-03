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

    /** 2^53 - 1: the largest integer every SDK language holds exactly (JavaScript numbers are doubles). */
    public static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;

    /**
     * The text a context value is bucketed by: a string as it is, an integer in decimal; null for anything else.
     * Other values are refused because SDKs in other languages would print them differently (Java prints 42.0 as
     * "42.0", JavaScript as "42") and put the same user in different buckets. A whole double counts as an integer,
     * since JavaScript cannot tell 42.0 from 42.
     */
    public static String text(Object value) {
        if (value instanceof String s) {
            return s;
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            long v = ((Number) value).longValue();
            return v >= -MAX_SAFE_INTEGER && v <= MAX_SAFE_INTEGER ? Long.toString(v) : null;
        }
        if (value instanceof Double || value instanceof Float) {
            double d = ((Number) value).doubleValue();
            return d == Math.rint(d) && Math.abs(d) <= MAX_SAFE_INTEGER ? Long.toString((long) d) : null;
        }
        return null;
    }
}
