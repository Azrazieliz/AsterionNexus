package org.asterion.runtime;

import android.content.Context;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.DirectoryStream;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONException;
import java.util.HashSet;
import java.util.Set;
import java.util.Arrays;

/** Host configuration for the generic phone runtime, with disposable compiled
 * caches scoped to the process and hardware backend. Asterion files cannot supply a
 * library directory or replace the trusted driver. Thermal polling also runs
 * through the NDK for programmatic users without an Activity. */
public final class NativeAcceleration {
    static { System.loadLibrary("asterion_store"); }
    private static volatile File cacheDirectory;
    private static final long MAXIMUM_CACHE_BYTES=64L<<20;
    private static final long MAXIMUM_CACHE_TRANSFER_BYTES=192L<<20;
    private static final long MAXIMUM_CACHE_STORAGE_BYTES=192L<<20;
    private static final Object CACHE_TRANSFER=new Object();
    private static final ThreadLocal<Boolean> entered=new ThreadLocal<>();
    private NativeAcceleration() {}
    public static synchronized void initialize(Context context) throws IOException {
        Context app=context.getApplicationContext();
        File libraries=new File(app.getApplicationInfo().nativeLibraryDir).getCanonicalFile();
        if(!libraries.isDirectory())throw new IOException("E_UNAVAILABLE: actual packaged native libraries");
        // DSP ELF files are assets, not JNI libraries: libQnnSystem.so has
        // different ARM64 and Hexagon versions. Only the app-private,
        // digest-verified V81 asset directory may be used for FastRPC.
        File dsp=prepareDsp(app,libraries);
        if(dsp!=null)initialize0(dsp.getPath());
        File cache=new File(app.getCodeCacheDir(),"asterion-numerical");
        if(!cache.isDirectory()&&!cache.mkdirs())throw new IOException("E_UNAVAILABLE: private compiled cache directory");
        cacheDirectory=cache.getCanonicalFile();
    }
    /** Explicit trusted host grant, applied to native open options. No file
     * or task request can choose the directory or enlarge the byte allowance. */
    public static void configureInferenceScratch(Context context,JSONObject openOptions,long maximumStorageBytes,long maximumWriteBytes)throws IOException,JSONException{
        if(maximumStorageBytes<(2L<<20)||maximumWriteBytes<(1L<<20))throw new IOException("E_RESOURCE: inference scratch grant");
        File root=new File(context.getApplicationContext().getNoBackupFilesDir(),"asterion-inference-scratch");
        if(!root.isDirectory()&&!root.mkdirs())throw new IOException("E_UNAVAILABLE: private inference scratch");
        JSONObject grant=new JSONObject();
        grant.put("directory",root.getCanonicalPath());grant.put("maximumStorageBytes",maximumStorageBytes);grant.put("maximumWriteBytes",maximumWriteBytes);
        openOptions.put("inferenceScratch",grant);
    }
    private static final String DSP_ASSETS="asterion/qairt/v81/";
    private static final long MAX_DSP_BYTES=512L<<20;
    private static byte[] readBounded(InputStream stream,int maximum)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        byte[] buffer=new byte[8192];int n;
        while((n=stream.read(buffer))!=-1){if(n>maximum-out.size())throw new IOException("E_LIMIT: QAIRT manifest");out.write(buffer,0,n);}return out.toByteArray();
    }
    private static String hex(byte[] value){
        StringBuilder text=new StringBuilder();for(byte b:value)text.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return text.toString();
    }
    private static MessageDigest digest()throws IOException{
        try{return MessageDigest.getInstance("SHA-256");}catch(java.security.NoSuchAlgorithmException e){throw new IOException(e);}
    }
    private static String digestFile(File file,long limit)throws IOException{
        if(!file.isFile()||file.length()!=limit)throw new IOException("E_INTEGRITY: packaged DSP size");
        MessageDigest hash=digest();long total=0;byte[] buffer=new byte[64<<10];
        try(InputStream in=new FileInputStream(file)){int n;while((n=in.read(buffer))!=-1){total+=n;if(total>limit)throw new IOException("E_LIMIT: DSP bytes");hash.update(buffer,0,n);}}
        if(total!=limit)throw new IOException("E_INTEGRITY: changed DSP asset length");return hex(hash.digest());
    }
    private static File prepareDsp(Context app,File libraries)throws IOException{
        // Non-HTP host ABIs remain valid ordinary Vulkan/CPU hosts.
        if(!Arrays.asList(android.os.Build.SUPPORTED_ABIS).contains("arm64-v8a")||
                !new File(libraries,"libQnnHtp.so").isFile())return null;
        // The extracted DSP payload is explicitly V81, not a universal HTP
        // image. Do not select this architecture on an unrelated SoC.
        if(android.os.Build.VERSION.SDK_INT<31||
                !android.os.Build.SOC_MODEL.toUpperCase(java.util.Locale.ROOT).startsWith("SM8850"))return null;
        final byte[] raw;
        try(InputStream in=app.getAssets().open(DSP_ASSETS+"manifest.json")){raw=readBounded(in,64<<10);}
        catch(FileNotFoundException missing){throw new IOException("E_UNAVAILABLE: host did not package declared V81 DSP assets",missing);}
        try{
            JSONObject manifest=new JSONObject(new String(raw,java.nio.charset.StandardCharsets.UTF_8));
            if(!"asterion.qairt-dsp-assets/1".equals(manifest.getString("schema"))||
                    !"hexagon-v81".equals(manifest.getString("architecture"))||
                    !"2.50.40.260831".equals(manifest.getString("sdk")))
                throw new IOException("E_INTEGRITY: incompatible HTP asset manifest");
            Set<String> expected=new HashSet<>(Arrays.asList("libQnnHtpV81Skel.so","libQnnHtpV81.so","libQnnSystem.so"));
            JSONArray files=manifest.getJSONArray("files");if(files.length()!=expected.size())throw new IOException("E_INTEGRITY: incomplete V81 asset set");
            File parent=new File(app.getNoBackupFilesDir(),"asterion-qairt");
            if(!parent.isDirectory()&&!parent.mkdirs())throw new IOException("E_UNAVAILABLE: private DSP root");
            File root=new File(parent,hex(digest().digest(raw))).getCanonicalFile();
            if(!root.getParentFile().equals(parent.getCanonicalFile()))throw new IOException("E_PERMISSION: private DSP boundary");
            try(FileChannel journal=FileChannel.open(new File(parent,".extract.lock").toPath(),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
                FileLock lock=journal.lock()){
                if(!root.isDirectory()&&!root.mkdirs())throw new IOException("E_UNAVAILABLE: private V81 directory");
                long total=0;
                for(int i=0;i<files.length();i++){
                    JSONObject entry=files.getJSONObject(i);String name=entry.getString("name"),sha=entry.getString("sha256");long size=entry.getLong("bytes");
                    if(!expected.remove(name)||size<=0||size>MAX_DSP_BYTES-total||!sha.matches("[0-9a-f]{64}"))throw new IOException("E_INTEGRITY: V81 asset identity");
                    total+=size;File target=new File(root,name);
                    if(target.exists()){
                        if(!target.getCanonicalFile().getParentFile().equals(root)||!sha.equals(digestFile(target,size)))
                            throw new IOException("E_INTEGRITY: changed private V81 asset; refuse replacement while runtime may use it");
                        continue;
                    }
                    File temporary=File.createTempFile("dsp-",".pending",root);
                    try{
                        MessageDigest hash=digest();long written=0;byte[] buffer=new byte[64<<10];
                        try(InputStream in=app.getAssets().open(DSP_ASSETS+name);FileOutputStream out=new FileOutputStream(temporary)){
                            int n;while((n=in.read(buffer))!=-1){if(n>size-written)throw new IOException("E_LIMIT: declared DSP bytes");out.write(buffer,0,n);hash.update(buffer,0,n);written+=n;}out.getFD().sync();
                        }
                        if(written!=size||!sha.equals(hex(hash.digest())))throw new IOException("E_INTEGRITY: DSP bytes differ from package manifest");
                        if(!temporary.setReadOnly())throw new IOException("E_PERMISSION: immutable DSP asset");
                        Files.move(temporary.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE);
                    }finally{if(temporary.exists())temporary.delete();}
                }
                if(!expected.isEmpty())throw new IOException("E_INTEGRITY: missing V81 assets");
            }
            return root;
        }catch(JSONException invalid){throw new IOException("E_INTEGRITY: QAIRT asset manifest",invalid);}
    }
    /** Request process-backend cache import from the invoking worker. A damaged or
     * incompatible disposable cache is deleted and compilation remains local. */
    static void enterWorker() {
        File root=cacheDirectory;if(root==null||Boolean.TRUE.equals(entered.get()))return;
        entered.set(true);
        synchronized(CACHE_TRANSFER){
        for(String backend:new String[]{"vulkan","qnn-htp"}){
            File file=new File(root,backend+".cache");if(!file.isFile())continue;
            try {
                long length=file.length();if(length<32||length>MAXIMUM_CACHE_BYTES+32)throw new DamagedCache("E_CACHE: bounded cache length");
                long transfer=(MAXIMUM_CACHE_TRANSFER_BYTES-(64L<<10))/3;
                if(length-32>transfer)continue; // Optional cache outside this workspace is not damaged.
                cacheTransfer0(transferWorkspace(length-32),()->{
                    byte[] expected=new byte[32],body=new byte[(int)length-32];
                    try(DataInputStream input=new DataInputStream(new FileInputStream(file))){
                        input.readFully(expected);input.readFully(body);
                        if(input.read()!=-1)throw new DamagedCache("E_CACHE: changed cache length");
                    }catch(EOFException incomplete){throw new DamagedCache("E_CACHE: incomplete compiled cache");}
                    if(!MessageDigest.isEqual(expected,sha256(body)))throw new DamagedCache("E_CACHE: compiled bytes changed");
                    import0(backend,body,MAXIMUM_CACHE_TRANSFER_BYTES);
                });
            }catch(DamagedCache damaged){if(!file.delete())file.deleteOnExit();}
            catch(IOException unavailable){/* Admission or I/O failure does not invalidate these bytes. */}
        }
        }
    }
    private static long remainingCacheStorage(File root)throws IOException{
        long existing=0;int files=0;
        try(DirectoryStream<Path> entries=Files.newDirectoryStream(root.toPath())){
            for(Path path:entries){
                if(++files>4096)return 0; // Refuse optional caching if its retained inventory cannot be bounded.
                long length=Files.size(path);
                if(length<0||length>MAXIMUM_CACHE_STORAGE_BYTES-existing)return 0;
                existing+=length; // Includes a prior interrupted .pending file.
            }
        }
        return MAXIMUM_CACHE_STORAGE_BYTES-existing;
    }
    /** Process-backend snapshot. Writes a complete temporary and atomically renames;
     * caches contain no canonical parameters and never prove competence. */
    static void saveWorkerCaches() {
        File root=cacheDirectory;if(root==null)return;
        synchronized(CACHE_TRANSFER){
        try(FileChannel journal=FileChannel.open(new File(root,".cache-write.lock").toPath(),
                StandardOpenOption.CREATE,StandardOpenOption.WRITE);FileLock writer=journal.tryLock()){
        if(writer==null)return;
        for(String backend:new String[]{"vulkan","qnn-htp"}){
            try {
                long maximum=Math.min((MAXIMUM_CACHE_TRANSFER_BYTES-(64L<<10))/3,remainingCacheStorage(root)-32);
                if(maximum<=0)continue;
                cacheTransfer0(transferWorkspace(maximum),()->{
                    File temporary=null;
                    try{
                        byte[] body=export0(backend,maximum,MAXIMUM_CACHE_TRANSFER_BYTES);if(body==null)return;
                        temporary=File.createTempFile(backend+"-",".pending",root);
                        try(FileOutputStream output=new FileOutputStream(temporary)){output.write(sha256(body));output.write(body);output.getFD().sync();}
                        Files.move(temporary.toPath(),new File(root,backend+".cache").toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                    }finally{if(temporary!=null&&temporary.exists())temporary.delete();}
                });
            } catch(IOException ignored) { /* Cache creation is not operation acceptance. */ }
        }
        }catch(IOException|java.nio.channels.OverlappingFileLockException ignored){ /* Disposable caching never blocks native operation. */ }
        }
    }
    public static void trimWorker(){trim0();}
    public static void thermalStatus(int status)throws IOException{thermal0(status);}
    /** Independent evaluator use only. The result remains unsigned; native file
     * programs have no access to this host method or to an evaluator's key.
     * The evaluator signs the returned body only after collecting these actual
     * observations itself and checking its independently selected hold-out plan. */
    public static String prepareQualificationCandidate(String signedPlan,String actualObservations,String trustedOpeningOptions,long maximumBytes)throws IOException{
        return assemble0(signedPlan,actualObservations,trustedOpeningOptions,System.currentTimeMillis()/1000L,maximumBytes);
    }
    static long transferWorkspace(long payload){return (64L<<10)+2*payload;}
    private static final class DamagedCache extends IOException{
        DamagedCache(String reason){super(reason);}
    }
    // Called synchronously by the native scope. It may keep Java and Rust
    // copies live; the actual retained backend bytes have their own debit.
    private interface CacheTransfer{void run()throws IOException;}
    private static native void cacheTransfer0(long workspace,CacheTransfer operation)throws IOException;
    private static byte[] sha256(byte[]bytes)throws IOException{try{return MessageDigest.getInstance("SHA-256").digest(bytes);}catch(java.security.NoSuchAlgorithmException error){throw new IOException(error);}}
    private static native void initialize0(String appPrivateDspDirectory)throws IOException;
    private static native void import0(String backend,byte[]bytes,long workspace)throws IOException;
    private static native byte[] export0(String backend,long maximumBytes,long workspace)throws IOException;
    private static native void thermal0(int status)throws IOException;
    private static native void trim0();
    private static native String assemble0(String plan,String observations,String trustedOpeningOptions,long now,long maximumBytes)throws IOException;
}
