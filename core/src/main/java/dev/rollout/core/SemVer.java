package dev.rollout.core;

import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Semantic versions (semver.org §11 precedence), for rules like "app version below 2.4.0". Build metadata is ignored.
 * Numbers are compared exactly at any size, as the JavaScript SDK does with BigInt.
 */
record SemVer(BigInteger major, BigInteger minor, BigInteger patch, String[] pre) implements Comparable<SemVer> {

    private static final Pattern FORMAT = Pattern.compile(
            "^v?(0|[1-9]\\d*)(?:\\.(0|[1-9]\\d*))?(?:\\.(0|[1-9]\\d*))?(?:-([0-9A-Za-z.-]+))?(?:\\+[0-9A-Za-z.-]+)?$");

    /** Missing minor or patch counts as 0 ("2" is "2.0.0"); returns null if the text is not a version. */
    static SemVer parse(Object value) {
        if (!(value instanceof String text)) {
            return null;
        }
        Matcher m = FORMAT.matcher(text.trim());
        if (!m.matches()) {
            return null;
        }
        return new SemVer(
                new BigInteger(m.group(1)),
                m.group(2) == null ? BigInteger.ZERO : new BigInteger(m.group(2)),
                m.group(3) == null ? BigInteger.ZERO : new BigInteger(m.group(3)),
                m.group(4) == null ? new String[0] : m.group(4).split("\\."));
    }

    @Override
    public int compareTo(SemVer o) {
        int c = major.compareTo(o.major);
        if (c == 0) c = minor.compareTo(o.minor);
        if (c == 0) c = patch.compareTo(o.patch);
        if (c != 0) return c;
        // A pre-release is lower than the release itself: 1.0.0-rc.1 < 1.0.0.
        if (pre.length == 0 && o.pre.length == 0) return 0;
        if (pre.length == 0) return 1;
        if (o.pre.length == 0) return -1;
        for (int i = 0; i < Math.min(pre.length, o.pre.length); i++) {
            c = comparePre(pre[i], o.pre[i]);
            if (c != 0) return c;
        }
        return Integer.compare(pre.length, o.pre.length);
    }

    private static int comparePre(String a, String b) {
        boolean na = a.chars().allMatch(Character::isDigit);
        boolean nb = b.chars().allMatch(Character::isDigit);
        if (na && nb) return new BigInteger(a).compareTo(new BigInteger(b));
        if (na) return -1; // numeric identifiers are lower than alphanumeric ones
        if (nb) return 1;
        return a.compareTo(b);
    }
}
