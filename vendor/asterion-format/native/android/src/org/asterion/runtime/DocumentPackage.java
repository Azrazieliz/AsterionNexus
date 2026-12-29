package org.asterion.runtime;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import java.io.*;
import org.json.JSONObject;

/** Explicitly granted neutral-document opening; media originals use the
 * Library descriptor port instead of the neutral document spool. */
public final class DocumentPackage implements Closeable {
    private static final long DEFAULT_STAGING_BYTES=64L*1024*1024;
    private final NativePackage file;
    private final ParcelFileDescriptor descriptor;
    private final File staged;
    private DocumentPackage(NativePackage file, ParcelFileDescriptor descriptor, File staged) {
        this.file=file;this.descriptor=descriptor;this.staged=staged;
    }
    public NativePackage runtime() {return file;}
    public boolean usesStagedCopy() {return staged!=null;}
    /** Selecting a URI grants inspection only. */
    public static DocumentPackage open(Context context,Uri selected) throws IOException {
        return open(context,selected,false);
    }
    static DocumentPackage open(Context context,Uri selected,boolean wasm) throws IOException {
        return openBounded(context,selected,wasm?"{\"wasm\":true}":"{}",null,DEFAULT_STAGING_BYTES,null);
    }
    public static DocumentPackage openBounded(Context context,Uri selected,long maximumStagingBytes,CancellationSignal cancelled)throws IOException{
        return openBounded(context,selected,"{}",null,maximumStagingBytes,cancelled);
    }
    /** The trusted embedding host supplies explicit independent compute
     * grants. A read-only URI never grants file creation or owner editing. */
    public static DocumentPackage openEmbedded(Context context,Uri selected,String ownerOptions,NexusCorpusClient library,
            long maximumStagingBytes,CancellationSignal cancelled)throws IOException{
        NativePackage.checkEmbeddedOptions(ownerOptions,library);
        return openBounded(context,selected,ownerOptions,library,maximumStagingBytes,cancelled);
    }
    /** The embedding app has an exact persistent private Methodology file.
     * Keep its physical restart path available to the local task journal,
     * rather than using a short-lived descriptor alias. The Rust host
     * independently checks the exact whole-file SHA and K02 scope. */
    public static DocumentPackage openRetainedMethodology(File exact,String ownerOptions,NexusCorpusClient library,
                                                          CancellationSignal cancelled)throws IOException{
        NativePackage.checkEmbeddedOptions(ownerOptions,library);
        try{
            JSONObject owner=new JSONObject(ownerOptions);
            NexusCorpusClient.require((owner.optBoolean("preservedMethodologyLaboratory")||owner.optBoolean("preservedThemeWorkspace")||owner.optBoolean("preservedStyleWorkspace")||owner.optBoolean("preservedArtistWorkspace")||owner.optBoolean("preservedMotionWorkspace"))&&
                owner.optBoolean("compute")&&!owner.optBoolean("edit")&&!owner.has("signingKeyFile")&&
                owner.has("preservedBaselineSha256")&&exact.isFile()&&exact.equals(exact.getCanonicalFile()),
                "E_PERMISSION: exact retained read-only Methodology Laboratory required");
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: retained Methodology options",error);}
        if(cancelled!=null)cancelled.throwIfCanceled();
        NativePackage runtime=NativePackage.openEmbedded(exact,ownerOptions,library);
        try{if(cancelled!=null)cancelled.throwIfCanceled();return new DocumentPackage(runtime,null,null);}
        catch(RuntimeException failure){runtime.close();throw failure;}
    }
    /** Exact preserved Executable for native ordinary output-retention
     * checkpoints. A durable journal needs the real persistent path, not a
     * process-specific descriptor alias. No edit or learning authority. */
    public static DocumentPackage openRetainedExecutable(File exact,String ownerOptions,NexusCorpusClient library,
                                                          CancellationSignal cancelled)throws IOException{
        NativePackage.checkEmbeddedOptions(ownerOptions,library);
        try{
            JSONObject owner=new JSONObject(ownerOptions);
            JSONObject tasks=owner.getJSONObject("taskRuntime");
            NexusCorpusClient.require(owner.optBoolean("preservedExecutableRetention")&&
                owner.optBoolean("compute")&&!owner.optBoolean("edit")&&!owner.has("signingKeyFile")&&
                owner.has("preservedBaselineSha256")&&tasks.optBoolean("directRetention")&&
                !tasks.has("directExperience")&&!tasks.has("experienceGrant")&&
                exact.isFile()&&exact.equals(exact.getCanonicalFile()),"E_PERMISSION: exact retained read-only Executable required");
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: retained Executable options",error);}
        if(cancelled!=null)cancelled.throwIfCanceled();
        NativePackage runtime=NativePackage.openEmbedded(exact,ownerOptions,library);
        try{if(cancelled!=null)cancelled.throwIfCanceled();return new DocumentPackage(runtime,null,null);}
        catch(RuntimeException failure){runtime.close();throw failure;}
    }

    private static DocumentPackage openBounded(Context context,Uri selected,String options,NexusCorpusClient library,
            long maximumStagingBytes,CancellationSignal cancelled)throws IOException{
        NexusCorpusClient.require(selected!=null&&"content".equals(selected.getScheme())&&maximumStagingBytes>0,
            "E_PERMISSION: bounded granted neutral document URI required");
        try{
            JSONObject owner=new JSONObject(options);
            NexusCorpusClient.require(!owner.optBoolean("edit")&&!owner.has("create")&&!owner.has("signingKeyFile"),
                "E_PERMISSION: read-only document cannot grant native file mutation");
        }catch(org.json.JSONException error){throw new IOException("E_SCHEMA: neutral document options",error);}
        if(cancelled!=null)cancelled.throwIfCanceled();
        ContentResolver resolver=context.getContentResolver();
        ParcelFileDescriptor fd=resolver.openFileDescriptor(selected,"r",cancelled);
        if(fd==null)throw new FileNotFoundException("Document unavailable");
        try {
            boolean regular=false;
            try {regular=OsConstants.S_ISREG(Os.fstat(fd.getFileDescriptor()).st_mode);}
            catch(android.system.ErrnoException ignored) { /* Provider may expose a pipe. */ }
            if(regular){
                NativePackage file=null;
                try {
                    file=NativePackage.openDescriptor(fd.getFd(),options);
                    if(library!=null)file.bindNexusLibrary(library);
                    return new DocumentPackage(file,fd,null);
                }catch(IOException|RuntimeException direct){
                    if(file!=null){file.close();throw direct;}
                    String diagnostic=direct.getMessage();
                    if(!(direct instanceof IOException)||diagnostic!=null&&(diagnostic.startsWith("E_")||diagnostic.contains("file is not a database")))throw direct;
                }
            }
            File tmp;
            try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)){
                tmp=HostStaging.copy(context,in,maximumStagingBytes,".pkg",
                    cancelled==null?null:cancelled::throwIfCanceled);
            }
            NativePackage runtime=null;boolean opened=false;
            try {
                runtime=new NativePackage(tmp,options);
                if(library!=null)runtime.bindNexusLibrary(library);
                opened=true;return new DocumentPackage(runtime,null,tmp);
            } finally {if(!opened){if(runtime!=null)runtime.close();tmp.delete();}}
        } catch(IOException | RuntimeException error){fd.close();throw error;}
    }
    @Override public void close() throws IOException {
        try {file.close();} finally {try {if(descriptor!=null)descriptor.close();}finally {if(staged!=null)staged.delete();}}
    }
}
