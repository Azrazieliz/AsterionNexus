package com.asterion.nexus;

/** An ordinary Knowledge request is not a manual or independently reviewed Canvas launch. */
enum NexusImageEntry {
    SIGNED_TASK, MANUAL, REVIEWED, INVALID;

    static final String SIGNED_INPUT_NOTICE =
        "Choose a signed image task for this edition. " +
        "An appearance reference alone does not say what to make.";

    static boolean applies(String profile) {
        return "E01".equals(profile) || "E02".equals(profile);
    }

    static NexusImageEntry from(boolean ordinary, boolean reviewed, boolean hasReviewPermit) {
        if (reviewed != hasReviewPermit || (ordinary && reviewed)) return INVALID;
        if (ordinary) return SIGNED_TASK;
        return reviewed ? REVIEWED : MANUAL;
    }
}
