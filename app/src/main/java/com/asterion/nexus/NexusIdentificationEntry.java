package com.asterion.nexus;

/** Ordinary Identification is not the manually directed evidence editor. */
enum NexusIdentificationEntry {
    SIGNED_TASK, ADVANCED, REVIEWED, INVALID;

    static final String SIGNED_INPUT_NOTICE=
        "Choose an approved K01 task that contains an instruction and the exact original. A Character appearance alone is not a task.";

    static boolean requiresSignedInput(String profile){return "E08".equals(profile);}

    static NexusIdentificationEntry from(boolean simpleTask,boolean reviewed){
        if(simpleTask)return reviewed?INVALID:SIGNED_TASK;
        return reviewed?REVIEWED:ADVANCED;
    }
}
