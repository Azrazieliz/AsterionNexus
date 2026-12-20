package com.asterion.nexus;

/** UI projection of the existing Canvas whole-frame and regional roles. */
final class NexusCanvasKnowledgeScope {
    private NexusCanvasKnowledgeScope(){}

    static boolean applies(String profile,boolean editing){
        return switch(profile){
            case "K02","K04"->true;
            case "K01","K03"->!editing;
            default->false;
        };
    }

    static boolean showChoices(boolean simpleTask,boolean opened){
        return !simpleTask||opened;
    }
}
