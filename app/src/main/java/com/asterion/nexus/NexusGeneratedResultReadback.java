package com.asterion.nexus;

import java.util.LinkedHashMap;
import java.util.function.Supplier;

/** Only an unchanged, explicitly reusable descriptor stamp can skip readback.
 * Keep successful proofs in process memory, never as durable authority. */
final class NexusGeneratedResultReadback<S> {
    private static final int CAPACITY=16;
    private final LinkedHashMap<String,S> retained=new LinkedHashMap<>(CAPACITY,.75f,true);

    void verify(String key,S before,boolean reusable,Supplier<S> current,Runnable readback,Runnable active){
        active.run();
        if(!reusable||!known(key,before))readback.run();
        active.run();
        if(!before.equals(current.get()))throw new IllegalStateException("Retained result changed while opening");
        active.run();
        if(reusable)retain(key,before);
    }

    private synchronized boolean known(String key,S stamp){return stamp.equals(retained.get(key));}

    private synchronized void retain(String key,S stamp){
        retained.put(key,stamp);
        if(retained.size()>CAPACITY)retained.remove(retained.keySet().iterator().next());
    }
}
