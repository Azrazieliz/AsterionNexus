package org.asterion.runtime;

import java.util.concurrent.atomic.AtomicBoolean;

/** Source fixture for a delayed foreground slice after explicit mode changes. */
public final class NativeCollectionPaneContinuationTest {
    private static void require(boolean value){if(!value)throw new AssertionError();}
    public static void main(String[] args){
        AtomicBoolean previous=new AtomicBoolean(),current=new AtomicBoolean();
        require(NativeCollectionPane.foregroundContinuationCurrent(true,false,false,previous,previous));
        require(!NativeCollectionPane.foregroundContinuationCurrent(true,true,false,previous,previous));
        previous.set(true);
        require(!NativeCollectionPane.foregroundContinuationCurrent(true,false,false,previous,previous));
        require(!NativeCollectionPane.foregroundContinuationCurrent(true,false,false,previous,current));
        require(!NativeCollectionPane.foregroundContinuationCurrent(false,false,false,current,current));
        require(!NativeCollectionPane.foregroundContinuationCurrent(true,false,true,current,current));
        require(NativeCollectionPane.foregroundContinuationCurrent(true,false,false,current,current));
    }
}
