package io.github.isaakrichards.wearout;

/** Compares versions such as 0.10.1. */
final class Version {
    private Version() {}

    /** Anything that is not a version is never newer. */
    static boolean isNewer(String a, String b) {
        if (!isVersion(a) || !isVersion(b)) return false;
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < 3; i++) {
            int order = Integer.compare(Integer.parseInt(x[i]), Integer.parseInt(y[i]));
            if (order != 0) return order > 0;
        }
        return false;
    }

    private static boolean isVersion(String s) {
        return s.matches("[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}");
    }
}
