package com.asterion.nexus;

import java.io.*;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Exact disposable on-disk distinct-measure ledger for document arithmetic.
 * Buckets contain a hash and append offset, but equality always compares the
 * entire typed identity. The value retains exact decimal exponent/precision
 * and dimension. No full source document, source text, or generated answer
 * is stored. Files are unlinked before any observation enters them; process
 * death closes their descriptors, and an existing private reader lease owns
 * the empty scratch directory. */
final class NexusDocumentMeasureLedger implements Closeable {
    enum Entry { NEW, DUPLICATE, CONFLICT }
    interface Factory {NexusDocumentMeasureLedger open(long memory,Runnable cancellation)throws IOException;}
    private static final long SLOT_BYTES=16;
    private static final int HEADER_BYTES=16;
    private final File directory;private final LongSupplier spendable;private final Runnable cancellation;private final Closeable lease;
    private final long memory;private final MessageDigest digest;
    private final byte[] slot=new byte[16];private final ByteBuffer slotBuffer=ByteBuffer.wrap(slot);
    private final byte[] header=new byte[HEADER_BYTES];private final ByteBuffer headerBuffer=ByteBuffer.wrap(header);
    private final byte[] compare;
    private RandomAccessFile buckets,entries;private long capacity=64,count;private boolean closed;
    static NexusDocumentMeasureLedger open(File directory,LongSupplier spendable,long memory,Runnable cancellation,Closeable lease)throws IOException{
        Objects.requireNonNull(lease);try{return new NexusDocumentMeasureLedger(directory,spendable,memory,cancellation,lease);}
        catch(IOException|RuntimeException|Error failure){try{lease.close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
    }
    private NexusDocumentMeasureLedger(File directory,LongSupplier spendable,long memory,Runnable cancellation,Closeable lease)throws IOException{
        this.directory=directory.getCanonicalFile();this.spendable=Objects.requireNonNull(spendable);this.cancellation=Objects.requireNonNull(cancellation);this.lease=lease;this.memory=memory;
        if(!this.directory.isDirectory()||memory<1024)throw new IOException("Insufficient private arithmetic ledger workspace");
        compare=new byte[(int)Math.min(4096L,memory/8)];
        try{digest=MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        try{buckets=emptyBuckets(capacity);entries=anonymous("measures-");}
        catch(IOException|RuntimeException|Error failure){try{if(buckets!=null)buckets.close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
    }
    private void active()throws InterruptedIOException{
        cancellation.run();if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Document arithmetic cancelled");
    }
    private void room(long bytes)throws IOException{
        active();if(bytes<0||bytes>Math.max(0L,spendable.getAsLong()))throw new IOException("Private arithmetic ledger storage unavailable");
    }
    /** A named file never receives a personal measure. The platform must
     * support unlinking an open descriptor; otherwise fail closed. */
    private RandomAccessFile anonymous(String prefix)throws IOException{
        room(4096);File path=Files.createTempFile(directory.toPath(),prefix,".part").toFile();RandomAccessFile file=null;
        try{file=new RandomAccessFile(path,"rw");Files.delete(path.toPath());return file;}
        catch(IOException|RuntimeException failure){if(file!=null)try{file.close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}try{Files.deleteIfExists(path.toPath());}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
    }
    private long indexBytes(long cells)throws IOException{try{return Math.multiplyExact(cells,SLOT_BYTES);}catch(ArithmeticException overflow){throw new IOException("Arithmetic ledger extent unavailable",overflow);}}
    /** Allocate actual bucket bytes before probing them, rather than
     * announcing sparse logical capacity that may not fit the disk. */
    private RandomAccessFile emptyBuckets(long cells)throws IOException{
        long bytes=indexBytes(cells);room(Math.addExact(bytes,4096));RandomAccessFile next=anonymous("buckets-");
        try{byte[] zeros=new byte[compare.length];long left=bytes;while(left>0){active();int n=(int)Math.min(zeros.length,left);room(Math.addExact(n,4096));next.write(zeros,0,n);left-=n;}return next;}
        catch(IOException|RuntimeException|Error failure){try{next.close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
    }
    private static long stringBytes(String value){return Math.addExact(4L,Math.multiplyExact(2L,value.length()));}
    private static void string(DataOutput out,String value)throws IOException{out.writeInt(value.length());out.writeChars(value);}
    private static String string(DataInput in,int available)throws IOException{
        int chars=in.readInt();if(chars<0||2L*chars+4>available)throw new IOException("Invalid exact measure string extent");
        char[] result=new char[chars];for(int i=0;i<chars;i++)result[i]=in.readChar();return new String(result);
    }
    private byte[] key(String table,long row,long column,String statement)throws IOException{
        long bytes=table==null?Math.addExact(1,stringBytes(statement)):Math.addExact(17,stringBytes(table));
        if(bytes>memory/8||bytes>Integer.MAX_VALUE)throw new IOException("Exact measure identity exceeds available ledger memory");
        ByteArrayOutputStream result=new ByteArrayOutputStream(Math.toIntExact(bytes));try(DataOutputStream out=new DataOutputStream(result)){
            if(table==null){out.writeByte(0);string(out,statement);}else{out.writeByte(1);string(out,table);out.writeLong(row);out.writeLong(column);}}
        return result.toByteArray();
    }
    private byte[] value(BigDecimal base,String dimension)throws IOException{
        String decimal=base.toString();long bytes=Math.addExact(stringBytes(dimension),stringBytes(decimal));
        if(bytes>memory/8||bytes>Integer.MAX_VALUE)throw new IOException("Exact measure value exceeds available ledger memory");
        ByteArrayOutputStream result=new ByteArrayOutputStream(Math.toIntExact(bytes));try(DataOutputStream out=new DataOutputStream(result)){string(out,dimension);string(out,decimal);}return result.toByteArray();
    }
    private long hash(byte[] key){return ByteBuffer.wrap(digest.digest(key)).getLong();}
    private void slot(RandomAccessFile index,long bucket)throws IOException{index.seek(indexBytes(bucket));index.readFully(slot);slotBuffer.position(0);}
    private void put(RandomAccessFile index,long bucket,long hash,long offset)throws IOException{
        index.seek(indexBytes(bucket));slotBuffer.position(0);slotBuffer.putLong(hash).putLong(offset+1);index.write(slot);
    }
    private long emptySlot(RandomAccessFile index,long cells,long hash)throws IOException{
        long bucket=hash&(cells-1);for(long i=0;i<cells;i++){
            active();slot(index,bucket);slotBuffer.getLong();if(slotBuffer.getLong()==0)return bucket;bucket=(bucket+1)&(cells-1);}
        throw new IOException("Exact measure index has no free slot");
    }
    private void expand()throws IOException{
        long nextCapacity;try{nextCapacity=Math.multiplyExact(capacity,2L);}catch(ArithmeticException overflow){throw new IOException("Exact measure capacity unavailable",overflow);}
        RandomAccessFile next=emptyBuckets(nextCapacity);try{
            for(long bucket=0;bucket<capacity;bucket++){active();slot(buckets,bucket);long h=slotBuffer.getLong(),address=slotBuffer.getLong();if(address==0)continue;put(next,emptySlot(next,nextCapacity,h),h,address-1);}
        }catch(IOException|RuntimeException|Error failure){try{next.close();}catch(IOException suppressed){failure.addSuppressed(suppressed);}throw failure;}
        RandomAccessFile old=buckets;buckets=next;capacity=nextCapacity;old.close();
    }
    private Entry same(long offset,long expectedHash,byte[] key,BigDecimal base,String dimension)throws IOException{
        entries.seek(offset);entries.readFully(header);headerBuffer.position(0);
        long actualHash=headerBuffer.getLong();int keySize=headerBuffer.getInt(),valueSize=headerBuffer.getInt();
        if(actualHash!=expectedHash||keySize<1||valueSize<8||Math.addExact(Math.addExact(offset,HEADER_BYTES),Math.addExact((long)keySize,valueSize))>entries.length())throw new IOException("Invalid arithmetic ledger record");
        if(keySize!=key.length)return null;
        for(int pos=0;pos<keySize;){active();int n=Math.min(compare.length,keySize-pos);entries.readFully(compare,0,n);for(int i=0;i<n;i++)if(compare[i]!=key[pos+i])return null;pos+=n;}
        if(valueSize>memory/8)throw new IOException("Exact arithmetic value readback exceeds available memory");
        byte[] raw=new byte[valueSize];entries.readFully(raw);try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            String priorDimension=string(in,in.available()),decimal=string(in,in.available());if(in.available()!=0)throw new IOException("Invalid exact arithmetic ledger value");
            BigDecimal prior=new BigDecimal(decimal);return priorDimension.equals(dimension)&&prior.compareTo(base)==0?Entry.DUPLICATE:Entry.CONFLICT;
        }catch(NumberFormatException malformed){throw new IOException("Invalid exact arithmetic ledger decimal",malformed);}
    }
    Entry observe(String table,long row,long column,String statement,BigDecimal base,String dimension)throws IOException{
        active();if(closed)throw new IOException("Arithmetic ledger closed");byte[] key=key(table,row,column,statement);long h=hash(key);
        long bucket=h&(capacity-1);boolean empty=false;for(long i=0;i<capacity;i++){
            active();slot(buckets,bucket);long previous=slotBuffer.getLong(),address=slotBuffer.getLong();
            if(address==0){empty=true;break;}
            if(previous==h){Entry identical=same(address-1,h,key,base,dimension);if(identical!=null)return identical;}
            bucket=(bucket+1)&(capacity-1);
        }
        if(!empty)throw new IOException("Exact measure index has no free slot");
        // Maintain bounded expected probe work. Capacity is derived from
        // actual admitted distinct measures and available disk, never a
        // fixed source count. No unverified entry survives a failed write.
        if(count>=capacity-capacity/3){expand();bucket=emptySlot(buckets,capacity,h);}
        byte[] value=value(base,dimension);long needed=Math.addExact(HEADER_BYTES,Math.addExact((long)key.length,value.length));room(Math.addExact(needed,4096));
        long offset=entries.length();entries.seek(offset);headerBuffer.position(0);headerBuffer.putLong(h).putInt(key.length).putInt(value.length);entries.write(header);entries.write(key);entries.write(value);
        active();put(buckets,bucket,h,offset);count=Math.addExact(count,1L);return Entry.NEW;
    }
    long count(){return count;}
    @Override public void close()throws IOException{
        if(closed)return;closed=true;IOException error=null;
        try{if(entries!=null)entries.close();}catch(IOException e){error=e;}
        try{if(buckets!=null)buckets.close();}catch(IOException e){if(error==null)error=e;else error.addSuppressed(e);}
        try{lease.close();}catch(IOException e){if(error==null)error=e;else error.addSuppressed(e);}
        if(error!=null)throw error;
    }
}
