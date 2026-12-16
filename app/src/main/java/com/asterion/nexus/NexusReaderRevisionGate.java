package com.asterion.nexus;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.function.Supplier;

/** A retained document or registered location is mutable. One reader session owns one
 * revision, including through password entry, retries and cache hits.
 * The UI may inspect this state, but only workers consult the provider. */
final class NexusReaderRevisionGate {
    private volatile String opened;
    private volatile boolean replaced;

    synchronized void admit(String current,String selected,String restored) throws IOException {
        requireUnchanged();
        if(current==null){
            if(opened!=null||selected!=null||restored!=null)throw unavailable();
            return; // A transient, unversioned open never gets durable progress.
        }
        if((selected!=null&&!current.equals(selected))||
            (restored!=null&&!current.equals(restored))||
            (opened!=null&&!current.equals(opened)))replaced=true;
        requireUnchanged();
        opened=current;
    }

    boolean allowsImmediateCache(){return opened==null&&!replaced;}
    boolean replaced(){return replaced;}

    void requireUnchanged() throws IOException {
        if(replaced)throw new IOException("Original changed. Reopen the document.");
    }

    void verify(Supplier<String> read) throws IOException {
        requireUnchanged();
        String expected=opened;
        if(expected==null)return;
        checkCancellation();
        String current=read.get();
        checkCancellation();
        // An unavailable provider can recover. A different observed revision
        // permanently invalidates the session, even if a path later reverts.
        if(current==null)throw unavailable();
        if(!expected.equals(current))replaced=true;
        requireUnchanged();
    }

    private static void checkCancellation() throws InterruptedIOException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Reader request cancelled");
    }
    private static IOException unavailable(){
        return new IOException("Document unavailable. Check access and retry.");
    }
}
