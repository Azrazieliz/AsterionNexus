package com.asterion.nexus;

import java.io.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.util.Properties;
import java.util.Set;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Crash-safe, content-addressed, independently readback-verified originals. */
public final class NexusOriginalStore {
    private NexusOriginalStore() {}
    public static final class VerifiedFile {
        public final String sha256;
        public final long length;
        public final File file;
        public final boolean created;
        VerifiedFile(String sha256,long length,File file,boolean created){
            this.sha256=sha256;this.length=length;this.file=file;this.created=created;
        }
    }
    public static VerifiedFile ingest(InputStream input,File privateRoot,long expectedLength,String expectedSha256)
            throws IOException {
        return ingest(input,privateRoot,expectedLength,expectedSha256,null);
    }
    @FunctionalInterface interface ContentVerifier { void verify(File staged) throws IOException; }
    static VerifiedFile ingest(InputStream input,File privateRoot,long expectedLength,String expectedSha256,
                               ContentVerifier verifier) throws IOException {
        try(PreparedOriginal prepared=prepare(input,privateRoot,expectedLength,expectedSha256,verifier)){
            return prepared.publish();
        }
    }

    /** Private stage and independent readback are deliberately outside the
     * Registry publication transaction. Final adoption checks the exact
     * verified inode and atomically renames it; no partially received original
     * is visible to the index. Distinct transfers may prepare concurrently. */
    static final class PreparedOriginal implements AutoCloseable {
        private final File root,part;
        private final String sha;
        private final long length;
        private final java.nio.file.attribute.BasicFileAttributes verified;
        private PreparedOriginal(File root,File part,String sha,long length,
            java.nio.file.attribute.BasicFileAttributes verified){
            this.root=root;this.part=part;this.sha=sha;this.length=length;this.verified=verified;
        }
        private boolean sameVerifiedFile(File f)throws IOException{
            java.nio.file.attribute.BasicFileAttributes current=Files.readAttributes(f.toPath(),
                java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            return current.isRegularFile()&&current.size()==length&&verified.fileKey()!=null&&
                verified.fileKey().equals(current.fileKey())&&verified.lastModifiedTime().equals(current.lastModifiedTime());
        }
        VerifiedFile publish()throws IOException{
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Original intake cancelled");
            return locked(root,sha,()->{
                File published=new File(new File(root,"originals"),sha);
                if(Files.exists(published.toPath(),LinkOption.NOFOLLOW_LINKS)){
                    if(!matches(published,length,sha))
                        throw new IOException("Existing original failed integrity verification");
                    return new VerifiedFile(sha,length,published,false);
                }
                // Filesystems without a reported fileKey keep the original
                // full digest verifier, not a length-only authorization.
                if(!sameVerifiedFile(part)&&!matches(part,length,sha))
                    throw new IOException("Prepared original changed before publication");
                try{Files.move(part.toPath(),published.toPath(),StandardCopyOption.ATOMIC_MOVE);}
                catch(AtomicMoveNotSupportedException e){throw new IOException("Atomic original publication unavailable",e);}
                if(!sameVerifiedFile(published)&&!matches(published,length,sha))
                    throw new IOException("Published original failed readback verification");
                return new VerifiedFile(sha,length,published,true);
            });
        }
        @Override public void close()throws IOException{Files.deleteIfExists(part.toPath());}
    }
    static PreparedOriginal prepare(InputStream input,File privateRoot,long expectedLength,String expectedSha256,
                                    ContentVerifier verifier)throws IOException{
        if(input==null||privateRoot==null)throw new IllegalArgumentException("Missing original input");
        if(expectedLength < -1L)throw new IllegalArgumentException("Invalid expected size");
        if(expectedSha256!=null&&!expectedSha256.matches("[a-fA-F0-9]{64}"))
            throw new IllegalArgumentException("Invalid SHA-256 expectation");
        File staging=new File(privateRoot,"staging"), originals=new File(privateRoot,"originals");
        directory(staging);directory(originals);
        File part=File.createTempFile("original-",".part",staging);
        boolean success=false;
        try {
            MessageDigest sha=digest();
            long bytes=0;
            try(FileOutputStream out=new FileOutputStream(part)){
                byte[] buffer=new byte[256*1024];
                while(true){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Original intake cancelled");
                    int n=input.read(buffer);
                    if(n<0)break;
                    if(n==0)continue;
                    if(bytes>Long.MAX_VALUE-n)throw new IOException("Size overflow");
                    bytes+=n;
                    if(expectedLength>=0&&bytes>expectedLength)
                        throw new IOException("Original exceeds declared length");
                    out.write(buffer,0,n);
                    sha.update(buffer,0,n);
                }
                out.flush();out.getFD().sync();
            }
            if(bytes==0||expectedLength>=0&&bytes!=expectedLength)
                throw new IOException("Incomplete or empty original");
            String contentId=hex(sha.digest());
            if(expectedSha256!=null&&!contentId.equalsIgnoreCase(expectedSha256))
                throw new IOException("Original digest mismatch");
            if(verifier!=null)verifier.verify(part);
            // Independently read the exact staged bytes, even when the stream
            // supplied a valid hash. Record filesystem identity only AFTER
            // hashing, so a private atomic move can prove it is that file.
            java.nio.file.attribute.BasicFileAttributes before=Files.readAttributes(part.toPath(),
                java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!matches(part,bytes,contentId))
                throw new IOException("Prepared original failed readback verification");
            java.nio.file.attribute.BasicFileAttributes attrs=Files.readAttributes(part.toPath(),
                java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
            if(!before.isRegularFile()||!attrs.isRegularFile()||before.size()!=bytes||attrs.size()!=bytes||
                !java.util.Objects.equals(before.fileKey(),attrs.fileKey())||
                !before.lastModifiedTime().equals(attrs.lastModifiedTime()))
                throw new IOException("Prepared original changed during verification");
            PreparedOriginal prepared=new PreparedOriginal(privateRoot,part,contentId,bytes,attrs);
            success=true;return prepared;
        }finally{if(!success)Files.deleteIfExists(part.toPath());}
    }
    /** Internal destination witness, not a transfer grant. All fields are
     * already validated by the exact Gallery route and the on-disk seal. */
    public static String galleryIntakeBinding(String origin,String category,String scope,String path){
        return galleryIntakeBinding(origin,category,scope,path,null);
    }
    public static String galleryIntakeBinding(String origin,String category,String scope,String path,Long folder){
        if(origin==null||!origin.matches("[a-f0-9]{64}")||category==null||!category.matches("[a-z-]+")||
                scope==null||!scope.matches("[a-f0-9-]{36}")||path==null||!path.startsWith("/")||
                path.chars().anyMatch(Character::isISOControl)||folder!=null&&folder<=0)
            throw new IllegalArgumentException("Invalid Gallery intake binding");
        return sourceKey(origin+"\n"+category+"\n"+scope+"\n"+path+(folder==null?"":"\nfolder="+folder));
    }

    static File galleryCandidate(File noBackup,String key)throws IOException{
        if(noBackup==null||key==null||!key.matches("[a-f0-9]{64}"))
            throw new IOException("Invalid Gallery checkpoint identity");
        File ready=new File(new File(new File(noBackup.getCanonicalFile(),"nexus-gallery-transfer-v1"),key),"verified-original");
        if(!ready.equals(ready.getCanonicalFile())||!Files.isRegularFile(ready.toPath(),LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Sealed Gallery file unavailable");
        return ready;
    }

    /** Both the sealed source name and the Registry name remain independently
     * recoverable until explicit handoff. A future acquisition may unlink the
     * sealed name but never reopen it for writing. Return null if linking is
     * unavailable; the caller must budget and verify an ordinary copy. */
    static VerifiedFile linkGallery(File privateRoot,File noBackup,String selection,long length,String sha,
                                    java.util.function.BooleanSupplier stopped)throws IOException{
        if(privateRoot==null||!"nexus-library".equals(privateRoot.getName())||
                length<=0||sha==null||!sha.matches("[a-f0-9]{64}"))
            throw new IOException("Invalid Gallery original identity");
        File candidate=galleryCandidate(noBackup,selection);
        File originals=new File(privateRoot,"originals");
        directory(originals);
        java.util.function.LongConsumer progress=bytes->{
            if(stopped.getAsBoolean())throw new java.util.concurrent.CancellationException("Gallery handoff paused");
        };
        return locked(privateRoot,sha,()->{
            progress.accept(0L);
            File published=new File(originals,sha);
            if(!matches(candidate,length,sha,progress))throw new IOException("Sealed Gallery original changed");
            if(Files.exists(published.toPath(),LinkOption.NOFOLLOW_LINKS)){
                if(!matches(published,length,sha,progress))throw new IOException("Existing Gallery original failed readback");
                return new VerifiedFile(sha,length,published,false);
            }
            progress.accept(length);
            try{Files.createLink(published.toPath(),candidate.toPath());}
            catch(FileAlreadyExistsException stale){throw new IOException("Gallery original appeared during handoff",stale);}
            catch(UnsupportedOperationException|FileSystemException unavailable){
                if(Files.exists(published.toPath(),LinkOption.NOFOLLOW_LINKS))throw new IOException("Gallery handoff state changed",unavailable);
                return null;
            }
            if(!matches(published,length,sha,progress))throw new IOException("Linked Gallery original failed readback");
            return new VerifiedFile(sha,length,published,true);
        });
    }

    /** Only the two closed, proof-bearing private MP4 stages. The caller
     * cannot pass a path, an original, an input lease, or a provider URI. */
    static File videoCandidate(File privateRoot,String identity,boolean edit)throws IOException{
        if(privateRoot==null||!"nexus-library".equals(privateRoot.getName())||identity==null||
                (edit?!identity.matches("video-edl-v2:[a-f0-9]{64}"):!identity.startsWith("assembly-v2:")))
            throw new IOException("Invalid video project identity");
        File files=privateRoot.getAbsoluteFile().getParentFile().getCanonicalFile();
        File area=new File(files,edit?"nexus-video-projects":"nexus-assemblies");
        String key=edit?identity.substring("video-edl-v2:".length()):sourceKey(identity);
        File stage=new File(area,key+(edit?".partial.mp4":".complete.mp4"));
        if(!stage.equals(stage.getCanonicalFile())||Files.isSymbolicLink(stage.toPath()))
            throw new IOException("Invalid private video stage");
        return stage;
    }

    static VerifiedFile adoptVideo(File privateRoot,String identity,boolean edit,long length,String sha,
                                   java.util.function.BooleanSupplier stop)throws IOException{
        if(length<=0||sha==null||!sha.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid verified MP4 binding");
        return adoptPrivateEdition(privateRoot,videoCandidate(privateRoot,identity,edit),length,sha,stop);
    }

    /** Private completed audio output, derived solely from an exact
     * selected source operation identity. Never accept a caller path. */
    static File audioCandidate(File privateRoot,String identity,String extension)throws IOException{
        if(privateRoot==null||!"nexus-library".equals(privateRoot.getName())||identity==null||
            !identity.matches("nexus-audio-extraction-v2:[a-f0-9]{64}:[1-9][0-9]*:[0-9]+:[0-9]+:[1-9][0-9]*")||
            !java.util.Set.of("m4a","ogg","webm","mp4").contains(extension))throw new IOException("Invalid audio extraction identity");
        File files=privateRoot.getAbsoluteFile().getParentFile().getCanonicalFile();
        File stage=new File(new File(files,"nexus-media-receipts"),sourceKey(identity)+".complete."+extension);
        if(!stage.equals(stage.getCanonicalFile())||Files.isSymbolicLink(stage.toPath()))throw new IOException("Invalid private audio stage");
        return stage;
    }
    static VerifiedFile adoptAudio(File privateRoot,String identity,String extension,long length,String sha,
                                   java.util.function.BooleanSupplier stop)throws IOException{
        if(length<=0||sha==null||!sha.matches("[a-f0-9]{64}"))throw new IOException("Invalid verified audio binding");
        return adoptPrivateEdition(privateRoot,audioCandidate(privateRoot,identity,extension),length,sha,stop);
    }

    /**
     * Only for a completed on-device draft in the private translation work
     * area, never for a selected original or a provider path. Both the path
     * and SHA have already been bound by the queue's durable receipt. Hold
     * the publication lock through the subsequent registry transaction.
     */
    static VerifiedFile adoptDraft(File privateRoot,File staged,long length,String sha,
                                   java.util.function.BooleanSupplier stop) throws IOException {
        if(length<=0||!sha.matches("[0-9a-f]{64}")||staged==null||
                !staged.getName().matches("edition[.](cbz|docx|txt|epub)")||
                !staged.getCanonicalFile().equals(staged.getAbsoluteFile()))
            throw new IOException("Invalid private draft binding");
        return adoptPrivateEdition(privateRoot,staged,length,sha,stop);
    }

    /** A clean image-only reading edition has its own private, sealed
     * release identity and path. Ordinary ZIP and historical CBZ are
     * permitted here only; the editable draft adapter never accepts a
     * generic archive or an arbitrary file chosen by its caller. */
    static VerifiedFile adoptComicReadingRelease(File privateRoot,File noBackup,String identity,
                boolean ordinary,long length,String sha,java.util.function.BooleanSupplier stop)throws IOException{
        if(noBackup==null||identity==null||!identity.matches("comic-(?:auto-)?release-v1:[0-9a-f]{64}")||
                length<=0||sha==null||!sha.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid clean comic release identity");
        File staged=new File(new File(new File(noBackup.getCanonicalFile(),"nexus-comic-releases"),
                sourceKey(identity)),ordinary?"edition.zip":"edition.cbz");
        if(!staged.equals(staged.getCanonicalFile())||Files.isSymbolicLink(staged.toPath()))
            throw new IOException("Invalid clean comic release path");
        return adoptPrivateEdition(privateRoot,staged,length,sha,stop);
    }

    /** Only this name in the private assembly area can ever be moved. A
     * publisher URL or external/provider file is never an adoption path. */
    static File comicCandidate(File noBackup,String request)throws IOException{
        if(request==null||!request.matches("comic-selection:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IOException("Invalid comic edition request");
        File area=new File(noBackup.getCanonicalFile(),"nexus-comic-staging");
        directory(area);
        File candidate=new File(area,sourceKey(request)+".cbz");
        if(!candidate.getCanonicalFile().equals(candidate.getAbsoluteFile())||
                Files.isSymbolicLink(candidate.toPath()))
            throw new IOException("Invalid comic candidate");
        return candidate;
    }

    static VerifiedFile adoptComic(File privateRoot,File noBackup,String request,long length,String sha,
                                   java.util.function.BooleanSupplier stop)throws IOException{
        if(length<=0||sha==null||!sha.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid private comic binding");
        File staged=comicCandidate(noBackup,request);
        return adoptPrivateEdition(privateRoot,staged,length,sha,stop);
    }

    /** The worker's stable private directory is independent of the current
     * attempt. Keep the v1 source/referer digest exactly as deployed. */
    public static String directStageKey(String origin,String address,String referer) {
        return sourceKey(String.join(":",sourceKey("nexus-direct-v1"),sourceKey("owner"),
            sourceKey(origin),sourceKey(address),sourceKey(referer==null?"":referer)));
    }

    /** A complete transport receipt alone is not playable-media acceptance.
     * Seal that additional decision, exact WorkManager root and destination
     * before moving bytes. Neither the URL nor account is kept in the seal.
     * The per-job staging lock is held until after the Registry commit. */
    static final class DirectVideo {
        final File staged;
        final String name,mime,sha;
        final long length;
        private DirectVideo(File staged,String name,String mime,String sha,long length) {
            this.staged=staged;this.name=name;this.mime=mime;this.sha=sha;this.length=length;
        }
    }

    private static String directText(File file,long limit)throws IOException{
        if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||file.length()<1||file.length()>limit)
            throw new IOException("Direct intake evidence unavailable");
        return new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.US_ASCII);
    }

    static DirectVideo directVideo(File noBackup,String request,String address,String destination,
                                   long length,String sha)throws IOException{
        String prefix="nexus-direct-job:";
        if(request==null||address==null||!request.startsWith(prefix)||request.length()!=prefix.length()+37+address.length()
            ||!request.endsWith("\n"+address)||
            !request.substring(prefix.length(),prefix.length()+36).matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")||
            (destination!=null&&!destination.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")))
            throw new IOException("Invalid direct acquisition identity");
        java.net.URI url=java.net.URI.create(address);
        if(!"https".equals(url.getScheme())||url.getHost()==null||url.getUserInfo()!=null)
            throw new IOException("Invalid direct acquisition source");
        String path=url.getPath().replaceFirst("/$","");
        String name=path.substring(path.lastIndexOf('/')+1);
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(java.util.Locale.ROOT);
        String mime=switch(ext){
            case "mp4","m4v" -> "video/mp4";
            case "webm" -> "video/webm";
            case "ts" -> "video/mp2t";
            case "mov" -> "video/quicktime";
            case "mkv" -> "video/x-matroska";
            default -> throw new IOException("Unsupported direct acquisition extension");
        };
        String key=directStageKey(request,address,null);
        File area=new File(new File(noBackup.getCanonicalFile(),"direct-original-v1"),key);
        File staged=new File(area,"selected-original."+ext);
        if(!staged.getCanonicalFile().equals(staged.getAbsoluteFile())||Files.isSymbolicLink(staged.toPath()))
            throw new IOException("Invalid direct candidate");
        File ready=new File(area,"intake.ready");
        boolean recover=sha==null&&length==0;
        if(recover&&Files.notExists(ready.toPath(),LinkOption.NOFOLLOW_LINKS))return null;
        if(!sourceKey(address).equals(directText(new File(area,"native_original."+ext+".origin"),64)))
            throw new IOException("Direct source changed");
        String receipt=directText(new File(area,staged.getName()+".receipt"),85);
        if(!receipt.matches("[1-9][0-9]{0,18}[|][0-9a-f]{64}\n"))throw new IOException("Invalid direct receipt");
        long count;
        try{count=Long.parseLong(receipt.substring(0,receipt.indexOf('|')));}
        catch(NumberFormatException e){throw new IOException("Invalid direct length",e);}
        String digest=receipt.substring(receipt.indexOf('|')+1,receipt.length()-1);
        String seal=sourceKey("direct-intake/1\n"+key+"\n"+(destination==null?"device":destination)+"\n"+receipt);
        if(!recover){
            if(count!=length||!digest.equals(sha)||!Files.isRegularFile(staged.toPath(),LinkOption.NOFOLLOW_LINKS)
                    ||staged.length()!=length)throw new IOException("Selected video changed before intake");
            if(Files.notExists(ready.toPath(),LinkOption.NOFOLLOW_LINKS)){
                File temp=File.createTempFile("intake-",".new",area);
                try{
                    try(FileOutputStream output=new FileOutputStream(temp)){
                        output.write(seal.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        output.getFD().sync();
                    }
                    Files.move(temp.toPath(),ready.toPath(),StandardCopyOption.ATOMIC_MOVE);
                }finally{Files.deleteIfExists(temp.toPath());}
            }
        }
        if(!directText(ready,64).equals(seal))throw new IOException("Direct intake revision or destination changed");
        return new DirectVideo(staged,name,mime,digest,count);
    }

    static VerifiedFile adoptDirect(File privateRoot,DirectVideo video,
                                    java.util.function.BooleanSupplier stop)throws IOException {
        return adoptPrivateEdition(privateRoot,video.staged,video.length,video.sha,stop);
    }

    /** The narrowly typed entry points above derive or validate their own
     * private path. Neither accepts an arbitrary original as a source. */
    private static VerifiedFile adoptPrivateEdition(File privateRoot,File staged,long length,String sha,
                                   java.util.function.BooleanSupplier stop) throws IOException {
        File originals=new File(privateRoot,"originals");
        directory(originals);
        java.util.function.LongConsumer progress=value->{
            if(stop.getAsBoolean())throw new java.util.concurrent.CancellationException("Draft publication paused");
        };
        return locked(privateRoot,sha,()->{
            if(stop.getAsBoolean())throw new InterruptedIOException("Draft publication paused");
            File published=new File(originals,sha);
            if(Files.exists(published.toPath(),LinkOption.NOFOLLOW_LINKS)){
                // Includes recovery after the atomic move but before the
                // matching registry transaction. Never overwrite existing bytes.
                if(!matches(published,length,sha,progress))throw new IOException("Existing draft failed readback");
                return new VerifiedFile(sha,length,published,false);
            }
            if(!matches(staged,length,sha,progress))throw new IOException("Retained draft is missing or changed");
            try(FileChannel out=FileChannel.open(staged.toPath(),StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
                out.force(true);
            }
            if(stop.getAsBoolean())throw new InterruptedIOException("Draft publication paused");
            try{Files.move(staged.toPath(),published.toPath(),StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException e){throw new IOException("Atomic private draft transfer unavailable",e);}
            if(!matches(published,length,sha,progress))throw new IOException("Transferred draft failed readback");
            return new VerifiedFile(sha,length,published,true);
        });
    }

    // The global offline-transfer lock covers this single private scratch
    // slot (including cleanup). It cannot point to an existing original.
    static File pinCandidate(File privateRoot)throws IOException {
        File area=new File(privateRoot.getCanonicalFile(),"offline-pin");
        directory(area);
        File file=new File(area,"incoming.part");
        if(!file.getCanonicalFile().equals(file)||Files.isSymbolicLink(file.toPath())||
           (Files.exists(file.toPath(),LinkOption.NOFOLLOW_LINKS)&&
            !Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)))
            throw new IOException("Invalid private transfer area");
        return file;
    }

    static VerifiedFile adoptPin(File privateRoot,long length,String sha,
                                 java.util.function.BooleanSupplier stopped)throws IOException {
        if(length<=0||sha==null||!sha.matches("[0-9a-f]{64}"))
            throw new IOException("Invalid pin identity");
        return adoptPrivateEdition(privateRoot,pinCandidate(privateRoot),length,sha,stopped);
    }

    public static boolean matches(File file,long length,String sha) throws IOException {
        return matches(file,length,sha,null);
    }
    public static boolean matches(File file,long length,String sha,java.util.function.LongConsumer progress) throws IOException {
        if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)||length<=0||file.length()!=length)return false;
        MessageDigest md=digest();
        long read=0,reported=0;
        try(FileInputStream in=new FileInputStream(file)){
            byte[] buffer=new byte[256*1024];
            while(true){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Original verification cancelled");
                int n=in.read(buffer);if(n<0)break;if(n==0)continue;
                if(n>length-read)return false;
                md.update(buffer,0,n);read+=n;
                if(progress!=null&&read-reported>=4L*1024*1024){progress.accept(read);reported=read;}
            }
        }
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Original verification cancelled");
        if(progress!=null)progress.accept(read);
        return read==length&&file.length()==length&&hex(md.digest()).equalsIgnoreCase(sha);
    }

    /** A source/account-bound partial survives network failure and process
     * interruption. A retry compares its entire saved prefix before appending;
     * changed source bytes never overwrite an earlier partial. READY is synced
     * before the atomic rename, so a crash before the registry commit is also
     * recoverable. Caller holds NexusPublicationLock through registry/outbox
     * registration and accounts for every physical partial in the byte budget.
     */
    static VerifiedFile ingestRecoverable(InputStream input,File root,long expectedLength,
                                         String expectedSha,String key,long additionalBudget)throws IOException {
        if(input==null||expectedLength < -1||additionalBudget<0||!key.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid recoverable intake");
        File area=new File(root,"artwork-staging"), originals=new File(root,"originals");
        directory(area);directory(originals);
        File part=new File(area,key+".part"), journal=new File(area,key+".properties");
        Properties record=new Properties();
        if(journal.isFile())try(InputStream stored=new FileInputStream(journal)){record.load(stored);}
        if("READY".equals(record.getProperty("state"))){
            String sha=record.getProperty("sha256","");
            long length=parseLength(record.getProperty("bytes"));
            if(!sha.matches("[0-9a-f]{64}")||length<=0)throw new IOException("Invalid artwork recovery record");
            if(expectedLength>=0&&expectedLength!=length||expectedSha!=null&&!expectedSha.equalsIgnoreCase(sha))
                throw new IOException("Artwork recovery identity changed");
            File published=new File(originals,sha);
            if(matches(published,length,sha))return new VerifiedFile(sha,length,published,true);
            if(matches(part,length,sha))return publishRecoverable(root,part,sha,length);
            throw new IOException("Artwork recovery bytes unavailable; existing files retained");
        }
        long retained=part.isFile()?part.length():0L;
        if(expectedLength>=0&&retained>expectedLength)throw new IOException("Saved artwork prefix exceeds source length");
        if(expectedLength>=0&&expectedLength-retained>additionalBudget)
            throw new IOException("Artwork waiting for temporary storage capacity");
        record.setProperty("state","RECEIVING");
        record.setProperty("expected_bytes",Long.toString(expectedLength));
        writeJournal(journal,record);
        MessageDigest sha=digest();
        long bytes=0,appended=0;
        // The network stream starts at byte zero. Retaining and comparing the
        // prefix is safe even if a provider does not implement HTTP Range.
        if(retained>0)try(InputStream previous=new FileInputStream(part)){
            byte[] expected=new byte[262144],received=new byte[262144];
            while(bytes<retained){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Artwork intake interrupted");
                int count=(int)Math.min(expected.length,retained-bytes);
                new DataInputStream(previous).readFully(expected,0,count);
                new DataInputStream(input).readFully(received,0,count);
                for(int i=0;i<count;i++)if(expected[i]!=received[i])
                    throw new IOException("Artwork source changed; saved partial retained");
                sha.update(received,0,count);bytes+=count;
            }
        }
        try(FileOutputStream output=new FileOutputStream(part,true)){
            try{
                byte[] buffer=new byte[262144];
                while(true){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Artwork intake interrupted");
                    int count=input.read(buffer);
                    if(count<0)break;if(count==0)continue;
                    if(count>Long.MAX_VALUE-bytes||expectedLength>=0&&count>expectedLength-bytes)
                        throw new IOException("Artwork exceeds declared length");
                    if(count>additionalBudget-appended)
                        throw new IOException("Artwork waiting for temporary storage capacity");
                    output.write(buffer,0,count);sha.update(buffer,0,count);
                    bytes+=count;appended+=count;
                }
            }finally{output.flush();output.getFD().sync();}
        }
        if(bytes<=0||expectedLength>=0&&bytes!=expectedLength)throw new IOException("Incomplete artwork; saved partial retained");
        String contentId=hex(sha.digest());
        if(expectedSha!=null&&!expectedSha.equalsIgnoreCase(contentId))throw new IOException("Artwork digest mismatch; saved partial retained");
        record.setProperty("state","READY");record.setProperty("sha256",contentId);
        record.setProperty("bytes",Long.toString(bytes));writeJournal(journal,record);
        return publishRecoverable(root,part,contentId,bytes);
    }
    private static VerifiedFile publishRecoverable(File root,File part,String sha,long length)throws IOException{
        return locked(root,sha,()->{
            File published=new File(new File(root,"originals"),sha);
            if(Files.exists(published.toPath(),LinkOption.NOFOLLOW_LINKS)){
                if(!matches(published,length,sha))throw new IOException("Existing original failed integrity verification");
                Files.deleteIfExists(part.toPath());
                return new VerifiedFile(sha,length,published,false);
            }
            Files.move(part.toPath(),published.toPath(),StandardCopyOption.ATOMIC_MOVE);
            if(!matches(published,length,sha))throw new IOException("Recovered original failed readback");
            return new VerifiedFile(sha,length,published,true);
        });
    }
    static void completeRecoverable(File root,String key)throws IOException{
        Files.deleteIfExists(new File(new File(root,"artwork-staging"),key+".properties").toPath());
    }
    static boolean hasRecoverable(File root,String key){
        return new File(new File(root,"artwork-staging"),key+".properties").isFile();
    }
    static boolean hasReadyRecoverable(File root,String key){
        File journal=new File(new File(root,"artwork-staging"),key+".properties");
        if(!journal.isFile())return false;
        try(InputStream input=new FileInputStream(journal)){
            Properties record=new Properties();record.load(input);
            return "READY".equals(record.getProperty("state"));
        }catch(IOException invalid){return false;}
    }
    static long retainedIntakeBytes(File root,String key){
        File area=new File(root,"artwork-staging"), part=new File(area,key+".part");
        return part.isFile()?part.length():0L;
    }
    private static long parseLength(String text)throws IOException{
        try{return Long.parseLong(text);}catch(Exception bad){throw new IOException("Invalid recovery size",bad);}
    }
    /** Count real retained bytes, including pre-journal interruption remnants.
     * Unknown files are counted conservatively and are never deleted here. */
    static long[] additionalStagingUsage(File root,Set<String> registered)throws IOException{
        long count=0,bytes=0;
        File originals=new File(root,"originals");
        File[] stored=originals.listFiles();
        if(stored!=null)for(File file:stored)if(file.isFile()&&!registered.contains(file.getName())){
            count++;bytes=Math.addExact(bytes,file.length());
        }
        for(String directory:new String[]{"staging","artwork-staging"}){
            File[] files=new File(root,directory).listFiles();
            if(files==null)continue;
            for(File file:files)if(file.isFile()){
                if(directory.equals("artwork-staging")&&file.getName().endsWith(".properties")){
                    String key=file.getName().substring(0,file.getName().length()-11);
                    if(new File(file.getParentFile(),key+".part").isFile())continue;
                    Properties record=new Properties();
                    try(InputStream input=new FileInputStream(file)){record.load(input);}
                    String sha=record.getProperty("sha256","");
                    if(sha.matches("[0-9a-f]{64}")&&new File(originals,sha).isFile())continue;
                    count++;continue;
                }
                // Atomic journal-write scratch files contain metadata, not media.
                if(file.getName().startsWith("receipt-")&&file.getName().endsWith(".part"))continue;
                count++;bytes=Math.addExact(bytes,file.length());
            }
        }
        return new long[]{count,bytes};
    }

    private interface IO<T>{T run()throws IOException;}
    private static void directory(File dir)throws IOException{
        if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("Private library directory unavailable");
    }
    /** Both ingestion and repair serialize publication across the app's
     * independent Android processes. Lock files contain no owner data. */
    private static final class LockRef {
        final java.util.concurrent.locks.ReentrantLock local=new java.util.concurrent.locks.ReentrantLock();
        int users;
    }
    private static final java.util.concurrent.ConcurrentHashMap<Path,LockRef> CONTENT_LOCKS=
        new java.util.concurrent.ConcurrentHashMap<>();
    private static <T> T locked(File root,String sha,IO<T> action)throws IOException{
        File locks=new File(root,"locks");directory(locks);
        Path path=new File(locks,sha+".lock").getCanonicalFile().toPath();
        LockRef ref=CONTENT_LOCKS.compute(path,(key,existing)->{
            LockRef value=existing==null?new LockRef():existing;value.users++;return value;
        });
        boolean held=false;
        try{
            try{ref.local.lockInterruptibly();held=true;}
            catch(InterruptedException stopped){
                Thread.currentThread().interrupt();throw new InterruptedIOException("Original content lock interrupted");
            }
            try(FileChannel channel=FileChannel.open(path,StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                FileLock ignored=channel.lock()){
                return action.run();
            }
        }finally{
            if(held)ref.local.unlock();
            CONTENT_LOCKS.compute(path,(key,current)->{
                if(current!=ref)throw new IllegalStateException("Content lock identity changed");
                return --current.users==0?null:current;
            });
        }
    }
    /** Caller must have independently verified and durably recorded a
     * surviving remote copy. Never remove modified or non-regular bytes. */
    static boolean evictVerified(File root,long length,String sha)throws IOException{
        return evictVerified(root,length,sha,()->true);
    }
    static boolean evictVerified(File root,long length,String sha,java.util.function.BooleanSupplier authorized)throws IOException{
        if(root==null||length<=0||sha==null||!sha.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Invalid eviction identity");
        return locked(root,sha,()->{
            File target=new File(new File(root,"originals"),sha);
            if(!Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS))return false;
            if(!matches(target,length,sha))throw new IOException("Local original changed; cleanup refused");
            if(Thread.currentThread().isInterrupted()||!authorized.getAsBoolean())
                throw new InterruptedIOException("Cleanup authorization interrupted; original kept");
            Files.delete(target.toPath());
            return true;
        });
    }
    public static final class Recovery {
        public final File restored,retainedDamage,receipt;
        public final boolean alreadyVerified;
        Recovery(File restored,File damage,File receipt,boolean unchanged){
            this.restored=restored;retainedDamage=damage;this.receipt=receipt;alreadyVerified=unchanged;
        }
    }
    /** Exact-copy recovery, never a heuristic repair. The expected hash and
     * length must come from an existing verified registry record. A damaged
     * predecessor is copied, synced and independently hashed before any
     * atomic replacement. A wrong candidate never changes the original. */
    public static Recovery recoverExact(InputStream input,File root,long length,String expectedSha)throws IOException{
        return recoverExact(input,root,length,expectedSha,commit->commit.run(()->true));
    }
    @FunctionalInterface interface RecoveryBoundary { Recovery publish(RecoveryCommit commit)throws IOException; }
    @FunctionalInterface interface RecoveryCommit { Recovery run(java.util.function.BooleanSupplier active)throws IOException; }

    private static void recoveryAuthorized(java.util.function.BooleanSupplier active)throws IOException{
        if(Thread.currentThread().isInterrupted()||!active.getAsBoolean())
            throw new InterruptedIOException("Recovery permission changed; original retained");
    }

    /** The caller can hold the exact registry selection across publication.
     * Authenticate the candidate before taking registry or original locks. */
    static Recovery recoverExact(InputStream input,File root,long length,String expectedSha,
                                 RecoveryBoundary boundary)throws IOException{
        if(input==null||root==null||boundary==null||length<=0||expectedSha==null||!expectedSha.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("Verified recovery identity required");
        File staging=new File(root,"staging"), originals=new File(root,"originals");
        directory(staging);directory(originals);
        File candidate=File.createTempFile("recovery-",".part",staging);
        try{
            copy(input,candidate,length);
            if(!matches(candidate,length,expectedSha))throw new IOException("Recovery copy does not match expected SHA-256");
            return boundary.publish(active->locked(root,expectedSha,()->{
                recoveryAuthorized(active);
                File target=new File(originals,expectedSha);
                if(matches(target,length,expectedSha)){
                    recoveryAuthorized(active);
                    return new Recovery(target,null,null,true);
                }
                File recovery=new File(root,"recovery");directory(recovery);
                File incident=Files.createTempDirectory(recovery.toPath(),expectedSha+"-").toFile();
                File damaged=null;
                Properties journal=new Properties();
                journal.setProperty("expected_sha256",expectedSha);
                journal.setProperty("expected_bytes",Long.toString(length));
                if(Files.exists(target.toPath(),LinkOption.NOFOLLOW_LINKS)){
                    if(!Files.isRegularFile(target.toPath(),LinkOption.NOFOLLOW_LINKS))
                        throw new IOException("Original path is not a regular file");
                    long oldLength=target.length();
                    String oldHash=hash(target);
                    damaged=new File(incident,"damaged-original.bin");
                    try(InputStream old=new FileInputStream(target)){copy(old,damaged,oldLength);}
                    if(damaged.length()!=oldLength||!hash(damaged).equals(oldHash)
                        ||target.length()!=oldLength||!hash(target).equals(oldHash))
                        throw new IOException("Damaged predecessor could not be preserved");
                    journal.setProperty("retained_file",damaged.getName());
                    journal.setProperty("retained_sha256",oldHash);
                    journal.setProperty("retained_bytes",Long.toString(oldLength));
                }else journal.setProperty("predecessor","MISSING");
                File receipt=new File(incident,"receipt.properties");
                journal.setProperty("state","PREPARED");writeJournal(receipt,journal);
                recoveryAuthorized(active);
                try{Files.move(candidate.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                catch(AtomicMoveNotSupportedException e){throw new IOException("Atomic repair unavailable; original retained",e);}
                if(!matches(target,length,expectedSha))throw new IOException("Restored original failed readback; predecessor retained");
                journal.setProperty("state","VERIFIED");writeJournal(receipt,journal);
                return new Recovery(target,damaged,receipt,false);
            }));
        }finally{Files.deleteIfExists(candidate.toPath());}
    }
    private static void copy(InputStream input,File target,long exact)throws IOException{
        long written=0;
        try(FileOutputStream out=new FileOutputStream(target)){
            byte[] buf=new byte[262144];
            for(int n;(n=input.read(buf))!=-1;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Recovery cancelled");
                if(n==0)continue;
                if(n>exact-written)throw new IOException("Recovery copy exceeds expected length");
                out.write(buf,0,n);written+=n;
            }
            if(written!=exact)throw new IOException("Recovery copy is incomplete");
            out.flush();out.getFD().sync();
        }
    }
    private static String hash(File file)throws IOException{
        MessageDigest md=digest();
        try(InputStream in=new FileInputStream(file)){
            byte[] buf=new byte[262144];
            for(int n;(n=in.read(buf))!=-1;)if(n>0)md.update(buf,0,n);
        }
        return hex(md.digest());
    }
    private static void writeJournal(File receipt,Properties properties)throws IOException{
        File part=File.createTempFile("receipt-",".part",receipt.getParentFile());
        try{
            try(FileOutputStream out=new FileOutputStream(part)){
                properties.store(out,"Nexus exact original recovery");
                out.flush();out.getFD().sync();
            }
            Files.move(part.toPath(),receipt.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }finally{Files.deleteIfExists(part.toPath());}
    }
    public static String sourceKey(String value){
        if(value==null)throw new IllegalArgumentException("Origin required");
        return hex(digest().digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    private static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private static String hex(byte[] d){
        char[] tab="0123456789abcdef".toCharArray(),out=new char[d.length*2];
        for(int i=0;i<d.length;i++){out[i*2]=tab[(d[i]&255)>>>4];out[i*2+1]=tab[d[i]&15];}
        return new String(out);
    }
}
