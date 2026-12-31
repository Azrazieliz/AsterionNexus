package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shared private derived-image cache. Its only inputs are decoded bitmaps, not
 * source streams, so neither an original file nor an acquisition obligation can
 * become an entry. Identity and revision are part of the key; callers must
 * authorize their source before and after cache access.
 */
public final class FgDerivedPreviewCache {
    private static final int SHARDS=32, MAX_ENCODED=8*1024*1024;
    // 1920×1080 (or rotated equivalent); source aspect ratio is preserved
    // and square/wide sources remain bounded by the decoded pixel budget.
    // The historical cache identity deliberately stays unchanged: formerly
    // certified previews survive upgrades and need not be re-downloaded.
    static final int PREVIEW_EDGE=1920;
    static final long PREVIEW_PIXELS=2073600L;
    static double previewScale(int width,int height){
        if(width<1||height<1)throw new IllegalArgumentException("Invalid preview dimensions");
        return Math.min(1.0,Math.min((double)PREVIEW_EDGE/Math.max(width,height),
            Math.sqrt((double)PREVIEW_PIXELS/((double)width*height))));
    }
    private static final long TEMPORARY_MS=5*60*1000L;
    // Cloud paths cannot contain NUL. The suffix is a migration hint only,
    // excluded from the canonical revision key used for both memory and disk.
    private static final String LEGACY_ALIAS="\0nexus-legacy\0";
    private static long freeReserve(File directory){
        return FgDerivedPreviewRetention.freeReserve(directory.getTotalSpace());
    }
    private static final AtomicLong storagePressure=new AtomicLong(), migrations=new AtomicLong();
    public static final class StoragePressure extends IOException {
        StoragePressure(){super("Persistent preview storage is low; existing previews retained");}
    }
    private static final AtomicLong quickGenerations=new AtomicLong(), originalGenerations=new AtomicLong(),
        rateLimited=new AtomicLong(), invalidPayload=new AtomicLong(), unavailable=new AtomicLong(), cancelled=new AtomicLong(),
        encodeFailure=new AtomicLong();
    public static void recordPreviewFailure(Exception error){
        if(error instanceof FgProviderRateGate.RateLimitedException){rateLimited.incrementAndGet();return;}
        if(error instanceof InterruptedIOException||error instanceof InterruptedException||Thread.currentThread().isInterrupted()){
            cancelled.incrementAndGet();return;
        }
        // Bounded counters, never error strings, URLs, paths or credentials.
        if(error instanceof android.graphics.ImageDecoder.DecodeException)invalidPayload.incrementAndGet();
        else unavailable.incrementAndGet();
    }
    private static final ReentrantLock[] locks=new ReentrantLock[SHARDS];
    // The JVM rejects overlapping channel locks, even on different threads.
    // These local generation locks match the bounded set of on-disk stripes.
    private static final ConcurrentHashMap<String,ReentrantLock> generators=new ConcurrentHashMap<>();
    private static final Semaphore decoders=new Semaphore(2,true);
    // Fast provider thumbnails must not queue behind original staging/decoding.
    private static final Semaphore thumbnailDecoders=new Semaphore(3,true);
    private static final AtomicLong memoryHits=new AtomicLong(), diskHits=new AtomicLong(),
        misses=new AtomicLong(), writes=new AtomicLong(), corrupt=new AtomicLong(),
        encodedBytes=new AtomicLong(), evictions=new AtomicLong(),
        diskBytesRead=new AtomicLong(), diskHitMs=new AtomicLong(), generatedMs=new AtomicLong();
    private static final class Memory {
        final Bitmap image; final long expires;
        volatile long accessed=System.currentTimeMillis();
        Memory(Bitmap image,long expires){this.image=image;this.expires=expires;}
        Bitmap access(){accessed=System.currentTimeMillis();return image;}
    }
    private static final LruCache<String,Memory> memory=new LruCache<String,Memory>(40*1024*1024){
        @Override protected int sizeOf(String key,Memory value){return Math.max(1,value.image.getAllocationByteCount());}
    };
    static {for(int i=0;i<SHARDS;i++)locks[i]=new ReentrantLock(true);}
    private FgDerivedPreviewCache(){}
    public interface Generator { Produced generate() throws Exception; }
    public static final class Produced {
        public final Bitmap bitmap; public final boolean durable;
        public Produced(Bitmap bitmap,boolean durable){this.bitmap=bitmap;this.durable=durable;}
    }
    private static final class Entry {
        final File file; final long expires; final int width,height;
        Entry(File file,long expires){this(file,expires,0,0);}
        Entry(File file,long expires,int width,int height){this.file=file;this.expires=expires;this.width=width;this.height=height;}
    }
    public static String identity(String... parts){
        StringBuilder out=new StringBuilder("derived-1440-v2:");
        for(String part:parts){String p=part==null?"":part;out.append(p.length()).append(':').append(p);}
        return out.toString();
    }
    public static String cloudIdentity(String scope,String path,String objectId,long size,long modified,String kind){
        // Invalidate only the old video-poster identities, preserving all
        // existing artwork/book cache entries and the source library.
        String versionedKind=FgRounderVideoPreviews.isVideo(path)&&
            ("visible".equals(kind)||"server-only".equals(kind))?kind+"-video-quality-v2":kind;
        long revision=FgCloudRevision.canonicalMillis(modified);
        String legacy=identity("cloud",scope,path,objectId,Long.toString(size),Long.toString(revision),versionedKind);
        if(scope==null||scope.isEmpty()||objectId==null||!objectId.matches("[1-9][0-9]*")||size<0||revision<=0)
            return legacy;
        return identity("cloud-object",scope,objectId,Long.toString(size),Long.toString(revision),versionedKind)
            +LEGACY_ALIAS+legacy;
    }
    /** A new prepared original binds the actual provider checksum as well
     * as the account and object. Unlike clock-only historical previews,
     * this key survives a metadata-only modification across rename/move. */
    public static String cloudPreparedIdentity(String scope,String path,String objectId,long size,long modified,String kind,String md5){
        if(scope==null||scope.isEmpty()||objectId==null||!objectId.matches("[1-9][0-9]*")||
            size<0||md5==null||!md5.matches("[0-9a-f]{32}"))
            return cloudIdentity(scope,path,objectId,size,modified,kind);
        return identity("cloud-prepared-content-v1",scope,objectId,Long.toString(size),md5,kind);
    }
    /** The caller supplies equivalent verified content identities. The legacy
     * key is canonicalized so nested aliases cannot create another hash. */
    public static String withLegacyAlias(String primary,String legacy){
        int split=legacy.indexOf(LEGACY_ALIAS);
        return primary+LEGACY_ALIAS+(split<0?legacy:legacy.substring(0,split));
    }
    private static String hex(byte[] bytes){
        final char[] alphabet="0123456789abcdef".toCharArray();
        char[] out=new char[bytes.length*2];
        for(int i=0;i<bytes.length;i++){
            int b=bytes[i]&255;out[2*i]=alphabet[b>>>4];out[2*i+1]=alphabet[b&15];
        }
        return new String(out);
    }
    private static String key(String identity)throws Exception{
        int split=identity.indexOf(LEGACY_ALIAS);
        return hashIdentity(split<0?identity:identity.substring(0,split));
    }
    private static String hashIdentity(String identity)throws Exception{
        return hex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));
    }
    private static String legacyKey(String identity)throws Exception{
        int split=identity.indexOf(LEGACY_ALIAS);
        return split<0?null:hashIdentity(identity.substring(split+LEGACY_ALIAS.length()));
    }
    private static String checksum(File file)throws Exception{
        MessageDigest digest=MessageDigest.getInstance("SHA-256");
        try(InputStream input=new FileInputStream(file)){
            byte[] block=new byte[32768];int n;long count=0;
            while((n=input.read(block))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                count+=n;if(count>MAX_ENCODED)throw new IOException("Derived preview too large");
                digest.update(block,0,n);
            }
        }
        return hex(digest.digest());
    }
    private static File root(Context context){return new File(context.getNoBackupFilesDir(),"nexus-derived-previews-v2");}
    private static int shard(String key){return Integer.parseInt(key.substring(0,2),16)%SHARDS;}
    private static File directory(Context context,int shard){return new File(root(context),Integer.toString(shard));}
    private static long budget(Context context){
        // Preserve explicit nondefault capacity choices, but retire the
        // old 512 MiB default. Existing WebPs are never recompressed or reset.
        int mib=context.getSharedPreferences("nexus_preview_cache",Context.MODE_PRIVATE).getInt("capacity_mib",0);
        if(mib==512)mib=0;
        return FgDerivedPreviewRetention.capacityBytes(context.getFilesDir().getTotalSpace(),mib)/SHARDS;
    }
    private static boolean current(long expires){return expires==0||expires>System.currentTimeMillis();}
    private static File webpDirectory(File directory,String key){return new File(directory,"webp-"+key.substring(2,4));}
    private static File temporaryDirectory(File directory){return new File(directory,"temporary");}
    /** A small persistent exact-key index, populated as previews are
     * verified or committed. It is not a second file inventory: no startup
     * sweep, no network fetch, and no eager migration of old WebPs. */
    private static final class PreviewIndex extends android.database.sqlite.SQLiteOpenHelper {
        PreviewIndex(Context context){super(context.getApplicationContext(),"nexus-derived-preview-index-v1.db",null,1);setWriteAheadLoggingEnabled(true);}
        @Override public void onCreate(android.database.sqlite.SQLiteDatabase db){
            db.execSQL("CREATE TABLE entries(key TEXT NOT NULL,lane INTEGER NOT NULL,filename TEXT NOT NULL,PRIMARY KEY(key,lane))");
        }
        @Override public void onUpgrade(android.database.sqlite.SQLiteDatabase db,int previous,int next){}
    }
    private static volatile PreviewIndex previewIndex;
    private static PreviewIndex index(Context context){
        PreviewIndex current=previewIndex;
        if(current!=null)return current;
        synchronized(FgDerivedPreviewCache.class){
            if(previewIndex==null)previewIndex=new PreviewIndex(context);
            return previewIndex;
        }
    }
    private static int lane(File location,String extension){
        if(".preview".equals(extension))return 2;
        return "temporary".equals(location.getName())?1:0;
    }
    private static String indexedName(Context context,String key,int lane){
        try(android.database.Cursor row=index(context).getReadableDatabase().rawQuery(
                "SELECT filename FROM entries WHERE key=? AND lane=?",new String[]{key,Integer.toString(lane)})){
            return row.moveToFirst()?row.getString(0):null;
        }catch(RuntimeException unavailable){return null;}
    }
    private static void forgetName(Context context,String key,int lane,String filename){
        try{index(context).getWritableDatabase().delete("entries","key=? AND lane=? AND filename=?",
            new String[]{key,Integer.toString(lane),filename});}
        catch(RuntimeException unavailable){/* Payloads remain usable without the hint. */}
    }
    private static void rememberName(Context context,File location,String key,String extension,Entry entry){
        try{index(context).getWritableDatabase().execSQL("INSERT OR REPLACE INTO entries(key,lane,filename) VALUES(?,?,?)",
            new Object[]{key,lane(location,extension),entry.file.getName()});}
        catch(RuntimeException unavailable){/* Payload commit is independent of the lookup hint. */}
    }
    private static File indexedFile(File directory,String key,String extension,String name){
        if(name==null||!name.matches(java.util.regex.Pattern.quote(key)+"\\.[0-9]+\\.[a-f0-9]{64}"+java.util.regex.Pattern.quote(extension)))
            return null;
        File file=new File(directory,name);
        return file.isFile()?file:null;
    }
    private static Entry verifyEntry(File file,String extension)throws Exception{
        try{
            String[] parts=file.getName().split("\\.");
            if(parts.length!=4)throw new IOException("Bad derived cache record");
            long expires=Long.parseLong(parts[1]);
            if(!current(expires)){file.delete();return null;}
            if(file.length()<32||file.length()>MAX_ENCODED||!parts[2].equals(checksum(file)))
                throw new IOException("Derived preview checksum mismatch");
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(file.getAbsolutePath(),bounds);
            if(bounds.outWidth<=0||bounds.outHeight<=0||Math.max(bounds.outWidth,bounds.outHeight)>PREVIEW_EDGE||
               (long)bounds.outWidth*bounds.outHeight>PREVIEW_PIXELS)throw new IOException("Invalid derived dimensions");
            if(".webp".equals(extension)&&!"image/webp".equals(bounds.outMimeType))throw new IOException("Invalid WebP payload");
            long now=System.currentTimeMillis();
            if(now-file.lastModified()>=60000L)file.setLastModified(now);
            return new Entry(file,expires,bounds.outWidth,bounds.outHeight);
        }catch(InterruptedIOException interrupted){throw interrupted;}
        catch(Exception invalid){corrupt.incrementAndGet();return null;}
    }
    private static Entry find(Context context,File directory,String key,String extension)throws Exception{
        int lane=lane(directory,extension);
        String remembered=indexedName(context,key,lane);
        if(remembered!=null){
            File direct=indexedFile(directory,key,extension,remembered);
            if(direct!=null){
                Entry entry=verifyEntry(direct,extension);
                if(entry!=null)return entry;
            }
            forgetName(context,key,lane,remembered);
        }
        // Old cache installations are adopted one accessed key at a time.
        File[] entries=directory.listFiles((d,n)->n.startsWith(key+".")&&n.endsWith(extension));
        if(entries==null)return null;
        Arrays.sort(entries,Comparator.comparingLong(File::lastModified).reversed());
        for(File file:entries){
            Entry entry=verifyEntry(file,extension);
            if(entry!=null){rememberName(context,directory,key,extension,entry);return entry;}
        }
        return null;
    }
    /** A conservative durable byte account per shard, protected by the same
     * cross-process shard lock as the payload. Charge BEFORE atomic rename:
     * even a crash can only overcount, never silently undercount committed
     * bytes. Deletions/migrations can overcount until the next reclamation.
     * Old installations are measured once; no cache is cleared or re-encoded. */
    private static android.util.AtomicFile usageFile(File dir){
        return new android.util.AtomicFile(new File(dir,"accounted-bytes-v1"));
    }
    private static long accounted(File dir)throws IOException{
        try(DataInputStream in=new DataInputStream(usageFile(dir).openRead())){
            long n=in.readLong();
            if(n>=0&&in.read()==-1)return n;
        }catch(IOException invalid){/* recover from actual derived files */}
        long measured=FgDerivedPreviewRetention.bytes(dir);
        saveAccounted(dir,measured);return measured;
    }
    private static void saveAccounted(File dir,long bytes)throws IOException{
        android.util.AtomicFile file=usageFile(dir);
        FileOutputStream out=file.startWrite();
        try{
            DataOutputStream data=new DataOutputStream(out);
            data.writeLong(bytes);data.flush();out.getFD().sync();
            file.finishWrite(out);
        }catch(IOException|RuntimeException error){file.failWrite(out);throw error;}
    }
    private static long reclaim(Context context,File dir,File keep,long target)throws IOException{
        evictions.addAndGet(FgDerivedPreviewRetention.prune(dir,keep,target,System.currentTimeMillis(),recentAccess(context)));
        long actual=FgDerivedPreviewRetention.bytes(dir);
        saveAccounted(dir,actual);return actual;
    }
    private static void reservePayload(Context context,File dir,long bytes,File keep)throws IOException{
        // A persistent preview is not an optional LRU cache allocation.
        // Physical capacity (including Android's safety reserve) is the
        // admission boundary; old durable entries are never sacrificed.
        long used=accounted(dir);
        if(dir.getUsableSpace()<freeReserve(dir)+bytes)throw new StoragePressure();
        saveAccounted(dir,Math.addExact(used,bytes));
    }
    private static void reclaimFreeSpace(Context context,int preferred)throws Exception{
        long reserve=freeReserve(context.getNoBackupFilesDir())+MAX_ENCODED;
        for(int i=0;i<SHARDS;i++){
            int s=(preferred+i)%SHARDS;File dir=directory(context,s);
            if(context.getNoBackupFilesDir().getUsableSpace()>=reserve)return;
            if(!dir.isDirectory())continue;
            underFileLock(locks[s],new File(dir,"cache.lock"),()->{
                long shortage=Math.max(0L,reserve-dir.getUsableSpace());
                if(shortage>0){
                    long used=accounted(dir);
                    reclaim(context,dir,null,Math.max(0L,used-shortage));
                }
                return null;
            });
        }
    }
    private static java.util.function.ToLongFunction<File> recentAccess(Context context){
        String prefix=root(context).getAbsolutePath()+":";
        java.util.Map<String,Memory> retained=memory.snapshot();
        return file->{
            String name=file.getName();
            Memory hit=retained.get(prefix+name.substring(0,64));
            return hit==null?file.lastModified():Math.max(file.lastModified(),hit.accessed);
        };
    }
    private static void requireCapacity(File directory)throws IOException{
        if(directory.getUsableSpace()<freeReserve(directory)+MAX_ENCODED){
            storagePressure.incrementAndGet();throw new StoragePressure();
        }
    }
    private static final class StagedWebp implements AutoCloseable{
        final File partial,targetDir;
        final String key,digest;
        final long expires,bytes,modified;
        final int width,height;
        StagedWebp(File partial,File targetDir,String key,String digest,long expires,int width,int height){
            this.partial=partial;this.targetDir=targetDir;this.key=key;this.digest=digest;this.expires=expires;
            bytes=partial.length();modified=partial.lastModified();this.width=width;this.height=height;
        }
        @Override public void close(){if(partial.exists())partial.delete();}
    }
    /** Encoding, sync, bounds and digest only touch this unique uncommitted
     * scratch file. Reclamation recognizes committed names exclusively, so
     * an unrelated cold reader can proceed on this shard during all of it. */
    private static StagedWebp stageWebp(File directory,String key,Bitmap bitmap,long expires)throws Exception{
        File targetDir=expires==0?webpDirectory(directory,key):temporaryDirectory(directory);
        requireCapacity(directory);
        if(!targetDir.isDirectory()&&!targetDir.mkdirs()&&!targetDir.isDirectory())
            throw new IOException("Persistent preview directory unavailable");
        File partial=File.createTempFile(key+".",".part",targetDir);
        boolean prepared=false;
        try{
            try(FileOutputStream output=new FileOutputStream(partial)){
                Bitmap.CompressFormat format=android.os.Build.VERSION.SDK_INT>=30
                    ?Bitmap.CompressFormat.WEBP_LOSSY:Bitmap.CompressFormat.WEBP;
                int quality=Math.max(bitmap.getWidth(),bitmap.getHeight())>=1080?90:84;
                if(!bitmap.compress(format,quality,output)){
                    encodeFailure.incrementAndGet();throw new IOException("WebP preview encoding failed");
                }
                output.getFD().sync();
            }
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(partial.getAbsolutePath(),bounds);
            if(partial.length()<32||partial.length()>MAX_ENCODED||!"image/webp".equals(bounds.outMimeType)||
                bounds.outWidth!=bitmap.getWidth()||bounds.outHeight!=bitmap.getHeight())
                throw new IOException("WebP preview verification failed");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
            StagedWebp staged=new StagedWebp(partial,targetDir,key,checksum(partial),expires,bounds.outWidth,bounds.outHeight);
            prepared=true;return staged;
        }finally{if(!prepared&&partial.exists())partial.delete();}
    }
    /** Caller holds the exact shard's read/eviction lock. Nothing is
     * discoverable as a prepared preview until this capacity-checked rename. */
    private static Entry commitWebp(Context context,File directory,StagedWebp staged,File keep)throws Exception{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
        if(!staged.partial.isFile()||staged.partial.length()!=staged.bytes||staged.partial.lastModified()!=staged.modified)
            throw new IOException("Staged preview changed before publication");
        File target=new File(staged.targetDir,staged.key+"."+staged.expires+"."+staged.digest+".webp");
        reservePayload(context,directory,staged.bytes,keep);
        if(!staged.partial.renameTo(target))throw new IOException("WebP preview atomic commit failed");
        writes.incrementAndGet();encodedBytes.addAndGet(target.length());
        Entry entry=new Entry(target,staged.expires,staged.width,staged.height);
        dropDisplayVariants(context,staged.key);
        rememberName(context,staged.targetDir,staged.key,".webp",entry);
        return entry;
    }
    // Historical legacy migration is rare and retains its prior exact read
    // lock. Ordinary production and explicit recovery use stageAndCommit.
    private static Entry writeWebp(Context context,File directory,String key,Bitmap bitmap,long expires,File keep)throws Exception{
        try(StagedWebp staged=stageWebp(directory,key,bitmap,expires)){
            return commitWebp(context,directory,staged,keep);
        }
    }
    /** Keep existing identities: migrate only an accessed legacy entry, using
     * local pixels, and delete it only after the WebP is verified and committed. */
    private static Entry findOrMigrate(Context context,File directory,String key)throws Exception{
        Entry modern=find(context,webpDirectory(directory,key),key,".webp");
        if(modern!=null)return modern;
        Entry legacy=find(context,directory,key,".preview");
        if(legacy!=null&&legacy.expires==0){
            Bitmap bitmap=null;
            try{
                requireCapacity(directory);
                bitmap=BitmapFactory.decodeFile(legacy.file.getAbsolutePath());
                if(bitmap!=null){
                    Entry migrated=writeWebp(context,directory,key,bitmap,0,legacy.file);
                    migrations.incrementAndGet();legacy.file.delete();return migrated;
                }
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(Exception migrationFailed){/* Valid old preview stays usable. */}
            catch(OutOfMemoryError memoryPressure){/* Retain old preview. */}
            finally{if(bitmap!=null)bitmap.recycle();}
            return legacy;
        }
        modern=find(context,temporaryDirectory(directory),key,".webp");
        return modern!=null?modern:legacy;
    }
    private static Bitmap bounded(Bitmap bitmap){
        int w=bitmap.getWidth(),h=bitmap.getHeight();
        double ratio=previewScale(w,h);
        if(ratio>=1)return bitmap;
        Bitmap scaled=Bitmap.createScaledBitmap(bitmap,Math.max(1,(int)Math.floor(w*ratio)),Math.max(1,(int)Math.floor(h*ratio)),true);
        if(scaled!=bitmap)bitmap.recycle();
        return scaled;
    }
    private interface Reader<T>{T read(Entry entry)throws Exception;}
    private interface Locked<T>{T run()throws Exception;}
    private static <T> T underFileLock(ReentrantLock local,File lockFile,Locked<T> action)throws Exception{
        return FgPreviewPublication.locked(local,lockFile,action::run);
    }
    private static Entry aliasEntry(Context context,File targetDir,String key,File oldDir,String alias)throws Exception{
        Entry old=findOrMigrate(context,oldDir,alias);
        if(old==null||old.expires!=0||!old.file.getName().endsWith(".webp"))return old;
        // Already verified local WebP: move it into the canonical object
        // bucket without decoding, re-encoding, or contacting the provider.
        try{
            File bucket=webpDirectory(targetDir,key);
            if(!bucket.isDirectory()&&!bucket.mkdirs()&&!bucket.isDirectory())return old;
            File target=new File(bucket,key+".0."+checksum(old.file)+".webp");
            if(!targetDir.equals(oldDir))reservePayload(context,targetDir,old.file.length(),null);
            if(old.file.renameTo(target)){
                migrations.incrementAndGet();
                Entry migrated=new Entry(target,0,old.width,old.height);
                dropDisplayVariants(context,key);
                rememberName(context,bucket,key,".webp",migrated);
                return migrated;
            }
        }catch(InterruptedIOException interrupted){throw interrupted;}
        catch(Exception unavailable){/* The legacy entry remains readable. */}
        return old;
    }
    /** Caller has independently proved that the exact two originals have
     * identical visible pixels and metadata. Preserve the already verified
     * derived WebP for the successor without moving or evicting the prior
     * preview, opening either original, or introducing another lossy encode.
     * The new identity is durable only after exact derivative-byte readback. */
    public static boolean copyVerifiedDurable(Context context,String source,String target)throws Exception{
        String from=key(source),to=key(target);
        if(from.equals(to))return hasVerifiedDurable(context,source);
        int a=shard(from),b=shard(to),first=Math.min(a,b),second=Math.max(a,b);
        Locked<Boolean> action=()->{
            File sourceDir=directory(context,a),targetDir=directory(context,b);
            File bucket=webpDirectory(targetDir,to);
            Entry already=find(context,bucket,to,".webp");
            if(already!=null&&already.expires==0)return true;
            Entry old=find(context,webpDirectory(sourceDir,from),from,".webp");
            if(old==null||old.expires!=0)return false;
            long bytes=old.file.length();
            if(targetDir.getUsableSpace()<Math.addExact(freeReserve(targetDir),bytes))throw new StoragePressure();
            if(!bucket.isDirectory()&&!bucket.mkdirs()&&!bucket.isDirectory())throw new IOException("Persistent preview directory unavailable");
            File partial=File.createTempFile(to+".",".part",bucket);
            try{
                String digest=checksum(old.file);
                try(FileInputStream in=new FileInputStream(old.file);FileOutputStream out=new FileOutputStream(partial)){
                    byte[] buffer=new byte[64*1024];long total=0;
                    for(int count;(count=in.read(buffer))!=-1;){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                        if(count<=0)throw new IOException("Incomplete derived preview copy");
                        out.write(buffer,0,count);total=Math.addExact(total,count);
                        if(total>bytes)throw new IOException("Derived preview extent changed");
                    }
                    if(total!=bytes)throw new IOException("Derived preview extent changed");
                    out.getFD().sync();
                }
                if(partial.length()!=bytes||!digest.equals(checksum(partial)))throw new IOException("Derived preview readback mismatch");
                File destination=new File(bucket,to+".0."+digest+".webp");
                reservePayload(context,targetDir,bytes,null);
                if(!partial.renameTo(destination))throw new IOException("Derived preview atomic commit failed");
                Entry verified=verifyEntry(destination,".webp");
                if(verified==null)return false;
                dropDisplayVariants(context,to);
                rememberName(context,bucket,to,".webp",verified);
                writes.incrementAndGet();encodedBytes.addAndGet(bytes);
                return true;
            }finally{if(partial.exists())partial.delete();}
        };
        return underFileLock(locks[first],new File(directory(context,first),"cache.lock"),
            ()->first==second?action.run():underFileLock(locks[second],new File(directory(context,second),"cache.lock"),action));
    }

    private static <T> T readExisting(Context context,File directory,String key,String alias,Reader<T> reader,long started)throws Exception{
        Entry entry=findOrMigrate(context,directory,key);
        if(entry==null&&alias!=null&&!alias.equals(key))
            entry=aliasEntry(context,directory,key,directory(context,shard(alias)),alias);
        if(entry==null)return null;
        T result=reader.read(entry);
        diskHits.incrementAndGet();
        diskBytesRead.addAndGet(entry.file.length());
        diskHitMs.addAndGet(android.os.SystemClock.elapsedRealtime()-started);
        return result;
    }
    private static <T> T lookup(Context context,String key,String alias,Reader<T> reader)throws Exception{
        int primary=shard(key),other=alias==null?primary:shard(alias);
        int first=Math.min(primary,other),second=Math.max(primary,other);
        // Include shard lock wait in the reported cold-hit latency.
        long started=android.os.SystemClock.elapsedRealtime();
        Locked<T> action=()->readExisting(context,directory(context,primary),key,alias,reader,started);
        // Keep a deterministic lock order across processes during migration.
        return underFileLock(locks[first],new File(directory(context,first),"cache.lock"),
            ()->first==second?action.run():underFileLock(locks[second],new File(directory(context,second),"cache.lock"),action));
    }
    private static <T> T resolve(Context context,String identity,Generator generator,Reader<T> reader,boolean quick)throws Exception{
        String key=key(identity),alias=legacyKey(identity);
        int shard=shard(key);
        File directory=directory(context,shard);
        File shardFile=new File(directory,"cache.lock");
        T cached=lookup(context,key,alias,reader);
        if(cached!=null||generator==null)return cached;

        // Never hold the eviction/read lock while waiting for a provider,
        // a temporary original slot, a decoder permit or another generator.
        String stripe=(quick?"thumbnail-":"source-")+key.charAt(2);
        File generationFile=new File(directory,stripe+".lock");
        ReentrantLock generationLock=generators.computeIfAbsent(generationFile.getAbsolutePath(),
            ignored->new ReentrantLock(true));
        return underFileLock(generationLock,generationFile,()->{
            T raced=lookup(context,key,alias,reader);
            if(raced!=null)return raced;
            // Reclaim only disposable derived representations on low disk.
            // Never strand a warm cache hit behind the write-capacity gate.
            if(directory.getUsableSpace()<freeReserve(directory)+MAX_ENCODED)
                reclaimFreeSpace(context,shard);
            requireCapacity(directory);
            Semaphore admission=quick?thumbnailDecoders:decoders;
            admission.acquire();
            misses.incrementAndGet();
            long started=android.os.SystemClock.elapsedRealtime();
            (quick?quickGenerations:originalGenerations).incrementAndGet();
            try{
                Produced produced=generator.generate();
                if(produced==null||produced.bitmap==null)throw new IOException("No attributable preview");
                Bitmap bitmap=bounded(produced.bitmap);
                try{
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview cancelled");
                    long expires=produced.durable?0:System.currentTimeMillis()+TEMPORARY_MS;
                    return FgPreviewPublication.stageAndCommit(locks[shard],shardFile,
                        ()->stageWebp(directory,key,bitmap,expires),staged->{
                            // Thumbnail and original generation have separate
                            // producer stripes. Reuse an exact durable winner,
                            // but never let a weak temporary winner suppress
                            // a newly verified durable original derivative.
                            Entry winner=find(context,webpDirectory(directory,key),key,".webp");
                            if(winner!=null&&winner.expires==0){
                                T retained=reader.read(winner);
                                if(retained!=null)return retained;
                            }
                            return reader.read(commitWebp(context,directory,staged,null));
                        });
                }finally{bitmap.recycle();}
            }catch(Exception failure){recordPreviewFailure(failure);throw failure;}
            finally{
                generatedMs.addAndGet(android.os.SystemClock.elapsedRealtime()-started);
                admission.release();
            }
        });
    }
    /** Memory-only lookup for a view which has already checked source authorization.
     * Never touches disk, generates pixels or returns an expired entry. */
    public static Bitmap peekMemory(Context context,String identity){
        try{
            Memory hit=memory.get(root(context).getAbsolutePath()+":"+key(identity));
            if(hit!=null&&current(hit.expires)&&!hit.image.isRecycled()){
                memoryHits.incrementAndGet();return hit.access();
            }
        }catch(Exception unavailable){}
        return null;
    }
    public static Bitmap load(Context context,String identity,Generator generator)throws Exception{
        return load(context,identity,generator,false);
    }
    public static Bitmap load(Context context,String identity,Generator generator,boolean quick)throws Exception{
        return loadValidated(context,identity,generator,quick,null);
    }
    // Historical black posters may have a correct checksum. Only discard
    // the positively rejected derived representation, never its original
    // or other valid cache entries.
    public static Bitmap loadValidated(Context context,String identity,Generator generator,boolean quick,
            java.util.function.Predicate<Bitmap> valid)throws Exception{
        String key=key(identity),memoryKey=root(context).getAbsolutePath()+":"+key;
        Memory hit=memory.get(memoryKey);
        if(hit!=null&&current(hit.expires)&&!hit.image.isRecycled()){
            if(valid==null||valid.test(hit.image)){memoryHits.incrementAndGet();return hit.access();}
            synchronized(memory){if(memory.get(memoryKey)==hit)memory.remove(memoryKey);}
        }
        return resolve(context,identity,generator,entry->{
            Bitmap image=BitmapFactory.decodeFile(entry.file.getAbsolutePath());
            if(image==null)throw new IOException("Derived preview could not be decoded");
            if(valid!=null&&!valid.test(image)){
                image.recycle();entry.file.delete();invalidPayload.incrementAndGet();return null;
            }
            memory.put(memoryKey,new Memory(image,entry.expires));
            return image;
        },quick);
    }
    /** Local dimensions alone identify old-policy saturation. Smaller
     * dimensions are not presumed poor: the source itself can be small.
     * The old decoder rounded scaled edges down, hence one-row/column
     * quantisation allowance at the historical 1.8M pixel boundary. */
    private static boolean legacyResolutionBoundary(int w,int h){
        long pixels=(long)w*h;
        return w>0&&h>0&&Math.max(w,h)<=1440&&pixels<=1800000L&&
            (Math.max(w,h)>=1439||pixels>=1800000L-w-h-1L);
    }
    public static boolean legacyResolutionCandidate(Context context,String identity)throws Exception{
        Boolean candidate=resolve(context,identity,null,entry->{
            if(entry.expires!=0)return false;
            BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeFile(entry.file.getAbsolutePath(),bounds);
            return legacyResolutionBoundary(bounds.outWidth,bounds.outHeight);
        },false);
        return Boolean.TRUE.equals(candidate);
    }
    /** Background-only quality migration. A source-limited decode is a
     * successful assessment, not an excuse to retry or replace the prior
     * preview. No foreground or server-thumbnail input enters this path. */
    public static Bitmap improveResolution(Context context,String identity,Generator generator)throws Exception{
        return regenerate(context,identity,generator,true);
    }
    /** Explicit recovery is restricted to this derived identity. Retain the
     * prior preview until the replacement has been generated and reopened. */
    public static Bitmap regenerate(Context context,String identity,Generator generator)throws Exception{
        return regenerate(context,identity,generator,false);
    }
    private static Bitmap regenerate(Context context,String identity,Generator generator,boolean onlyBigger)throws Exception{
        if(generator==null)throw new IllegalArgumentException("Original decoder required");
        String hash=key(identity),memoryKey=root(context).getAbsolutePath()+":"+hash;
        int shard=shard(hash);
        File directory=directory(context,shard);
        File generationFile=new File(directory,"source-"+hash.charAt(2)+".lock");
        ReentrantLock generationLock=generators.computeIfAbsent(generationFile.getAbsolutePath(),
            ignored->new ReentrantLock(true));
        return underFileLock(generationLock,generationFile,()->{
            if(onlyBigger&&!legacyResolutionCandidate(context,identity))return loadCached(context,identity);
            if(directory.getUsableSpace()<freeReserve(directory)+MAX_ENCODED)
                reclaimFreeSpace(context,shard);
            requireCapacity(directory);
            decoders.acquire();
            long started=android.os.SystemClock.elapsedRealtime();
            originalGenerations.incrementAndGet();
            Bitmap bitmap=null;
            try{
                Produced produced=generator.generate();
                if(produced==null||produced.bitmap==null)throw new IOException("No original-derived preview");
                bitmap=bounded(produced.bitmap);
                final Bitmap pixels=bitmap;
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Preview restoration cancelled");
                long expiry=produced.durable?0:System.currentTimeMillis()+TEMPORARY_MS;
                // A source-limited assessment should not even encode a
                // discarded replacement. Recheck again at commit because
                // another exact producer may publish during staging.
                if(onlyBigger||!produced.durable){
                    Bitmap retained=underFileLock(locks[shard],new File(directory,"cache.lock"),()->{
                        Entry prior=findOrMigrate(context,directory,hash);
                        return retainedInstead(prior,pixels,produced.durable,onlyBigger,memoryKey);
                    });
                    if(retained!=null)return retained;
                }
                return FgPreviewPublication.stageAndCommit(locks[shard],new File(directory,"cache.lock"),
                    ()->stageWebp(directory,hash,pixels,expiry),staged->{
                    Entry prior=findOrMigrate(context,directory,hash);
                    Bitmap retained=retainedInstead(prior,pixels,produced.durable,onlyBigger,memoryKey);
                    if(retained!=null)return retained;
                    Entry replacement=commitWebp(context,directory,staged,prior==null?null:prior.file);
                    Bitmap verified=BitmapFactory.decodeFile(replacement.file.getAbsolutePath());
                    if(verified==null){
                        if(prior==null||!prior.file.equals(replacement.file))replacement.file.delete();
                        throw new IOException("Regenerated preview failed reopening");
                    }
                    for(File location:new File[]{webpDirectory(directory,hash),temporaryDirectory(directory),directory}){
                        File[] older=location.listFiles((d,n)->n.startsWith(hash+".")&&
                            (n.endsWith(".webp")||n.endsWith(".preview")));
                        if(older!=null)for(File entry:older)
                            if(!entry.equals(replacement.file))entry.delete();
                    }
                    memory.put(memoryKey,new Memory(verified,replacement.expires));
                    return verified;
                });
            }catch(Exception failure){recordPreviewFailure(failure);throw failure;}
            finally{
                if(bitmap!=null)bitmap.recycle();
                generatedMs.addAndGet(android.os.SystemClock.elapsedRealtime()-started);
                decoders.release();
            }
        });
    }
    /** Exact prior comparison, used once before expensive staging and again
     * at publication. Uncertain or non-improving output cannot retire it. */
    private static Bitmap retainedInstead(Entry prior,Bitmap pixels,boolean durable,boolean onlyBigger,String memoryKey)throws Exception{
        if(onlyBigger&&(prior==null||prior.expires!=0))
            throw new IOException("Current durable preview changed during resolution assessment");
        boolean keep=prior!=null&&prior.expires==0&&!durable;
        if(onlyBigger&&prior!=null&&prior.expires==0){
            int w=prior.width,h=prior.height,nw=pixels.getWidth(),nh=pixels.getHeight();
            if(w<=0||h<=0){
                BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                BitmapFactory.decodeFile(prior.file.getAbsolutePath(),bounds);w=bounds.outWidth;h=bounds.outHeight;
            }
            boolean larger=durable&&w>0&&h>0&&nw>=w&&nh>=h&&
                (long)nw*nh>(long)w*h&&Math.abs((long)nw*h-(long)nh*w)<=(long)nw+nh+w+h;
            keep=!larger;
        }
        if(!keep)return null;
        Bitmap retained=BitmapFactory.decodeFile(prior.file.getAbsolutePath());
        if(retained==null)throw new IOException("Retained durable preview cannot be reopened");
        memory.put(memoryKey,new Memory(retained,0));return retained;
    }
    private static int displayEdge(int requested){return FgPreviewDisplayPolicy.edge(requested,PREVIEW_EDGE);}
    private static String displayMemoryKey(String base,int edge){return edge<=0?base:base+":display:"+edge;}
    private static void dropDisplayVariants(Context context,String key){
        String prefix=root(context).getAbsolutePath()+":"+key+":display:";
        for(String candidate:memory.snapshot().keySet())if(candidate.startsWith(prefix))memory.remove(candidate);
    }
    /** One verified cold disk lookup and decode, not hasVerifiedDurable()
     * followed by a second checksum/bounds read. Temporary thumbnails
     * cannot stand in for an original-derived persistent preview. */
    public static Bitmap loadDurable(Context context,String identity,java.util.function.Predicate<Bitmap> valid)throws Exception{
        return loadDurable(context,identity,valid,0);
    }
    /** Normal grid drawing needs only enough decoded pixels for the cell.
     * A sampled display bitmap is memory-only and independently keyed; it
     * never replaces, downsamples or recompresses the persistent WebP or the
     * full-resolution viewer/crop/certification cache. */
    public static Bitmap loadDurable(Context context,String identity,java.util.function.Predicate<Bitmap> valid,int targetEdge)throws Exception{
        String key=key(identity),base=root(context).getAbsolutePath()+":"+key;
        int edge=displayEdge(targetEdge);
        if(edge>=PREVIEW_EDGE)edge=0;
        String memoryKey=displayMemoryKey(base,edge);
        Memory hit=memory.get(base);
        if((hit==null||hit.expires!=0||hit.image.isRecycled())&&edge>0)hit=memory.get(memoryKey);
        if(hit!=null&&hit.expires==0&&!hit.image.isRecycled()){
            if(valid==null||valid.test(hit.image)){memoryHits.incrementAndGet();return hit.access();}
            synchronized(memory){
                if(memory.get(base)==hit)memory.remove(base);
                if(memory.get(memoryKey)==hit)memory.remove(memoryKey);
            }
        }
        final int requested=edge;
        return lookup(context,key,legacyKey(identity),entry->{
            if(entry.expires!=0)return null;
            BitmapFactory.Options options=new BitmapFactory.Options();
            if(requested>0){
                int width=entry.width,height=entry.height;
                if(width<=0||height<=0){
                    BitmapFactory.Options bounds=new BitmapFactory.Options();bounds.inJustDecodeBounds=true;
                    BitmapFactory.decodeFile(entry.file.getAbsolutePath(),bounds);
                    width=bounds.outWidth;height=bounds.outHeight;
                }
                options.inSampleSize=FgPreviewDisplayPolicy.sample(width,height,requested);
            }
            Bitmap image=BitmapFactory.decodeFile(entry.file.getAbsolutePath(),options);
            if(image==null)throw new IOException("Durable preview could not be decoded");
            String decodedKey=options.inSampleSize>1?memoryKey:base;
            if(valid!=null&&!valid.test(image)){
                image.recycle();
                // A tiny sampled frame is not authority to delete the
                // persistent original-quality derivative. Check its actual
                // full-resolution pixels before marking it invalid.
                if(options.inSampleSize>1){
                    image=BitmapFactory.decodeFile(entry.file.getAbsolutePath());
                    if(image!=null&&valid.test(image))decodedKey=base;
                    else{
                        if(image!=null)image.recycle();
                        entry.file.delete();invalidPayload.incrementAndGet();return null;
                    }
                }else{entry.file.delete();invalidPayload.incrementAndGet();return null;}
            }
            memory.put(decodedKey,new Memory(image,0));
            return image;
        });
    }
    /** Memory-only proof for a retained-source display. */
    public static Bitmap peekDurableMemory(Context context,String identity){
        return peekDurableMemory(context,identity,0);
    }
    public static Bitmap peekDurableMemory(Context context,String identity,int targetEdge){
        try{
            String base=root(context).getAbsolutePath()+":"+key(identity);
            Memory hit=memory.get(base);
            if((hit==null||hit.expires!=0||hit.image.isRecycled())&&targetEdge>0)
                hit=memory.get(displayMemoryKey(base,displayEdge(targetEdge)));
            if(hit!=null&&hit.expires==0&&!hit.image.isRecycled()){
                memoryHits.incrementAndGet();return hit.access();
            }
        }catch(Exception unavailable){}
        return null;
    }
    /** Disk or decoded memory only. Returns null on a miss without scheduling source work. */
    public static Bitmap loadCached(Context context,String identity)throws Exception{
        return load(context,identity,null,false);
    }
    public static InputStream open(Context context,String identity,Generator generator)throws Exception{
        return open(context,identity,generator,false);
    }
    public static InputStream open(Context context,String identity,Generator generator,boolean quick)throws Exception{
        return openValidated(context,identity,generator,quick,null);
    }
    public static InputStream openValidated(Context context,String identity,Generator generator,boolean quick,
            java.util.function.Predicate<Bitmap> valid)throws Exception{
        return resolve(context,identity,generator,entry->{
            if(valid!=null){
                Bitmap image=BitmapFactory.decodeFile(entry.file.getAbsolutePath());
                if(image==null)throw new IOException("Derived preview could not be decoded");
                boolean accepted;
                try{accepted=valid.test(image);}finally{image.recycle();}
                if(!accepted){entry.file.delete();invalidPayload.incrementAndGet();return null;}
            }
            return new FileInputStream(entry.file);
        },quick);
    }
    public static InputStream openCached(Context context,String identity)throws Exception{
        return open(context,identity,null,false);
    }

    /** Persist only upgrade scheduling evidence, never URLs, error strings
     * or credentials. A failed original read must not be repeated on every
     * restart merely because a usable server thumbnail is smaller than HD. */
    private static File upgradeFile(File dir,String key){return new File(webpDirectory(dir,key),key+".upgrade");}
    private static long[] readUpgrade(File file){
        if(!file.isFile())return new long[]{0L,0L};
        try(DataInputStream input=new DataInputStream(new FileInputStream(file))){
            if(input.readInt()!=1)return new long[]{0L,0L};
            long time=input.readLong();int attempts=input.readInt();
            return attempts>=1&&attempts<=20&&time>0?new long[]{time,attempts}:new long[]{0L,0L};
        }catch(IOException invalid){return new long[]{0L,0L};}
    }
    public static long upgradeRetryAt(Context context,String identity)throws Exception{
        String key=key(identity);int shard=shard(key);File dir=directory(context,shard);
        return underFileLock(locks[shard],new File(dir,"cache.lock"),
            ()->readUpgrade(upgradeFile(dir,key))[0]);
    }
    public static void recordUpgradeFailure(Context context,String identity,long providerRetryAt)throws Exception{
        String key=key(identity);int shard=shard(key);File dir=directory(context,shard);
        underFileLock(locks[shard],new File(dir,"cache.lock"),()->{
            File target=upgradeFile(dir,key),bucket=target.getParentFile();
            if(!bucket.isDirectory()&&!bucket.mkdirs()&&!bucket.isDirectory())return null;
            long[] previous=readUpgrade(target);
            int attempts=(int)Math.min(20,previous[1]+1);
            long delay=Math.min(24L*60*60*1000L,5L*60*1000L*(1L<<Math.min(8,attempts-1)));
            long retryAt=Math.max(System.currentTimeMillis()+delay,providerRetryAt);
            File stage=File.createTempFile(key+".",".retry-part",bucket);
            try{
                try(FileOutputStream file=new FileOutputStream(stage);
                    DataOutputStream out=new DataOutputStream(file)){
                    out.writeInt(1);out.writeLong(retryAt);out.writeInt(attempts);
                    out.flush();file.getFD().sync();
                }
                if(!stage.renameTo(target))throw new IOException("Cannot retain preview upgrade checkpoint");
            }finally{stage.delete();}
            return null;
        });
    }
    public static void clearUpgradeFailure(Context context,String identity)throws Exception{
        String key=key(identity);int shard=shard(key);File dir=directory(context,shard);
        underFileLock(locks[shard],new File(dir,"cache.lock"),()->{
            File file=upgradeFile(dir,key);
            if(file.exists()&&!file.delete())throw new IOException("Cannot clear preview upgrade checkpoint");
            return null;
        });
    }
    /** A durable entry is accepted only after the actual retained payload
     * has passed the existing checksum/dimension check. No decode of the
     * original and no network request takes place here. */
    public static boolean hasVerifiedDurable(Context context,String identity)throws Exception{
        Boolean found=resolve(context,identity,null,entry->entry.expires==0,false);
        return Boolean.TRUE.equals(found);
    }
    /** Existence hint only: load/open still verify the checksum under lock. */
    public static boolean hasCached(Context context,String identity){
        try{
            String key=key(identity);String memoryKey=root(context).getAbsolutePath()+":"+key;
            Memory m=memory.get(memoryKey);
            if(m!=null&&current(m.expires)&&!m.image.isRecycled())return true;
            for(String candidate:new String[]{key,legacyKey(identity)}){
                if(candidate==null)continue;
                File directory=directory(context,shard(candidate));
                for(File location:new File[]{webpDirectory(directory,candidate),temporaryDirectory(directory),directory}){
                    String extension=location.equals(directory)?".preview":".webp";
                    String remembered=indexedName(context,candidate,lane(location,extension));
                    File direct=indexedFile(location,candidate,extension,remembered);
                    if(direct!=null){
                        String[] parts=direct.getName().split("\\.");
                        if(current(Long.parseLong(parts[1]))&&direct.length()>=32&&direct.length()<=MAX_ENCODED)return true;
                    }
                    File[] files=location.listFiles((dir,name)->name.startsWith(candidate+".")&&(name.endsWith(".webp")||name.endsWith(".preview")));
                    if(files==null)continue;
                    for(File file:files){String[] parts=file.getName().split("\\.");
                        if(parts.length==4&&current(Long.parseLong(parts[1]))&&file.length()>=32&&file.length()<=MAX_ENCODED)return true;}
                }
            }
        }catch(Exception unavailable){}
        return false;
    }
    /** Drop decoded pixels, not disk entries. Used by memory-pressure handling
     * and acceptance tests to exercise restart-equivalent cold memory reads. */
    public static void clearMemory(){memory.evictAll();}
    public static org.json.JSONObject statistics(){
        org.json.JSONObject result=new org.json.JSONObject();
        try{result.put("counter_scope","process_lifetime").put("pid",android.os.Process.myPid())
            .put("disk_payload_bytes_read",diskBytesRead.get()).put("disk_hit_elapsed_ms",diskHitMs.get())
            .put("generation_elapsed_ms",generatedMs.get())
            .put("memory_hits",memoryHits.get()).put("disk_hits",diskHits.get())
            .put("misses",misses.get()).put("writes",writes.get()).put("corrupt",corrupt.get())
            .put("encoded_bytes_written",encodedBytes.get()).put("evictions",evictions.get())
            .put("decoded_memory_bytes",memory.size())
            .put("quick_generations",quickGenerations.get()).put("original_generations",originalGenerations.get())
            .put("rate_limited",rateLimited.get()).put("invalid_image_payload",invalidPayload.get())
            .put("generation_unavailable",unavailable.get()).put("generation_cancelled",cancelled.get())
            .put("encode_failed",encodeFailure.get()).put("storage_pressure",storagePressure.get())
            .put("legacy_migrations",migrations.get());}
        catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}
        return result;
    }
}
