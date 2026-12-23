package org.asterion.runtime;

import android.graphics.Bitmap;
import java.io.IOException;
import java.lang.ref.PhantomReference;
import java.lang.ref.ReferenceQueue;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicLong;

/** Native process reservations owned by the actual shared Android viewer.
 * GPU display-list and compositor storage are not attributed to this meter. */
final class ForeignMemory {
    static { System.loadLibrary("asterion_store"); }
    private static final ReferenceQueue<Bitmap> COLLECTED=new ReferenceQueue<>();
    private static final HashSet<HeldBitmap> LIVE=new HashSet<>();
    private ForeignMemory(){}

    static final class Lease implements AutoCloseable{
        private final AtomicLong id;
        private Lease(long value){id=new AtomicLong(value);}
        @Override public void close(){long owned=id.getAndSet(0);if(owned!=0)release0(owned);}
    }
    private static final class HeldBitmap extends PhantomReference<Bitmap>{
        private final Lease lease;
        private HeldBitmap(Bitmap bitmap,Lease lease){super(bitmap,COLLECTED);this.lease=lease;}
    }

    static synchronized void collect(){
        HeldBitmap entry;
        while((entry=(HeldBitmap)COLLECTED.poll())!=null){
            LIVE.remove(entry);entry.clear();entry.lease.close();
        }
    }
    static synchronized void track(Bitmap actual,Lease lease){
        LIVE.add(new HeldBitmap(actual,lease));
    }
    static Lease reserve(long bytes)throws IOException{
        collect();
        if(bytes<=0)throw new IOException("E_TYPE: positive foreign memory grant");
        long token=retain0(bytes);
        if(token==0)throw new IOException("E_RESOURCE_EXHAUSTED: no Android viewer lease");
        try{return new Lease(token);}catch(RuntimeException|Error problem){release0(token);throw problem;}
    }
    static long frameArrayBytes(int width,int height){
        return Math.addExact(4096,Math.multiplyExact(Math.multiplyExact((long)width,height),4));
    }
    static long frameBitmapBytes(int width,int height){
        long row=Math.multiplyExact((long)width,4);
        long aligned=Math.addExact(row,63)&~63L;
        return Math.addExact(4096,Math.multiplyExact(aligned,height));
    }
    private static native long retain0(long bytes)throws IOException;
    private static native void release0(long token);
}
