package com.asterion.nexus;

/** An ordinary Knowledge request is not a manual or independently reviewed Canvas launch. */
enum NexusImageEntry {
    SIGNED_KNOWLEDGE, MANUAL, REVIEWED, INVALID;

    static boolean applies(String profile) {
        return "E01".equals(profile) || "E02".equals(profile);
    }

    static NexusImageEntry from(boolean ordinary, boolean reviewed, boolean hasReviewPermit) {
        if (reviewed != hasReviewPermit || (ordinary && reviewed)) return INVALID;
        if (ordinary) return SIGNED_KNOWLEDGE;
        return reviewed ? REVIEWED : MANUAL;
    }
}
