package org.asterion.runtime;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

/** Thread-safe owning handle. A document opens with inspection privileges by default. */
public final class NativePackage implements Closeable {
    static { System.loadLibrary("asterion_store"); }
    private final AtomicLong handle;
    private volatile NexusCanonicalActions canonicalActions;
    private volatile NexusAcquisition nexusAcquisition;
    private volatile NexusResearch nexusResearch;
    private volatile PortraitReferenceWorkspace portraitReference;
    private volatile NexusCorpusClient nexusLibrary;
    private volatile NexusLibraryPort nexusPort;
    /** Optional trusted embedding override for the default Android process
     * grant. Call once before any native package, transfer or standalone
     * control. Without an override the runtime uses observed system headroom.
     * Explicit mode admits only neutral files; unrelated host allocations
     * and opaque vendor internals are not included. */
    public static void configureProcessMemory(long maximumBytes)throws IOException{
        if(maximumBytes<=0)throw new IOException("E_TYPE: positive native host process memory grant required");
        configureProcessMemory0(maximumBytes);
    }
    /** Exact shared admission counters [maximum, live, peak]. This does
     * not claim that private driver or operating-system memory is included. */
    public static long[] processMemoryUsage()throws IOException{return processMemoryUsage0();}
    public NativePackage(File file) throws IOException { this(file, "{}"); }
    public NativePackage(File file, String hostOptionsJson) throws IOException {
        this(file.getCanonicalPath(),hostOptionsJson);
    }
    /** Creates a blank v2 package at a host-authorized, nonexistent local path. */
    public static NativePackage create(File file, String id) throws IOException {
        return create(file,id,"intelligence");
    }
    public static NativePackage create(File file, String id, String profile) throws IOException {
        if (id==null || !id.matches("[A-Za-z][A-Za-z0-9._-]{0,127}") ||
            profile==null || !profile.matches("intelligence|knowledge|asset|model"))
            throw new IOException("E_SCHEMA: profile or identity");
        return new NativePackage(file,"{\"edit\":true,\"create\":{\"id\":\""+id+
            "\",\"profile\":\""+profile+"\"}}");
    }
    private NativePackage(String path,String options) throws IOException {
        handle=new AtomicLong();
        handle.set(open0(path,options));
    }
    static NativePackage openDescriptor(int fd) throws IOException {
        return openDescriptor(fd,false);
    }
    static NativePackage openDescriptor(int fd,boolean wasm) throws IOException {
        return openDescriptor(fd,wasm?"{\"wasm\":true}":"{}");
    }
    static NativePackage openDescriptor(int fd,String ownerOptions) throws IOException {
        return new NativePackage("/proc/self/fd/"+fd,ownerOptions);
    }
    /** Supported same-APK host opening. Caller options are explicit owner
     * grants, never options supplied by an intelligence file. */
    public static NativePackage openEmbedded(File file,String ownerOptions,NexusCorpusClient library)throws IOException{
        checkEmbeddedOptions(ownerOptions,library);
        NativePackage runtime=new NativePackage(file,ownerOptions);
        try{runtime.bindNexusLibrary(library);return runtime;}
        catch(IOException|RuntimeException failure){runtime.close();throw failure;}
    }
    static void checkEmbeddedOptions(String options,NexusCorpusClient library)throws IOException{
        NexusCorpusClient.require(library!=null&&library.isEmbedded(),"E_AUTHORITY: same-APK embedded Library client required");
        try{
            org.json.JSONObject owner=new org.json.JSONObject(options);
            org.json.JSONObject task=owner.optJSONObject("taskRuntime");
            NexusCorpusClient.require(task==null||!task.has("canonicalAuthority")||task.isNull("canonicalAuthority"),
                "E_PERMISSION: embedded canonical writes cannot be delegated to Nexus");
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: explicit embedded owner options",error);}
    }
    public String request(String json) throws IOException {
        NexusResearch research=nexusResearch;
        if(research!=null){try{org.json.JSONObject request=new org.json.JSONObject(json);
            if("nativeResearch".equals(request.optString("method"))){
                if("advance".equals(request.optString("operation")))return research.advance(this,json);
                if("populationAdvance".equals(request.optString("operation")))return research.advancePopulation(this,json);
            }
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: native research request envelope",error);}}
        NexusAcquisition acquisition=nexusAcquisition;
        if(acquisition!=null){try{org.json.JSONObject request=new org.json.JSONObject(json);
            if("nativeAcquisition".equals(request.optString("method"))&&"advance".equals(request.optString("operation")))return acquisition.advance(this,json);
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: native request envelope",error);}}
        return requestDirect(json);
    }
    /** Typed, read-only transport for an independent certificate or diagnosis.
     * Page boundaries do not alter the signed numeric representation. Neither
     * files, paths, callbacks nor general host requests can use this port. */
    public String verifyReviewRecord(byte[][] pages,int bytes,String sha256)throws IOException {
        final int page=32768;
        if(handle.get()==0||nexusLibrary==null||!nexusLibrary.isEmbedded()||canonicalActions!=null||
            nexusAcquisition!=null||nexusResearch!=null||portraitReference!=null)
            throw new IOException("E_PERMISSION: dedicated embedded review opening required");
        if(bytes<1||bytes>(64<<20)||pages==null||pages.length!=(bytes-1)/page+1||
            sha256==null||!sha256.matches("[0-9a-f]{64}"))
            throw new IOException("E_SCHEMA: invalid review transfer extent");
        for(byte[] block:pages)if(block==null||block.length!=page)
            throw new IOException("E_SCHEMA: incomplete review page");
        ForeignMemory.collect();
        NativeAcceleration.enterWorker();
        return verifyReviewRecord0(handle.get(),pages,bytes,sha256);
    }
    String requestDirect(String json) throws IOException {
        ForeignMemory.collect();
        NativeAcceleration.enterWorker();
        String result=request0(handle.get(), json);
        NexusCanonicalActions actions=canonicalActions;
        return actions==null?result:actions.complete(this,json,result);
    }
    boolean canRefreshCollectionAuthority(){return handle.get()!=0&&canonicalActions!=null;}
    org.json.JSONObject refreshCollectionAuthority()throws IOException {
        NexusCanonicalActions actions=canonicalActions;
        if(handle.get()==0||actions==null)throw new IOException("E_PERMISSION: current owner-granted authority snapshot capability required");
        return actions.refreshAssociationSnapshot();
    }
    /** The embedding owner binds its explicit single-authority grant once.
     * Subsequent unambiguous canonical conversation executes the real remote
     * transaction through that provider; no second local taxonomy is edited. */
    public synchronized void bindCanonicalAuthority(NexusCanonicalActions actions){
        if(actions!=null&&(nexusLibrary!=null||portraitReference!=null))throw new IllegalStateException("Canonical authority cannot be delegated through this session");
        canonicalActions=actions;
    }
    /** All admitted embedded packages share the host's read-only Library.
     * Binding is a trusted host action, independent of learning grants. The
     * embedding host owns the lifetime of the shared client. */
    public synchronized void bindNexusLibrary(NexusCorpusClient library)throws IOException {
        NexusCorpusClient.require(handle.get()!=0&&library!=null&&library.isEmbedded()&&canonicalActions==null&&portraitReference==null&&nexusResearch==null,"E_AUTHORITY: embedded read-only Library session required");
        library.capabilities();
        if(nexusLibrary==library)return;
        NexusCorpusClient.require(nexusLibrary==null,"E_CONFLICT: embedded Library session cannot be retargeted");
        try{
            if(new org.json.JSONObject(requestDirect("{\"method\":\"capabilities\"}")).optBoolean("compute"))
            {
                NexusLibraryPort port=new NexusLibraryPort(library);
                try{bindEmbeddedLibrary0(handle.get(),port);nexusPort=port;}
                catch(IOException|RuntimeException failure){port.close();throw failure;}
            }
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: native Library binding capabilities",error);}
        nexusLibrary=library;
    }
    boolean hasResearchWorkspace(){return handle.get()!=0&&nexusResearch!=null;}
    boolean hasPortraitReferenceWorkspace(){return handle.get()!=0&&portraitReference!=null;}
    PortraitReferenceWorkspace portraitReferenceWorkspace(){return portraitReference;}
    synchronized void bindPortraitReference(PortraitReferenceWorkspace review)throws IOException{
        NexusCorpusClient.require(handle.get()!=0&&review!=null&&portraitReference==null&&nexusResearch==null&&nexusLibrary==null&&canonicalActions==null&&nexusAcquisition==null,
            "E_PERMISSION: distinct independently authorized reviewer session required");
        portraitReference=review;
    }
    boolean hasEmbeddedLibrary(){return nexusLibrary!=null;}
    public NexusCorpusClient nexusLibrary()throws IOException {
        NexusCorpusClient library=nexusLibrary;
        NexusCorpusClient.require(handle.get()!=0&&library!=null,"E_UNAVAILABLE: no embedded Nexus Library bound");return library;
    }
    /** Supply the explicit partner and source-window grants once. Subsequent
     * native acquisition continuations enumerate metadata, renew exact grants
     * and bind the actual next originals automatically on this phone. */
    public void bindNexusAcquisition(NexusAcquisition acquisition){if(acquisition!=null&&portraitReference!=null)throw new IllegalStateException("Independent reviewer cannot be an acquisition producer");nexusAcquisition=acquisition;}
    boolean hasResearchCalibration(){NexusResearch research=nexusResearch;return handle.get()!=0&&research!=null&&research.hasCalibrationGrant();}
    public synchronized void bindResearchCalibration(NexusResearch.CalibrationGrant grant)throws IOException{
        NexusResearch research=nexusResearch;
        NexusCorpusClient.require(handle.get()!=0&&research!=null,"E_AUTHORITY: exact producer research workspace required");
        research.bindCalibrationGrant(grant);
    }
    org.json.JSONObject researchCalibrationCases(org.json.JSONObject selected)throws Exception{
        NexusResearch research=nexusResearch;
        NexusCorpusClient.require(handle.get()!=0&&research!=null,"E_AUTHORITY: exact producer research workspace required");
        return research.calibrationCases(this,selected);
    }
    org.json.JSONObject transferResearchCalibration(org.json.JSONObject selected)throws Exception{
        NexusResearch research=nexusResearch;
        NexusCorpusClient.require(handle.get()!=0&&research!=null,"E_AUTHORITY: exact producer research workspace required");
        return research.transferCalibration(this,selected);
    }
    /** Bind only the explicit host grant supplied by NexusResearch.open. */
    synchronized void bindNexusResearch(NexusResearch research)throws IOException{
        NexusCorpusClient.require(handle.get()!=0&&research!=null&&nexusResearch==null&&portraitReference==null&&
            research.bindsLibrary(nexusLibrary)&& (nexusLibrary==null||canonicalActions==null),
            "E_AUTHORITY: one exact research opening and matching embedded Library required");
        nexusResearch=research;
    }
    /** Persist only disposable compiled mechanisms after an authorized task;
     * invokes no model and never changes the Asterion revision. */
    public void retainCompiledMechanisms(){NativeAcceleration.saveWorkerCaches();}
    /** Worker-thread only. The caller must expose this as its approved asset.import capability.
     * A live Nexus grant is held until native construction returns; no library copy,
     * remote compute service, or credential transfer is involved. */
    public String requestNexusOriginal(android.content.Context context, String constructionJson,
            String expectedNexusPackage, String trustedNexusSigner, String expectedImportCapability,
            String nexusActionPayload, String evidenceObject) throws IOException {
        return NexusOriginalImport.construct(this,context,constructionJson,expectedNexusPackage,
                trustedNexusSigner,expectedImportCapability,nexusActionPayload,evidenceObject);
    }
    /** Capture one original selected through Android's granted document picker.
     * The bounded staging file exists only while nativeImport creates its real
     * immutable evidence file. Durable tasks retain that exact native source
     * through the existing journal before the host session can be closed. */
    public String importGrantedUri(android.content.Context context, android.net.Uri uri, long maximumBytes) throws IOException {
        return captureGrantedUri(context,uri,maximumBytes,null);
    }
    /** The selected content URI grants bytes only. The native runtime
     * admits the exact existing signed context lease and retains the actual
     * independent file without replacing the open production workspace. */
    public String attachGrantedUri(android.content.Context context,android.net.Uri uri,long maximumBytes,String receiverRevision)throws IOException{
        if(receiverRevision==null||receiverRevision.isEmpty())throw new IOException("E_STALE: receiving context revision is required");
        return captureGrantedUri(context,uri,maximumBytes,receiverRevision);
    }
    private String captureGrantedUri(android.content.Context context,android.net.Uri uri,long maximumBytes,String receiverRevision)throws IOException{
        if(uri==null||!"content".equals(uri.getScheme())||maximumBytes<=0)throw new IOException("E_PERMISSION: a bounded granted content URI is required");
        String mime=context.getContentResolver().getType(uri);if(mime==null)mime="application/octet-stream";
        String filename="Selected original";
        try(android.database.Cursor cursor=context.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(cursor!=null&&cursor.moveToFirst())filename=cursor.getString(0);
        }
        File temporary;
        try(java.io.InputStream input=context.getContentResolver().openInputStream(uri)){
            temporary=HostStaging.copy(context,input,maximumBytes,".input",null);
        }
        try{
            try{
                org.json.JSONObject envelope=new org.json.JSONObject().put("path",temporary.getCanonicalPath()).put("maximumBytes",maximumBytes);
                if(receiverRevision==null)envelope.put("method","nativeImport").put("filename",filename).put("mime",mime);
                else envelope.put("method","nativeContextAttach").put("expected",receiverRevision);
                return request(envelope.toString());
            }
            catch(org.json.JSONException error){throw new IOException("E_TYPE: original media input descriptor",error);}
        }finally{if(!temporary.delete())temporary.deleteOnExit();}
    }
    public int[] frame(int width, int height) throws IOException { return frame0(handle.get(), width, height); }
    /** Scoped view of an actual native object, including retained output views. */
    public int[] objectFrame(String request,int width,int height)throws IOException {
        return objectFrame0(handle.get(),request,width,height);
    }
    public byte[] range(String resource, long start, long end) throws IOException {
        return range0(handle.get(), resource, start, end);
    }
    public void cancel() {
        NexusAcquisition acquisition=nexusAcquisition;if(acquisition!=null)acquisition.cancel();
        NexusResearch research=nexusResearch;if(research!=null)research.cancel();
        NexusLibraryPort port=nexusPort;if(port!=null)port.cancel();
        long value=handle.get();if(value!=0)cancel0(value);
    }
    @Override public void close() {
        cancel();
        try{long value=handle.getAndSet(0);if(value!=0)close0(value);}
        finally{NexusLibraryPort port=nexusPort;if(port!=null)port.close();}
    }
    private static native void configureProcessMemory0(long maximumBytes) throws IOException;
    private static native long[] processMemoryUsage0()throws IOException;
    private static native long open0(String path, String options) throws IOException;
    private static native void bindEmbeddedLibrary0(long handle, NexusLibraryPort library) throws IOException;
    private static native String request0(long handle, String request) throws IOException;
    private static native String verifyReviewRecord0(long handle,byte[][] pages,int bytes,String digest)throws IOException;
    private static native int[] frame0(long handle, int width, int height) throws IOException;
    private static native int[] objectFrame0(long handle,String request,int width,int height) throws IOException;
    private static native byte[] range0(long handle, String name, long start, long end) throws IOException;
    private static native void cancel0(long handle);
    private static native void close0(long handle);
}
