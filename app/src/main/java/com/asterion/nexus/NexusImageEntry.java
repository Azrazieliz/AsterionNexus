package com.asterion.nexus;

/** An ordinary Knowledge request is not a manual or independently reviewed Canvas launch. */
enum NexusImageEntry {
    SIGNED_INPUT_UNAVAILABLE, MANUAL, REVIEWED, INVALID;

    static final String SIGNED_INPUT_NOTICE =
        "Creating an image from a signed Knowledge task isn’t available in this version. " +
        "Reference files can guide an image, but they don’t say what to make.";

    static boolean applies(String profile) {
        return "E01".equals(profile) || "E02".equals(profile);
    }

    static NexusImageEntry from(boolean ordinary, boolean reviewed, boolean hasReviewPermit) {
        if (reviewed != hasReviewPermit || (ordinary && reviewed)) return INVALID;
        if (ordinary) return SIGNED_INPUT_UNAVAILABLE;
        return reviewed ? REVIEWED : MANUAL;
    }
}
