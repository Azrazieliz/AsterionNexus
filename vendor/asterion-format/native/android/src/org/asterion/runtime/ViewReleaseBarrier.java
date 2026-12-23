package org.asterion.runtime;

/** Keeps a view's owner alive until its own worker and every admitted child drain. */
final class ViewReleaseBarrier {
    private int outstanding=1;
    private boolean closing;
    private Runnable completion;

    synchronized boolean retain(){
        if(closing)return false;
        outstanding=Math.addExact(outstanding,1);
        return true;
    }

    synchronized boolean beginClose(Runnable release){
        if(closing){
            if(release!=null)throw new IllegalStateException("View already closed");
            return false;
        }
        closing=true;
        completion=release;
        return true;
    }

    void release(){
        Runnable notify=null;
        synchronized(this){
            if(outstanding<=0||(!closing&&outstanding==1))throw new IllegalStateException("Unbalanced view release");
            outstanding--;
            if(outstanding==0){
                notify=completion;
                completion=null;
            }
        }
        if(notify!=null)notify.run();
    }
}
