package com.asterion.nexus;

/** Ordinary Identification is not the manually directed evidence editor. */
enum NexusIdentificationEntry {
    DIRECT, SIGNED_TASK, ADVANCED, REVIEWED;

    static final String SIGNED_INPUT_NOTICE=
        "Choose an approved Character (K01) task containing the instruction and its exact original. A file with appearance references alone cannot run Identification.";

    static boolean requiresSignedInput(String profile){return false;}

    static NexusIdentificationEntry from(boolean simpleTask,boolean reviewed){
        if(simpleTask)return DIRECT;
        return reviewed?REVIEWED:ADVANCED;
    }
}
