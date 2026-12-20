package com.asterion.nexus;

/** A real scroll owns the viewport, unlike a press or a passive update. */
final class NexusGalleryScrollPriority {
    private NexusGalleryScrollPriority(){}

    static boolean ownerMoved(boolean directUserInput,float consumedDy){
        return directUserInput&&Float.isFinite(consumedDy)&&consumedDy!=0f;
    }

    static boolean mayRestore(boolean ownerMoved,boolean touching,boolean pinching,boolean scrolling){
        return !ownerMoved&&(!touching||pinching)&&!scrolling;
    }

    static boolean mayRecord(boolean ownerMoved,boolean oldAnchorMissing,boolean touching,boolean scrolling){
        return !touching&&!scrolling&&(ownerMoved||!oldAnchorMissing);
    }
}
