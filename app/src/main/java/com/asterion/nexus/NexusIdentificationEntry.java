package com.asterion.nexus;

/** Ordinary Identification is not the manually directed evidence editor. */
enum NexusIdentificationEntry {
    SIGNED_INPUT_UNAVAILABLE, ADVANCED, REVIEWED;

    static final String SIGNED_INPUT_NOTICE=
        "This build can’t run a signed Identification task. It needs a K01 file that binds the instruction and its original. Saved evidence is still available.";

    static boolean requiresSignedInput(String profile){return "E08".equals(profile);}

    static NexusIdentificationEntry from(boolean simpleTask,boolean reviewed){
        if(simpleTask)return SIGNED_INPUT_UNAVAILABLE;
        return reviewed?REVIEWED:ADVANCED;
    }
}
