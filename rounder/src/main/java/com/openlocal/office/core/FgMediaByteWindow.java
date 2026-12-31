package com.openlocal.office.core;

import java.io.IOException;
import java.util.BitSet;
import java.util.Iterator;
import java.util.LinkedHashMap;

/**
 * Session-only sparse byte window for data already read from the exact selected
 * cloud revision. A discontinuity can reuse a previously received byte range
 * without another provider request. No original is written to disk, no hole
 * is zero-filled, and neither a different account nor a different content
 * revision can read the retained bytes.
 */
final class FgMediaByteWindow implements AutoCloseable {
    static final int PAGE=64*1024;
    record Identity(String scope,long objectId,long size,String checksum) {
        Identity {
            if(scope==null||scope.isBlank()||objectId<=0||size<=0||
                checksum==null||!checksum.matches("[0-9a-f]{32}"))
                throw new IllegalArgumentException("Unqualified retained media range");
        }
    }
    private record Key(Identity identity,long page){}
    private static final class Bytes {
        final byte[] data=new byte[PAGE];
        final BitSet present=new BitSet(PAGE);
    }
    private final int maxPages;
    private final LinkedHashMap<Key,Bytes> pages=new LinkedHashMap<>(16,.75f,true);
    private boolean closed;
    FgMediaByteWindow(long maxBytes){
        maxPages=(int)Math.max(1L,Math.min(Integer.MAX_VALUE,maxBytes/PAGE));
    }
    static FgMediaByteWindow session(){
        // This is a working-set cache, not a limit on playable content.
        // Leave the native Media3 sample allocator and foreground UI most
        // of the heap, while retaining nearby re-seek ranges.
        long budget=Math.max(1024L*1024,Math.min(16L*1024*1024,Runtime.getRuntime().maxMemory()/48L));
        return new FgMediaByteWindow(budget);
    }
    static Identity identity(String scope,FgCloudRevision.Selection revision){
        if(revision==null||revision.md5==null||revision.size<=0)return null;
        return new Identity(scope,revision.objectId,revision.size,revision.md5);
    }
    synchronized int read(Identity identity,long position,byte[] destination,int offset,int length){
        if(offset<0||length<0||offset>destination.length-length)throw new IndexOutOfBoundsException();
        if(closed||identity==null||position<0||position>=identity.size||length==0)return 0;
        int target=(int)Math.min((long)length,identity.size-position),done=0;
        while(done<target){
            long at=position+done;
            int local=(int)(at%PAGE);
            Bytes block=pages.get(new Key(identity,at/PAGE));
            if(block==null||!block.present.get(local))break;
            int count=Math.min(target-done,Math.min(PAGE-local,block.present.nextClearBit(local)-local));
            if(count<=0)break;
            System.arraycopy(block.data,local,destination,offset+done,count);
            done+=count;
        }
        return done;
    }
    synchronized void retain(Identity identity,long position,byte[] source,int offset,int length)throws IOException{
        if(offset<0||length<0||offset>source.length-length)throw new IndexOutOfBoundsException();
        if(closed||identity==null||length==0)return;
        if(position<0||position>identity.size||length>identity.size-position)
            throw new IOException("Media range outside selected original");
        int done=0;
        while(done<length){
            long at=position+done;
            int local=(int)(at%PAGE),count=Math.min(PAGE-local,length-done);
            Key key=new Key(identity,at/PAGE);
            Bytes block=pages.computeIfAbsent(key,unused->new Bytes());
            // If two network responses for the same selected revision overlap
            // and disagree, fail rather than mixing representations.
            for(int known=block.present.nextSetBit(local);known>=0&&known<local+count;
                known=block.present.nextSetBit(known+1)){
                if(block.data[known]!=source[offset+done+known-local]){
                    pages.keySet().removeIf(k->k.identity.equals(identity));
                    throw new IOException("Conflicting selected media range");
                }
            }
            System.arraycopy(source,offset+done,block.data,local,count);
            block.present.set(local,local+count);
            done+=count;
            while(pages.size()>maxPages){
                Iterator<Key> eldest=pages.keySet().iterator();
                eldest.next();eldest.remove();
            }
        }
    }
    synchronized long residentBytes(){return (long)pages.size()*PAGE;}
    @Override public synchronized void close(){closed=true;pages.clear();}
}
