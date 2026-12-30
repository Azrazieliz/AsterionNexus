package com.openlocal.office.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.BitmapFactory;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.EOFException;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Private, account-scoped previews generated from authenticated ORIGINAL TeraBox
 * file bytes. Original bytes exist only in bounded, locked temporary decode slots.
 * Only a visible thumbnail triggers a bounded read. GIFs are handled separately
 * as image/gif streams so Android WebView can display their animation.
 */
public final class FgRounderOriginalPreviews {
    /** No acceptable frame is distinct from transport failure. */
    public static final class NoPoster extends IOException {
        NoPoster(){super("No usable media preview");}
    }
    private static final int MAX_ENCODED_BYTES=16*1024*1024;
    public static final long MAX_ORIGINAL_PREVIEW_BYTES=64L*1024*1024;
    private static final long CACHE_LIFETIME_MS=24L*60*60*1000;
    private static final Semaphore DECODERS=new Semaphore(2,true);
    private static final AtomicInteger WRITES=new AtomicInteger();
    private final Context context;
    private final FgTeraboxClient cloud;

    public FgRounderOriginalPreviews(Context context,FgTeraboxClient cloud){
        this.context=context.getApplicationContext();
        this.cloud=cloud;
    }

    /** A slot stays locked until its viewer and all native tile reads have finished. */
    public static final class OriginalSourceLease implements java.io.Closeable{
        private final File file;
        private final FileLock lock;
        private final java.io.RandomAccessFile owner;
        private boolean closed;
        private OriginalSourceLease(File file,FileLock lock,java.io.RandomAccessFile owner){
            this.file=file;this.lock=lock;this.owner=owner;
        }
        public synchronized ImageDecoder.Source source()throws IOException{
            if(closed)throw new IOException("Original source is closed");
            return ImageDecoder.createSource(file);
        }
        /** Exact private source while the existing lease owns its slot. */
        public synchronized android.os.ParcelFileDescriptor readDescriptor()throws IOException{
            if(closed)throw new IOException("Original source is closed");
            return android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public synchronized void close()throws IOException{
            if(closed)return;
            closed=true;
            boolean removed=!file.exists()||file.delete();
            try{lock.release();}finally{owner.close();}
            if(!removed)android.util.Log.w("NexusPreview","Original staging cleanup pending: "+file.getName());
        }
    }

    /** Two cross-process slots bound concurrent temporary source leases.
     * Unknown-length input obeys a small staging budget; a positively selected
     * source or member uses its exact extent and actual free-space reserve. */
    public static OriginalSourceLease stageOriginal(Context context,InputStream input,long expectedSize)throws IOException{
        return stage(context,input,expectedSize,MAX_ORIGINAL_PREVIEW_BYTES);
    }
    /** A known exact original or selected member extent may use available
     * private storage rather than the unknown-input preview budget. */
    public static OriginalSourceLease stageSelectedOriginal(Context context,InputStream input,long expectedSize)throws IOException{
        if(expectedSize<=0)throw new IOException("Original extent unavailable");
        return stage(context,input,expectedSize,expectedSize);
    }
    private static OriginalSourceLease stage(Context context,InputStream input,long expectedSize,long maximum)throws IOException{
        if(expectedSize>maximum)throw new IOException("Original exceeds temporary preview budget");
        File directory=new File(context.getCacheDir(),"nexus-preview-source-v1");
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Original staging unavailable");
        long deadline=android.os.SystemClock.elapsedRealtime()+12000L;
        while(true){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
            for(int slot=0;slot<2;slot++){
                java.io.RandomAccessFile owner=new java.io.RandomAccessFile(new File(directory,"slot-"+slot+".lock"),"rw");
                FileLock lock=null;File staged=null;boolean transferred=false;
                try{
                    try{lock=owner.getChannel().tryLock();}catch(OverlappingFileLockException busy){continue;}
                    if(lock==null)continue;
                    staged=new File(directory,"slot-"+slot+".part");
                    if(staged.exists()&&!staged.delete())throw new IOException("Previous original staging cleanup failed");
                    long reserve=FgDerivedPreviewRetention.freeReserve(directory.getTotalSpace());
                    if(expectedSize>0&&expectedSize>Math.max(0L,directory.getUsableSpace()-reserve))
                        throw new FgDerivedPreviewCache.StoragePressure();
                    byte[] buffer=new byte[64*1024];
                    long received=0;
                    try(FileOutputStream output=new FileOutputStream(staged)){
                        while(true){
                            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
                            int n=input.read(buffer,0,(int)Math.min(buffer.length,Math.min(maximum-received,buffer.length)+1));
                            if(n<0)break;
                            if(n==0)continue;
                            if(n>maximum-received||expectedSize>=0&&n>expectedSize-received)
                                throw new IOException("Original temporary byte budget or length exceeded");
                            if(directory.getUsableSpace()<reserve+n)throw new FgDerivedPreviewCache.StoragePressure();
                            output.write(buffer,0,n);received+=n;
                        }
                    }
                    if(received==0||expectedSize>=0&&received!=expectedSize)
                        throw new IOException("Incomplete original source");
                    OriginalSourceLease lease=new OriginalSourceLease(staged,lock,owner);
                    transferred=true;
                    return lease;
                }finally{
                    if(!transferred){
                        if(staged!=null&&staged.exists()&&!staged.delete())
                            android.util.Log.w("NexusPreview","Original staging cleanup pending for slot "+slot);
                        try{if(lock!=null)lock.release();}finally{owner.close();}
                    }
                }
            }
            if(android.os.SystemClock.elapsedRealtime()>=deadline)throw new IOException("Original decoder busy; close another viewer and retry");
            try{Thread.sleep(25L);}catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new java.io.InterruptedIOException();}
        }
    }
    public static Bitmap decodeOriginalPreview(Context context,InputStream input,long expectedSize)throws IOException{
        try(OriginalSourceLease lease=expectedSize>0?stageSelectedOriginal(context,input,expectedSize):stageOriginal(context,input,expectedSize)){
            return decodePreviewSource(lease.source());
        }
    }
    /** Shared bounded decoder for original-derived, server and reader previews.
     * Exact target sizing avoids power-of-two under-resolution and RGB565 banding. */
    public static Bitmap decodePreview(InputStream input)throws IOException{
        ByteArrayOutputStream output=new ByteArrayOutputStream(64*1024);
        byte[] block=new byte[32*1024];
        int remaining=MAX_ENCODED_BYTES,n;
        while(remaining>0&&(n=input.read(block,0,Math.min(block.length,remaining)))!=-1){
            if(Thread.currentThread().isInterrupted())throw new java.io.InterruptedIOException();
            if(n==0)throw new IOException("Incomplete zero-length preview read");
            output.write(block,0,n);
            remaining-=n;
        }
        if(remaining==0&&input.read()!=-1)throw new IOException("Preview exceeds encoded byte budget");
        return decodeBounded(output.toByteArray());
    }
    private static Bitmap decodeBounded(byte[] encoded)throws IOException{
        if(encoded.length==0)throw new IOException("Empty preview");
        return decodePreviewSource(ImageDecoder.createSource(ByteBuffer.wrap(encoded)));
    }
    public static Bitmap decodePreviewSource(ImageDecoder.Source inputSource)throws IOException{
        return ImageDecoder.decodeBitmap(inputSource,
            (decoder,info,source)->{
                int width=info.getSize().getWidth(),height=info.getSize().getHeight();
                if(width<1||height<1)
                    throw new IllegalArgumentException("Invalid preview dimensions");
                double ratio=FgDerivedPreviewCache.previewScale(width,height);
                if(ratio<1.0)decoder.setTargetSize(Math.max(1,(int)Math.floor(width*ratio)),
                    Math.max(1,(int)Math.floor(height*ratio)));
                decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                decoder.setOnPartialImageListener(error->false);
            });
    }
    /** Exact source-derived preview; never substitute an unrelated thumbnail. */
    public InputStream openStill(String path)throws Exception{return openStill(path,-1L,0L);}
    public InputStream openStill(String path,long size,long modified)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(path==null||!path.startsWith("/")||!FgTeraboxClient.image(path)||path.toLowerCase(Locale.ROOT).endsWith(".gif"))
            throw new IOException("Not a still image");
        FgTeraboxSearchIndex.PreviewMetadata retained=FgTeraboxSearchIndex.cachedPreviewMetadata(context,cloud,path,size);
        boolean compatible=retained!=null&&(modified<=0||FgCloudRevision.canonicalMillis(modified)==retained.modified);
        long extent=size>=0?size:compatible?retained.size:-1;
        long revision=modified>0?modified:compatible?retained.modified:0;
        String objectId=compatible?retained.objectId:"";
        String identity=stillIdentity(scope,path,objectId,extent,revision);
        InputStream result=FgDerivedPreviewCache.open(context,identity,
            ()->produceOriginal(scope,path,objectId,extent,revision,false));
        try{cloud.requireScope(scope);return result;}catch(Exception changed){result.close();throw changed;}
    }
    /** Decode a revision-selected still/card from one seekable source.
     * A positively identified card has an actual PNG cover before the rig
     * payload. Stage only that exact PNG extent, never the entire character
     * package. Ordinary stills retain the native ranged decoder. */
    public static Bitmap decodeSelectedPreview(Context context,android.net.Uri uri,String name,long expectedSize)throws IOException{
        if(expectedSize<=0)throw new IOException("Selected image extent unavailable");
        // Ordinary seekable images must not incur even a card-probe range
        // on every first preview. Native decoding may already accept the
        // PNG cover of a card without reading its appended payload.
        android.os.ParcelFileDescriptor fd=context.getContentResolver().openFileDescriptor(uri,"r");
        if(fd==null)throw new IOException("Selected image unavailable");
        try(android.os.ParcelFileDescriptor.AutoCloseInputStream input=new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)){
            long actual=fd.getStatSize();
            if(actual>=0&&actual!=expectedSize)throw new IOException("Selected image extent changed");
            // Nonseekable sources use one exact extent-checked temporary
            // spool, rather than repeated failed seekable decoder opens.
            if(actual<0)return decodeOriginalPreview(context,input,expectedSize);
            try{return decodePreviewSource(ImageDecoder.createSource(context.getContentResolver(),uri));}
            catch(ImageDecoder.DecodeException failed){
                if(failed.getError()!=ImageDecoder.DecodeException.SOURCE_MALFORMED_DATA||
                    !name.toLowerCase(Locale.ROOT).endsWith(".png"))throw failed;
                // A decoder rejection is not a transport retry or permission
                // to fetch the whole card. Only its authenticated PNG boundary
                // may be decoded from a smaller temporary source.
                FileChannel channel=input.getChannel();
                KoikatsuCards.Evidence identified;
                try{identified=KoikatsuCards.inspect(expectedSize,(offset,count)->{
                    ByteBuffer bytes=ByteBuffer.allocate(count);
                    while(bytes.hasRemaining()){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("PNG inspection cancelled");
                        int n=channel.read(bytes,offset+bytes.position());
                        if(n<=0)throw new EOFException("Incomplete selected PNG range");
                    }
                    return bytes.array();
                });}catch(KoikatsuCards.UnresolvedTrailer unknown){throw failed;}
                final KoikatsuCards.Evidence card=identified;
                if(card==null)throw failed;
                channel.position(0);
                try(InputStream prefix=new InputStream(){
                    private long position;
                    @Override public int read(byte[] b,int off,int count)throws IOException{
                        if(count==0)return 0;
                        if(position>=card.pngBytes)return -1;
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Card preview cancelled");
                        int n=input.read(b,off,(int)Math.min(count,card.pngBytes-position));
                        if(n<=0)throw new EOFException("Incomplete card PNG prefix");
                        position+=n;return n;
                    }
                    @Override public int read()throws IOException{
                        byte[] one=new byte[1];return read(one,0,1)<0?-1:one[0]&255;
                    }
                }){
                    return decodeOriginalPreview(context,prefix,card.pngBytes);
                }
            }
        }
    }
    private Bitmap original(String path,long size,FgCloudRevision.Selection selected)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(size>0&&selected!=null){
            // The exact descriptor already provides bounded original range
            // windows. Do not redownload the whole original after a failed
            // decoder, transport, auth, or revision check. The durable
            // preview job will keep the source pending for retry.
            Bitmap result=decodeSelectedPreview(context,
                FgTeraboxDocumentsProvider.uriForAccountSelection(scope,selected),path,size);
            try{cloud.requireScope(scope);return result;}catch(Exception changed){result.recycle();throw changed;}
        }
        try(InputStream source=cloud.openVerificationStream(path,size,selected)){
            Bitmap result=decodeOriginalPreview(context,source,size);
            try{cloud.requireScope(scope);return result;}catch(Exception changed){result.recycle();throw changed;}
        }
    }
    private FgDerivedPreviewCache.Produced produceOriginal(String scope,String path,String objectId,
            long size,long modified,boolean video)throws Exception{
        return produceOriginal(scope,path,objectId,size,modified,video,null);
    }
    private FgDerivedPreviewCache.Produced produceOriginal(String scope,String path,String objectId,
            long size,long modified,boolean video,String md5)throws Exception{
        FgCloudPreviewRevision pin=FgCloudPreviewRevision.observe(cloud,scope,path,objectId,size,modified,md5);
        FgCloudRevision.Selection selected=pin.selection();
        long[] duration={-1L};
        Bitmap bitmap=video?FgRounderVideoPreviews.cloudFrame(cloud,path,pin.observedSize(),selected,ms->duration[0]=ms):
            original(path,pin.observedSize(),selected);
        if(bitmap==null)throw new IOException("No original-derived preview");
        try{
            pin.verify(cloud);
            if(video&&pin.durable())FgVideoTiming.remember(FgVideoTiming.cloudKey(scope,selected),duration[0]);
            return new FgDerivedPreviewCache.Produced(bitmap,pin.durable());
        }catch(Exception changed){bitmap.recycle();throw changed;}
    }

    static boolean deferRejectedThumbnail(boolean versioned,Exception failure){
        return versioned&&(failure instanceof FgProviderThumbnailStore.Rejected||
            failure instanceof android.graphics.ImageDecoder.DecodeException);
    }

    private FgDerivedPreviewCache.Produced produce(String path,long size,long modified,String objectId,
            String parent,int page,boolean allowOriginal,Bitmap retainedQuick)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        boolean still=FgTeraboxClient.image(path)&&!path.toLowerCase(Locale.ROOT).endsWith(".gif");
        boolean video=FgRounderVideoPreviews.isVideo(path);
        String revision=modified>0&&size>=0?
            FgDerivedPreviewCache.identity("0".equals(objectId)?"":objectId,Long.toString(size),
                Long.toString(FgCloudRevision.canonicalMillis(modified))):"";
        // A visible upgrade must reuse the attributable already cached
        // server preview, not fetch it again. Own any bitmap we may recycle.
        Bitmap quick=retainedQuick==null||retainedQuick.isRecycled()?null:
            retainedQuick.copy(Bitmap.Config.ARGB_8888,false);
        boolean versioned=modified>0&&size>=0;
        String upgradeIdentity=previewIdentity(scope,path,objectId,size,modified,true);
        long retryAt=0L;
        Exception previewFailure=null;
        try{
            String serverIdentity=previewIdentity(scope,path,objectId,size,modified,false);
            // Rejecting a malformed payload is revision-scoped. The native
            // original lane must not wait for repeated bad provider posters.
            for(int attempt=0;quick==null&&attempt<1&&!upgradeDeferred(serverIdentity);attempt++){
                try(InputStream thumbnail=cloud.openVersionedThumbnail(path,parent,page,revision)){
                    quick=decodePreview(thumbnail);
                    if(video&&!FgRounderVideoPreviews.usableFrame(quick)){
                        quick.recycle();quick=null;
                        cloud.invalidateVersionedThumbnail(path,revision);
                        if(versioned)recordUpgrade(serverIdentity,0);
                        // Do not download the same unusable server poster
                        // twice. A bounded original frame is the fallback.
                    }
                    break;
                }catch(InterruptedIOException interrupted){throw interrupted;}
                catch(FgProviderRateGate.RateLimitedException throttle){throw throttle;}
                catch(Exception unavailable){
                    cloud.requireScope(scope);
                    // The raw store can reject a response before decodePreview.
                    // Defer this exact server poster only, not the native source.
                    if(deferRejectedThumbnail(versioned,unavailable))recordUpgrade(serverIdentity,0);
                    if(unavailable instanceof android.graphics.ImageDecoder.DecodeException)
                        cloud.invalidateVersionedThumbnail(path,revision);
                    previewFailure=unavailable;
                    FgDerivedPreviewCache.recordPreviewFailure(unavailable);
                    break;
                }
            }
            if(quick!=null&&Math.max(quick.getWidth(),quick.getHeight())>=1080){
                if(allowOriginal&&versioned)clearUpgrade(upgradeIdentity);
                Bitmap result=quick;quick=null;
                return new FgDerivedPreviewCache.Produced(result,modified>0&&size>=0);
            }
            if(allowOriginal&&(still||video)){
                try{
                    FgDerivedPreviewCache.Produced result=produceOriginal(scope,path,objectId,size,modified,video);
                    if(result.durable)clearUpgrade(upgradeIdentity);
                    return result;
                }catch(InterruptedIOException interrupted){throw interrupted;}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw interrupted;}
                catch(FgProviderRateGate.RateLimitedException throttle){
                    retryAt=throttle.retryAtMs;
                    if(quick==null){
                        if(versioned)recordUpgrade(upgradeIdentity,retryAt);
                        throw throttle;
                    }
                }
                catch(Exception unavailable){
                    cloud.requireScope(scope);previewFailure=unavailable;
                    FgDerivedPreviewCache.recordPreviewFailure(unavailable);
                }
                if(versioned)recordUpgrade(upgradeIdentity,retryAt);
            }
            if(quick==null){
                if(previewFailure!=null)throw new IOException("Media preview failed",previewFailure);
                throw new NoPoster();
            }
            Bitmap result=quick;quick=null;
            // Small server previews are temporary degraded results, not HD.
            return new FgDerivedPreviewCache.Produced(result,!allowOriginal&&modified>0&&size>=0);
        }finally{if(quick!=null)quick.recycle();}
    }
    private String previewIdentity(String scope,String path,String objectId,long size,long modified,boolean allowOriginal){
        return FgDerivedPreviewCache.cloudIdentity(scope,path,objectId,size,modified,allowOriginal?"visible":"server-only");
    }
    private void recordUpgrade(String identity,long retryAt){
        try{FgDerivedPreviewCache.recordUpgradeFailure(context,identity,retryAt);}
        catch(Exception unavailable){android.util.Log.d("NexusPreview","Upgrade checkpoint unavailable");}
    }
    private void clearUpgrade(String identity){
        try{FgDerivedPreviewCache.clearUpgradeFailure(context,identity);}
        catch(Exception unavailable){android.util.Log.d("NexusPreview","Upgrade checkpoint cleanup deferred");}
    }
    private boolean upgradeDeferred(String identity){
        try{return FgDerivedPreviewCache.upgradeRetryAt(context,identity)>System.currentTimeMillis();}
        catch(Exception unavailable){return false;}
    }
    private static boolean hd(Bitmap image){return image!=null&&Math.max(image.getWidth(),image.getHeight())>=1080;}

    private String stillIdentity(String scope,String path,String objectId,long size,long modified){
        return FgDerivedPreviewCache.cloudIdentity(scope,path,objectId,size,modified,"original-still");
    }
    /** The source-derived lane is deliberately distinct from a publisher
     * preview, even if the publisher image is large enough to look like HD.
     * A known filtered/placeholder preview is never accepted as source pixels. */
    private Bitmap loadStillPreview(String scope,String path,long size,long modified,String objectId,
            String parent,int page,boolean allowOriginal)throws Exception{
        String own=stillIdentity(scope,path,objectId,size,modified);
        Bitmap retained=FgDerivedPreviewCache.loadCached(context,own);
        if(retained!=null){cloud.requireScope(scope);return retained;}
        boolean affected=FgTeraboxSearchIndex.cachedPreviewAffected(context,cloud,path);
        if(allowOriginal&&!upgradeDeferred(own)){
            try{
                Bitmap result=FgDerivedPreviewCache.load(context,own,
                    ()->produceOriginal(scope,path,objectId,size,modified,false));
                if(result!=null){clearUpgrade(own);cloud.requireScope(scope);return result;}
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw interrupted;}
            catch(FgProviderRateGate.RateLimitedException throttle){
                recordUpgrade(own,throttle.retryAtMs);
                if(affected)throw throttle;
            }catch(Exception unavailable){
                cloud.requireScope(scope);FgDerivedPreviewCache.recordPreviewFailure(unavailable);
                recordUpgrade(own,0);
                if(affected)throw unavailable;
            }
        }
        if(affected)throw new IOException("Provider preview unavailable; original-derived preview pending");
        String quick=previewIdentity(scope,path,objectId,size,modified,false);
        Bitmap result=FgDerivedPreviewCache.load(context,quick,
            ()->produce(path,size,modified,objectId,parent,page,false,null),true);
        if(result==null)throw new IOException("No usable preview");
        cloud.requireScope(scope);return result;
    }

    /** Explicit native recovery: never consult a provider thumbnail and never
     * accept a path-only target. Existing content/account permissions apply. */
    public Bitmap restoreOriginalPreview(String path,long size,long modified,String objectId)throws Exception{
        return restoreOriginalPreview(path,size,modified,objectId,null);
    }
    public Bitmap restoreOriginalPreview(String path,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(size<0||modified<=0||objectId==null||!objectId.matches("[1-9][0-9]*"))
            throw new IOException("An exact cloud file revision is required for restoration");
        boolean video=FgRounderVideoPreviews.isVideo(path);
        if(!video&&!FgTeraboxClient.image(path))throw new IOException("No native image/video preview decoder for this format");
        // Replace the same durable checksum-qualified preview read by
        // Gallery and background preparation, not a shadow clock key.
        String identity=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,
            video?"visible":"original-still",md5);
        Bitmap result=FgDerivedPreviewCache.regenerate(context,identity,
            ()->produceOriginal(scope,path,objectId,size,modified,video,md5));
        clearUpgrade(identity);
        if(md5!=null)clearUpgrade(FgDerivedPreviewCache.cloudIdentity(scope,path,objectId,size,modified,video?"visible":"original-still"));
        cloud.requireScope(scope);
        return result;
    }

    /** One exact admitted background assessment of a previously saturated
     * original-derived preview. Both video and still-image decodes use the
     * same current source revision and true original pixels as preparation. */
    public Bitmap improvePreparedResolution(String path,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(md5==null||!md5.matches("[a-f0-9]{32}")||size<=0||modified<=0||
            objectId==null||!objectId.matches("[1-9][0-9]*"))
            throw new IOException("Exact checksum-qualified preview required");
        boolean video=FgRounderVideoPreviews.isVideo(path);
        if(!video&&!FgTeraboxClient.image(path))throw new IOException("No admitted resolution assessment");
        String identity=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,
            video?"visible":"original-still",md5);
        Bitmap result=FgDerivedPreviewCache.improveResolution(context,identity,
            ()->produceOriginal(scope,path,objectId,size,modified,video,md5));
        cloud.requireScope(scope);
        return result;
    }

    /** Background-only preparation uses actual original pixels and an
     * exact checksum-qualified revision. Provider thumbnails never enter
     * the stable prepared namespace. */
    public Bitmap prepareOriginalPreview(String path,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        boolean video=FgRounderVideoPreviews.isVideo(path);
        String kind=video?"visible":"original-still";
        String identity=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,kind,md5);
        Bitmap result=FgDerivedPreviewCache.loadValidated(context,identity,
            ()->produceOriginal(scope,path,objectId,size,modified,video,md5),false,
            video?FgRounderVideoPreviews::usableFrame:null);
        if(result==null)throw new NoPoster();
        cloud.requireScope(scope);return result;
    }

    /** Audio without embedded artwork is a valid observation, not an
     * invitation to redownload the recording forever or invent cover art. */
    private static final class NoEmbeddedArtwork extends IOException{}
    public Bitmap prepareAudioArtwork(String path,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        String identity=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,"audio-cover",md5);
        try{
            Bitmap result=FgDerivedPreviewCache.load(context,identity,()->{
                FgCloudPreviewRevision pin=FgCloudPreviewRevision.observe(cloud,scope,path,objectId,size,modified,md5);
                Bitmap image=FgRounderVideoPreviews.cloudEmbeddedArt(cloud,path,pin.observedSize(),pin.selection());
                try{
                    pin.verify(cloud);
                    if(image==null)throw new NoEmbeddedArtwork();
                    return new FgDerivedPreviewCache.Produced(image,pin.durable());
                }catch(Exception changed){if(image!=null)image.recycle();throw changed;}
            });
            cloud.requireScope(scope);return result;
        }catch(NoEmbeddedArtwork absent){return null;}
    }
    /** Distinct persistent signal representation, never a fabricated cover.
     * Only positive structural absence and actual exact decoded samples can
     * produce it. Unsupported containers remain unresolved in preparation. */
    public Bitmap prepareAudioSignal(String path,long size,long modified,String objectId,String md5)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(md5==null||!md5.matches("[0-9a-f]{32}"))throw new IOException("Audio signal content checksum unavailable");
        String identity=FgDerivedPreviewCache.cloudPreparedIdentity(scope,path,objectId,size,modified,FgAudioSignalPreview.KIND,md5);
        try{
            Bitmap result=FgDerivedPreviewCache.load(context,identity,()->{
                FgCloudPreviewRevision pin=FgCloudPreviewRevision.observe(cloud,scope,path,objectId,size,modified,md5);
                Bitmap image=FgRounderVideoPreviews.cloudAudioSignal(context,cloud,pin.selection());
                try{
                    pin.verify(cloud);
                    if(image==null)throw new NoEmbeddedArtwork();
                    return new FgDerivedPreviewCache.Produced(image,pin.durable());
                }catch(Exception changed){if(image!=null)image.recycle();throw changed;}
            });
            cloud.requireScope(scope);
            // Retain the completed or partial structural boundary until
            // the actual separately verified WebP has committed. Cleanup
            // of this tiny derived record cannot revoke successful pixels.
            if(result!=null&&FgDerivedPreviewCache.hasVerifiedDurable(context,identity)){
                try{new FgOggPreviewCheckpoint(context.getNoBackupFilesDir(),scope,path,Long.parseLong(objectId),
                    size,FgCloudRevision.canonicalMillis(modified),md5).forget();}
                catch(IOException|NumberFormatException ignored){}
                try{new FgMp3PreviewCheckpoint(context.getNoBackupFilesDir(),scope,path,Long.parseLong(objectId),
                    size,FgCloudRevision.canonicalMillis(modified),md5).forget();}
                catch(IOException|NumberFormatException ignored){}
            }
            return result;
        }catch(NoEmbeddedArtwork unresolved){return null;}
    }
    public Bitmap loadPreview(String path,long size,long modified,String objectId,String parent,int page,boolean allowOriginal)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(FgTeraboxClient.image(path))
            return loadStillPreview(scope,path,size,modified,objectId,parent,page,allowOriginal);
        String fullIdentity=previewIdentity(scope,path,objectId,size,modified,true);
        String quickIdentity=previewIdentity(scope,path,objectId,size,modified,false);
        // Prefer a previously committed original-quality representation on
        // either lane, even when the device is offline or storage is low.
        java.util.function.Predicate<Bitmap> valid=FgRounderVideoPreviews.isVideo(path)?
            FgRounderVideoPreviews::usableFrame:null;
        Bitmap result=FgDerivedPreviewCache.loadValidated(context,fullIdentity,null,false,valid);
        if(result==null){
            Bitmap quick=FgDerivedPreviewCache.loadValidated(context,quickIdentity,null,true,valid);
            boolean onlyQuick=!allowOriginal||hd(quick)||upgradeDeferred(fullIdentity);
            if(onlyQuick&&quick!=null)result=quick;
            else{
                boolean sourceAllowed=!onlyQuick;
                result=FgDerivedPreviewCache.loadValidated(context,sourceAllowed?fullIdentity:quickIdentity,
                    ()->produce(path,size,modified,objectId,parent,page,sourceAllowed,quick),!sourceAllowed,valid);
            }
        }
        if(result==null)throw new NoPoster();
        cloud.requireScope(scope);return result;
    }
    public InputStream openPreview(String path,long size,long modified,String parent,int page,boolean allowOriginal)throws Exception{
        return openPreview(path,size,modified,"",parent,page,allowOriginal);
    }
    public InputStream openPreview(String path,long size,long modified,String objectId,String parent,int page,boolean allowOriginal)throws Exception{
        String scope=cloud.metadataScope();cloud.requireScope(scope);
        if(FgTeraboxClient.image(path)){
            String own=stillIdentity(scope,path,objectId,size,modified);
            InputStream result=FgDerivedPreviewCache.openCached(context,own);
            if(result==null){
                loadStillPreview(scope,path,size,modified,objectId,parent,page,allowOriginal);
                result=FgDerivedPreviewCache.openCached(context,own);
                if(result==null&&!FgTeraboxSearchIndex.cachedPreviewAffected(context,cloud,path))
                    result=FgDerivedPreviewCache.openCached(context,previewIdentity(scope,path,objectId,size,modified,false));
            }
            if(result==null)throw new IOException("No usable preview");
            try{cloud.requireScope(scope);return result;}catch(Exception changed){result.close();throw changed;}
        }
        String fullIdentity=previewIdentity(scope,path,objectId,size,modified,true);
        String quickIdentity=previewIdentity(scope,path,objectId,size,modified,false);
        java.util.function.Predicate<Bitmap> valid=FgRounderVideoPreviews.isVideo(path)?
            FgRounderVideoPreviews::usableFrame:null;
        InputStream result=FgDerivedPreviewCache.openValidated(context,fullIdentity,null,false,valid);
        if(result==null){
            Bitmap quick=FgDerivedPreviewCache.loadValidated(context,quickIdentity,null,true,valid);
            boolean sourceAllowed=allowOriginal&&!hd(quick)&&!upgradeDeferred(fullIdentity);
            if(!sourceAllowed&&quick!=null)result=FgDerivedPreviewCache.openValidated(context,quickIdentity,null,true,valid);
            if(result==null)result=FgDerivedPreviewCache.openValidated(context,sourceAllowed?fullIdentity:quickIdentity,
                ()->produce(path,size,modified,objectId,parent,page,sourceAllowed,quick),!sourceAllowed,valid);
        }
        if(result==null)throw new IOException("No usable preview");
        try{cloud.requireScope(scope);return result;}catch(Exception changed){result.close();throw changed;}
    }
}
