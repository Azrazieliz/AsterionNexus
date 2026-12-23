package org.asterion.runtime;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Debug;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future on-device acceptance instrument for the existing embedded native
 * view. It is test source, not a new host application or runtime service.
 * A separately authorized host binds the real package, visible PackageView,
 * instrumentation, frozen plan and disposable evidence directory. No test,
 * demonstration, build or device action occurs merely because source exists.
 */
public final class AndroidProductProbe implements AutoCloseable,PackageView.FrameObserver {
    private static final Set<String> READS=new HashSet<>(Arrays.asList("capabilities","inspect","viewState",
        "derivativeDescribe","derivativeSelect","derivativeValidate","mediaInfo","mediaWaveform","nativeQuery","resourceInfo","nativeText"));
    private final Instrumentation instrumentation;
    private final NativePackage file;
    private final PackageView view;
    private final File outputRoot;
    private final long maximumPixels,maximumBytes,wallMilliseconds;
    private final int maximumSteps,maximumTreeBytes;
    private final boolean interaction;
    private final Object frameLock=new Object();
    private long generation,drawnAt,peakNative,peakJava,peakPss,samples,admittedLimit,admittedPeak;
    private JSONObject frame,retainedWaveform;
    private long retainedWaveformSerial;
    private String failure;
    private volatile boolean closed;
    private long written;

    public AndroidProductProbe(Instrumentation instrumentation,NativePackage file,PackageView view,
            File outputRoot,JSONObject hostGrant) throws Exception {
        if(!hostGrant.optBoolean("productExecution")||!hostGrant.optBoolean("independentEvaluation"))
            throw new IOException("E_PERMISSION: device acceptance belongs to the separately authorized execution phase");
        if(Looper.myLooper()==Looper.getMainLooper())throw new IOException("E_THREAD: device trials require their bounded worker thread");
        this.instrumentation=instrumentation;this.file=file;this.view=view;this.outputRoot=outputRoot.getCanonicalFile();
        if(!this.outputRoot.isDirectory()||!this.outputRoot.equals(outputRoot.getAbsoluteFile()))throw new IOException("E_PATH: exact host evidence directory required");
        maximumPixels=positive(hostGrant,"maximumPixels");maximumBytes=positive(hostGrant,"maximumBytes");
        wallMilliseconds=positive(hostGrant,"wallMilliseconds");maximumSteps=Math.toIntExact(positive(hostGrant,"maximumSteps"));
        maximumTreeBytes=Math.toIntExact(positive(hostGrant,"maximumTreeBytes"));interaction=hostGrant.optBoolean("interaction");
        if(maximumPixels>Integer.MAX_VALUE/4||maximumTreeBytes>maximumBytes||wallMilliseconds>86_400_000)
            throw new IOException("E_RESOURCE_EXHAUSTED: device observation allocation");
        main(()->view.setFrameObserver(this),deadline());
    }
    private static long positive(JSONObject value,String name) throws Exception {
        Object raw=value.get(name);if(!(raw instanceof Integer||raw instanceof Long)||((Number)raw).longValue()<=0)
            throw new IOException("E_TYPE: explicit positive device grant "+name);return ((Number)raw).longValue();
    }
    private long deadline(){return SystemClock.elapsedRealtime()+wallMilliseconds;}
    private void check(long deadline) throws IOException {
        if(closed||Thread.currentThread().isInterrupted()){file.cancel();throw new IOException("E_CANCELLED: device acceptance");}
        if(SystemClock.elapsedRealtime()>=deadline){file.cancel();throw new IOException("E_RESOURCE_EXHAUSTED: device wall grant");}
    }
    private void main(Runnable action,long deadline) throws Exception {
        check(deadline);CountDownLatch done=new CountDownLatch(1);final Throwable[] error=new Throwable[1];
        AtomicBoolean active=new AtomicBoolean(true);
        new android.os.Handler(Looper.getMainLooper()).post(()->{try{
            if(active.get()&&!closed&&SystemClock.elapsedRealtime()<deadline)action.run();
            else error[0]=new IOException("E_CANCELLED: expired UI step was not applied");
        }catch(Throwable problem){error[0]=problem;}finally{done.countDown();}});
        if(!done.await(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS)){
            active.set(false);file.cancel();throw new IOException("E_PENDING: Android UI action did not finish");
        }
        if(error[0]!=null)throw new IOException("E_DEVICE: actual view operation failed",error[0]);check(deadline);
    }
    @Override public void drawn(long next,String state,String tree,String audio,int width,int height){
        synchronized(frameLock){
            if(closed)return;
            try{
                if(state.length()>maximumTreeBytes||tree.length()>maximumTreeBytes||audio.length()>maximumTreeBytes)
                    throw new IOException("E_RESOURCE_EXHAUSTED: drawn native context exceeds the device grant");
                frame=new JSONObject().put("generation",next).put("width",width).put("height",height)
                    .put("nativeState",new JSONObject(state)).put("nativeTree",new JSONObject(tree)).put("audio",new JSONObject(audio));
                generation=next;drawnAt=SystemClock.elapsedRealtimeNanos();
            }catch(Exception error){failure=String.valueOf(error.getMessage());}
            frameLock.notifyAll();
        }
    }
    @Override public void failed(String reason){synchronized(frameLock){failure=reason;frameLock.notifyAll();}}
    @Override public void retainedWaveformPlayback(String actualCounters){
        synchronized(frameLock){
            if(closed)return;
            try{
                if(actualCounters.length()>maximumTreeBytes)throw new IOException("E_RESOURCE_EXHAUSTED: retained waveform witness");
                retainedWaveform=new JSONObject(actualCounters);retainedWaveformSerial++;
            }catch(Exception error){failure=String.valueOf(error.getMessage());}
            frameLock.notifyAll();
        }
    }
    private JSONObject awaitRetainedWaveform(long after,JSONObject source,JSONObject selection,long deadline)throws Exception{
        JSONObject request=source.getJSONObject("request"),measured=source.getJSONObject("result");
        long index=selection.getLong("bin");JSONArray bins=measured.getJSONArray("bins");JSONObject bin=null;
        if(!"mediaWaveform".equals(request.getString("method"))||!request.getString("revision").equals(measured.getString("revision"))
            ||!request.getString("object").equals(measured.getString("object"))||bins.length()>4096)
            throw new IOException("E_INTEGRITY: waveform trial lacks an exact pinned PCM observation");
        for(int i=0;i<bins.length();i++){JSONObject row=bins.getJSONObject(i);
            if(row.getLong("index")==index){if(bin!=null)throw new IOException("E_AMBIGUOUS: actual measured waveform bin");bin=row;}
        }
        if(bin==null)throw new IOException("E_UNAVAILABLE: observed waveform page does not contain this bin");
        synchronized(frameLock){
            while(retainedWaveformSerial<=after||retainedWaveform==null){
                check(deadline);if(failure!=null)throw new IOException(failure);
                frameLock.wait(Math.min(100,Math.max(1,deadline-SystemClock.elapsedRealtime())));
            }
            if(failure!=null)throw new IOException(failure);
            JSONObject actual=retainedWaveform;long first=bin.getLong("startFrame"),end=bin.getLong("endFrame");
            if(!"asterion.retained-waveform-seek/1".equals(actual.getString("schema"))||
                !request.getString("namespace").equals(actual.getString("namespace"))||
                !measured.getString("revision").equals(actual.getString("revision"))||
                !measured.getString("object").equals(actual.getString("object"))||!measured.getString("resource").equals(actual.getString("resource"))||
                actual.getInt("sampleRate")!=measured.getInt("sampleRate")||actual.getInt("channels")!=measured.getInt("channels")||
                actual.getLong("bin")!=index||actual.getLong("selectedStartFrame")!=first||actual.getLong("selectedEndFrame")!=end||
                actual.getLong("originFrame")!=first||actual.getLong("firstSubmittedSourceFrame")!=first||
                actual.getLong("submittedFrames")<=0||actual.getLong("playbackHeadFrames")<=0||actual.getBoolean("audibleQualityObserved"))
                throw new IOException("E_OBSERVATION: retained output did not submit and play from the independently measured native bin");
            return new JSONObject(actual.toString()).put("observationSerial",retainedWaveformSerial);
        }
    }
    private JSONObject awaitFrame(long after,long deadline) throws Exception {
        synchronized(frameLock){
            while(generation<=after||frame==null){check(deadline);if(failure!=null)throw new IOException(failure);
                frameLock.wait(Math.min(100,Math.max(1,deadline-SystemClock.elapsedRealtime())));sampleResources();}
            if(failure!=null)throw new IOException(failure);
            return new JSONObject(frame.toString()).put("drawnAtElapsedNanoseconds",drawnAt);
        }
    }
    private synchronized void sampleResources()throws IOException{
        Runtime runtime=Runtime.getRuntime();Debug.MemoryInfo memory=new Debug.MemoryInfo();Debug.getMemoryInfo(memory);
        peakNative=Math.max(peakNative,Debug.getNativeHeapAllocatedSize());peakJava=Math.max(peakJava,runtime.totalMemory()-runtime.freeMemory());
        peakPss=Math.max(peakPss,Math.multiplyExact((long)memory.getTotalPss(),1024));
        long[] admission=NativePackage.processMemoryUsage();
        if(admission.length!=3||admission[0]<=0||admission[1]<0||admission[2]<admission[1]||admission[2]>admission[0]||
            (admittedLimit!=0&&admittedLimit!=admission[0])||admission[2]<admittedPeak)
            throw new IOException("E_INTEGRITY: active Android process admission receipt");
        admittedLimit=admission[0];admittedPeak=admission[2];samples++;
    }
    private static String hex(byte[] bytes){StringBuilder value=new StringBuilder(bytes.length*2);for(byte b:bytes)value.append(String.format(java.util.Locale.ROOT,"%02x",b&255));return value.toString();}
    private static String hash(String value) throws Exception {return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
    private Object pointer(Object value,String pointer) throws Exception {
        if(pointer.isEmpty())return value;if(!pointer.startsWith("/"))throw new IOException("E_TYPE: exact native observation pointer");
        for(String raw:pointer.substring(1).split("/",-1)){
            for(int i=0;i<raw.length();i++)if(raw.charAt(i)=='~'){if(++i>=raw.length()||(raw.charAt(i)!='0'&&raw.charAt(i)!='1'))throw new IOException("E_TYPE: malformed pointer escape");}
            String key=raw.replace("~1","/").replace("~0","~");
            if(value instanceof JSONObject)value=((JSONObject)value).get(key);
            else if(value instanceof JSONArray&&key.matches("0|[1-9][0-9]*"))value=((JSONArray)value).get(Integer.parseInt(key));
            else throw new IOException("E_UNAVAILABLE: observed native field "+pointer);
        }return value;
    }
    private void require(JSONObject observation,JSONArray predicates) throws Exception {
        if(predicates==null)return;if(predicates.length()>maximumSteps*32L)throw new IOException("E_RESOURCE_EXHAUSTED: device predicate allocation");
        for(int i=0;i<predicates.length();i++){
            JSONObject row=predicates.getJSONObject(i);Object actual=pointer(observation,row.getString("pointer"));Object expected=row.get("equals");
            if(!NexusAssetReceiver.canonical(actual).equals(NexusAssetReceiver.canonical(expected)))
                throw new IOException("E_OBSERVATION: native device predicate differed at "+row.getString("pointer"));
        }
    }
    private void activate(JSONObject selected,long deadline) throws Exception {
        if(!interaction)throw new IOException("E_PERMISSION: device interaction is not in this frozen host grant");
        String label=selected.getString("label"),role=selected.getString("role");int index=-1;
        synchronized(frameLock){
            JSONArray nodes=frame.getJSONObject("nativeTree").getJSONArray("nodes");
            for(int i=0;i<nodes.length();i++){JSONObject node=nodes.getJSONObject(i);
                if(node.optString("label").equals(label)&&node.optString("role").equals(role)&&node.optBoolean("actionable")){
                    if(index!=-1)throw new IOException("E_AMBIGUOUS: more than one actual native control matches this selector");index=i;
                }
            }
        }
        if(index<0)throw new IOException("E_UNAVAILABLE: actual actionable native control");
        final int nativeIndex=index;final boolean[] accepted={false};
        main(()->{AccessibilityNodeProvider provider=view.getAccessibilityNodeProvider();AccessibilityNodeInfo node=provider.createAccessibilityNodeInfo(nativeIndex+1);
            try{if(node!=null&&node.isVisibleToUser()&&node.isClickable()&&node.getText()!=null&&label.contentEquals(node.getText()))
                accepted[0]=provider.performAction(nativeIndex+1,AccessibilityNodeInfo.ACTION_CLICK,new Bundle());
            }finally{if(node!=null)node.recycle();}},deadline);
        if(!accepted[0])throw new IOException("E_DEVICE: native accessibility action was not accepted");
    }
    private void touch(JSONObject step,long deadline) throws Exception {
        if(!interaction)throw new IOException("E_PERMISSION: device pointer interaction is not granted");
        final int x=step.getInt("x"),y=step.getInt("y"),fromX=step.optInt("fromX",x),fromY=step.optInt("fromY",y);
        main(()->{
            if(Math.min(Math.min(x,y),Math.min(fromX,fromY))<0||x>=view.getWidth()||fromX>=view.getWidth()||y>=view.getHeight()||fromY>=view.getHeight())
                throw new IllegalArgumentException("Actual pointer is outside the visible native view");
            long now=SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,fromX,fromY,0);
            MotionEvent up=MotionEvent.obtain(now,now+1,MotionEvent.ACTION_UP,x,y,0);
            try{view.dispatchTouchEvent(down);view.dispatchTouchEvent(up);}finally{down.recycle();up.recycle();}
        },deadline);
    }
    // The passage picker uses one View.setLabelFor relationship. Use the
    // platform's single-label API for this exact legacy relation (API 17+),
    // rather than depending on newer multiple-label flags or nearby text.
    @SuppressWarnings("deprecation")
    private static boolean ownsLabel(AccessibilityNodeInfo field,String label,String packageName){
        if(!field.isEnabled()||!field.isEditable()||!packageName.contentEquals(String.valueOf(field.getPackageName())))return false;
        AccessibilityNodeInfo labelNode=field.getLabeledBy();
        if(labelNode==null)return false;
        try{
            return labelNode.isVisibleToUser()&&labelNode.getWindowId()==field.getWindowId()
                &&packageName.contentEquals(String.valueOf(labelNode.getPackageName()))
                &&labelNode.getText()!=null&&label.contentEquals(labelNode.getText());
        }finally{labelNode.recycle();}
    }
    private void dialog(JSONObject step,long deadline) throws Exception {
        if(!interaction)throw new IOException("E_PERMISSION: actual dialog interaction is not granted");
        String label=step.getString("label"),type=step.getString("className"),kind=step.getString("kind");
        boolean byRelationship=step.has("labelSource");
        if(byRelationship&&(!"labeledBy".equals(step.getString("labelSource"))||
            !"dialogText".equals(kind)||!"android.widget.EditText".equals(type)||label.isEmpty()
            ||label.length()>maximumTreeBytes))throw new IOException("E_TYPE: exact accessibility-labeled EditText selector");
        String packageName=view.getContext().getPackageName();
        AccessibilityNodeInfo root=instrumentation.getUiAutomation().getRootInActiveWindow();
        if(root==null)throw new IOException("E_UNAVAILABLE: active Android dialog");
        ArrayList<AccessibilityNodeInfo> pending=new ArrayList<>();pending.add(root);AccessibilityNodeInfo selected=null;
        int visited=0;
        try{
            if(byRelationship&&!packageName.contentEquals(String.valueOf(root.getPackageName())))
                throw new IOException("E_PERMISSION: active window is not the bound package's dialog");
            for(int index=0;index<pending.size();index++){
                check(deadline);AccessibilityNodeInfo node=pending.get(index);if(++visited>maximumSteps*64L)throw new IOException("E_RESOURCE_EXHAUSTED: actual accessibility traversal");
                if(node.isVisibleToUser()&&node.getClassName()!=null&&type.contentEquals(node.getClassName())){
                    boolean matches=byRelationship?node.getWindowId()==root.getWindowId()&&ownsLabel(node,label,packageName):
                        label.equals(String.valueOf(node.getText()))||label.equals(String.valueOf(node.getContentDescription()));
                    if(matches){
                        if(selected!=null)throw new IOException("E_AMBIGUOUS: dialog selector identifies several real controls");selected=node;
                    }
                }
                for(int child=0;child<node.getChildCount();child++){AccessibilityNodeInfo value=node.getChild(child);if(value!=null)pending.add(value);}
            }
            if(selected==null)throw new IOException("E_UNAVAILABLE: actual dialog control");Bundle arguments=new Bundle();int action;
            if("dialogText".equals(kind)){action=AccessibilityNodeInfo.ACTION_SET_TEXT;
                String text=step.getString("text");if(text.length()>maximumTreeBytes)throw new IOException("E_RESOURCE_EXHAUSTED: dialog text grant");
                arguments.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,text);
            }else action=AccessibilityNodeInfo.ACTION_CLICK;
            check(deadline);
            if(!selected.performAction(action,arguments))throw new IOException("E_DEVICE: actual dialog action rejected");
        }finally{for(AccessibilityNodeInfo node:pending)node.recycle();}
    }
    private JSONObject capture(String identity,long deadline) throws Exception {
        check(deadline);DisplayMetrics dimensions=new DisplayMetrics();
        ((android.view.WindowManager)view.getContext().getSystemService(android.content.Context.WINDOW_SERVICE)).getDefaultDisplay().getRealMetrics(dimensions);
        if((long)dimensions.widthPixels*dimensions.heightPixels>maximumPixels)throw new IOException("E_RESOURCE_EXHAUSTED: actual device screen extent");
        Bitmap screenshot=instrumentation.getUiAutomation().takeScreenshot();if(screenshot==null)throw new IOException("E_UNAVAILABLE: actual Android screen capture");
        File temporary=File.createTempFile("native-device-",".png",outputRoot);boolean retained=false;
        try{
            if((long)screenshot.getWidth()*screenshot.getHeight()>maximumPixels)throw new IOException("E_RESOURCE_EXHAUSTED: device dimensions changed during capture");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");final long[] count={0};
            try(FileOutputStream fileOutput=new FileOutputStream(temporary)){
                OutputStream bounded=new FilterOutputStream(new DigestOutputStream(fileOutput,digest)){
                    @Override public void write(byte[] bytes,int offset,int length) throws IOException {if(length<0||count[0]>maximumBytes-written-length)throw new IOException("E_RESOURCE_EXHAUSTED: device output bytes");out.write(bytes,offset,length);count[0]+=length;}
                    @Override public void write(int value) throws IOException {if(count[0]>=maximumBytes-written)throw new IOException("E_RESOURCE_EXHAUSTED: device output bytes");out.write(value);count[0]++;}
                };
                if(!screenshot.compress(Bitmap.CompressFormat.PNG,100,bounded))throw new IOException("E_CODEC: actual screen PNG capture");bounded.flush();fileOutput.getFD().sync();
            }
            written+=count[0];String sha=hex(digest.digest());File target=new File(outputRoot,"screen-"+sha+".png");
            if(target.exists()){
                if(!target.isFile()||target.length()!=count[0]||!target.getCanonicalFile().equals(target.getAbsoluteFile()))throw new IOException("E_INTEGRITY: retained actual capture identity");
                MessageDigest previous=MessageDigest.getInstance("SHA-256");long read=0;
                try(FileInputStream source=new FileInputStream(target)){byte[] block=new byte[65536];int size;
                    while((size=source.read(block))!=-1){check(deadline);read+=size;if(read>count[0])throw new IOException("E_INTEGRITY: retained capture grew");previous.update(block,0,size);}}
                if(read!=count[0]||!hex(previous.digest()).equals(sha))throw new IOException("E_INTEGRITY: retained capture differs from its actual hash");
                if(!temporary.delete())throw new IOException("E_IO: temporary duplicate capture cleanup");
            }else if(!temporary.renameTo(target))throw new IOException("E_IO: durable actual screen capture");retained=true;
            final Rect[] rect={new Rect()};main(()->view.getGlobalVisibleRect(rect[0]),deadline);
            return new JSONObject().put("id",identity).put("mediaType","image/png").put("sha256",sha).put("bytes",count[0]).put("file",target.getName())
                .put("width",screenshot.getWidth()).put("height",screenshot.getHeight()).put("nativeViewBounds",new JSONArray(new int[]{rect[0].left,rect[0].top,rect[0].right,rect[0].bottom}))
                .put("scope","actual Android screen including visible native view and dialogs");
        }finally{screenshot.recycle();if(!retained)temporary.delete();}
    }
    // Only a protected native D29 allocation may request this live cross-check.
    // Neither expected digests nor the external preflight enter this observer.
    private String physicalSerialDigest(long limit)throws Exception{
        for(String command:new String[]{"getprop ro.serialno","getprop ro.boot.serialno"}){
            check(limit);byte[] value=new byte[260];int used=0;
            try(java.io.InputStream in=new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                    instrumentation.getUiAutomation().executeShellCommand(command))){
                for(int n;(n=in.read(value,used,value.length-used))!=-1;){
                    check(limit);used+=n;
                    if(used==value.length)throw new IOException("E_RESOURCE_EXHAUSTED: D29 hardware identity extent");
                }
            }
            String serial=new String(value,0,used,StandardCharsets.UTF_8).trim();Arrays.fill(value,(byte)0);
            if(serial.isEmpty())continue;
            if(serial.length()>256||"unknown".equalsIgnoreCase(serial))break;
            return hash("ASTERION/D29/physical-serial-v1\0"+serial);
        }
        throw new IOException("E_UNAVAILABLE: D29 physical hardware identity");
    }
    private String digestInstalled(java.io.InputStream input,long extent,long cap,long limit,byte[] retained)throws Exception{
        if(extent<=0||extent>cap||(retained!=null&&retained.length!=extent))
            throw new IOException("E_RESOURCE_EXHAUSTED: D29 installed member extent");
        MessageDigest digest=MessageDigest.getInstance("SHA-256");byte[] block=new byte[65536];long offset=0;
        while(offset<extent){
            check(limit);int n=input.read(block,0,(int)Math.min(extent-offset,block.length));
            if(n<=0)throw new IOException("E_INTEGRITY: truncated D29 installed member");
            if(retained!=null)System.arraycopy(block,0,retained,(int)offset,n);
            digest.update(block,0,n);offset+=n;
        }
        if(input.read()!=-1)throw new IOException("E_INTEGRITY: D29 installed member grew");
        return hex(digest.digest());
    }
    private void observeD29Build(JSONObject device,long limit)throws Exception{
        android.content.Context context=instrumentation.getTargetContext();
        String host=context.getPackageName(),source=context.getApplicationInfo().sourceDir;
        String[] abis=android.os.Build.SUPPORTED_ABIS;
        if(!"SM-S948B".equals(android.os.Build.MODEL)||abis.length==0||!"arm64-v8a".equals(abis[0])||
                !android.os.Process.is64Bit()||!host.equals(view.getContext().getPackageName())||
                !source.equals(view.getContext().getApplicationInfo().sourceDir))
            throw new IOException("E_EVIDENCE: exact Samsung native target and visible host required");
        File apk=new File(source);
        if(!"base.apk".equals(apk.getName())||!apk.isFile()||!apk.getAbsoluteFile().equals(apk.getCanonicalFile()))
            throw new IOException("E_EVIDENCE: installed base APK required");
        android.system.StructStat before=android.system.Os.stat(source);
        device.put("targetProfile","SM-S948B-native").put("android",android.os.Build.VERSION.RELEASE).put("abi",abis[0])
            .put("package",host).put("deviceSerialSha256",physicalSerialDigest(limit));
        try(FileInputStream input=new FileInputStream(apk)){
            device.put("installedApkSha256",digestInstalled(input,before.st_size,2L<<30,limit,null));
        }
        try(java.util.zip.ZipFile installed=new java.util.zip.ZipFile(apk)){
            java.util.zip.ZipEntry receipt=installed.getEntry("assets/asterion/native-build-receipt.json");
            java.util.zip.ZipEntry library=installed.getEntry("lib/arm64-v8a/libasterion_store.so");
            if(receipt==null||library==null||receipt.getSize()<=0||receipt.getSize()>256*1024)
                throw new IOException("E_EVIDENCE: D29 receipt and ARM64 library required in that same APK");
            byte[] data=new byte[(int)receipt.getSize()];
            try(java.io.InputStream input=installed.getInputStream(receipt)){
                device.put("embeddedBuildReceiptSha256",digestInstalled(input,data.length,256L<<10,limit,data));
            }
            JSONObject build=new JSONObject(new String(data,StandardCharsets.UTF_8)),pin=build.getJSONObject("sourceCheckpoint");
            if(!"asterion.phone-native-build/1".equals(build.getString("schema"))||build.getBoolean("qualificationFixtures"))
                throw new IOException("E_EVIDENCE: production D29 runtime required");
            device.put("declaredRuntimePin",pin.getString("commit")).put("sourceGitTree",pin.getString("gitTree"));
            try(java.io.InputStream input=installed.getInputStream(library)){
                device.put("nativeLibrarySha256",digestInstalled(input,library.getSize(),256L<<20,limit,null))
                    .put("nativeLibraryBytes",library.getSize());
            }
        }
        android.system.StructStat after=android.system.Os.stat(source);
        if(before.st_dev!=after.st_dev||before.st_ino!=after.st_ino||before.st_size!=after.st_size||before.st_mtime!=after.st_mtime||
                !context.getPackageManager().getApplicationInfo(host,0).sourceDir.equals(source))
            throw new IOException("E_STALE: D29 installed host changed during observation");
        check(limit);
    }
    /** Actual frame/screen evidence for a separately authorized human review.
     * The owner-review surface supplies no answers to this observer. A neutral
     * conventional dialog is captured by the same real device instrument as
     * the embedded native surface; neither can replace bytes with a mock image.
     */
    JSONObject reviewPresentation(String slot,String mode,long visibleSince,JSONArray artifacts,boolean physicalD29) throws Exception {
        long limit=deadline();check(limit);
        if(!"native".equals(mode)&&!"conventional".equals(mode))throw new IOException("E_TYPE: actual review presentation mode");
        JSONObject before=null,drawn=null;
        if("native".equals(mode)){before=new JSONObject(file.request("{\"method\":\"capabilities\"}"));drawn=awaitFrame(-1,limit);}
        JSONObject device=new JSONObject().put("manufacturer",android.os.Build.MANUFACTURER).put("model",android.os.Build.MODEL)
            .put("fingerprint",android.os.Build.FINGERPRINT).put("sdk",android.os.Build.VERSION.SDK_INT)
            .put("densityDpi",view.getResources().getDisplayMetrics().densityDpi).put("fontScale",view.getResources().getConfiguration().fontScale);
        if(physicalD29){
            if(!"native".equals(mode))throw new IOException("E_EVIDENCE: D29 requires actual native inspection");
            observeD29Build(device,limit);
        }
        JSONObject result=new JSONObject().put("schema","asterion.actual-review-presentation/1").put("slot",slot).put("mode",mode)
            .put("device",device).put("screen",capture(slot,limit)).put("visibleNanoseconds",SystemClock.elapsedRealtimeNanos()-visibleSince)
            .put("producerIdentityShown",!"conventional".equals(mode));
        if("native".equals(mode)){
            JSONObject after=new JSONObject(file.request("{\"method\":\"capabilities\"}"));
            if(!before.getString("namespace").equals(after.getString("namespace"))||!before.getString("revision").equals(after.getString("revision")))
                throw new IOException("E_STALE: native review subject changed during its actual screen observation");
            result.put("nativePin",before).put("drawn",drawn);
        }else result.put("artifacts",artifacts);
        // A retained review never refers to an uncommitted screen name after
        // a device restart. Actual screen bytes were already fsynced above.
        java.io.FileDescriptor directory=android.system.Os.open(outputRoot.getAbsolutePath(),android.system.OsConstants.O_RDONLY|android.system.OsConstants.O_DIRECTORY,0);
        try{android.system.Os.fsync(directory);}finally{android.system.Os.close(directory);}
        sampleResources();return result;
    }
    public JSONObject run(String frozenPlan,String expectedSha256) throws Exception {
        if(!hash(frozenPlan).equals(expectedSha256))throw new IOException("E_INTEGRITY: frozen device plan changed");
        if(frozenPlan.getBytes(StandardCharsets.UTF_8).length>maximumTreeBytes)throw new IOException("E_RESOURCE_EXHAUSTED: frozen device plan bytes");
        JSONObject plan=new JSONObject(frozenPlan);if(!"asterion.android-product-trial/1".equals(plan.getString("schema")))throw new IOException("E_TYPE: frozen Android native trial");
        JSONArray steps=plan.getJSONArray("steps");if(steps.length()==0||steps.length()>maximumSteps)throw new IOException("E_RESOURCE_EXHAUSTED: actual device steps");
        JSONObject capabilities=new JSONObject(file.request("{\"method\":\"capabilities\"}"));
        if(!capabilities.getString("namespace").equals(plan.getString("namespace"))||!capabilities.getString("revision").equals(plan.getString("revision")))throw new IOException("E_STALE: actual device candidate differs");
        long deadline=deadline(),start=SystemClock.elapsedRealtimeNanos(),cpu=android.os.Process.getElapsedCpuTime();JSONArray observations=new JSONArray();
        JSONObject actual=awaitFrame(0,deadline);sampleResources();long afterWaveform;
        synchronized(frameLock){afterWaveform=retainedWaveformSerial;}
        java.util.Map<String,JSONObject> waveformSources=new java.util.HashMap<>();
        java.util.Map<String,Integer> seeks=new java.util.HashMap<>(),plays=new java.util.HashMap<>();
        java.util.Map<String,Long> playFloors=new java.util.HashMap<>();
        for(int index=0;index<steps.length();index++){
            check(deadline);JSONObject step=steps.getJSONObject(index);require(actual,step.optJSONArray("before"));long previous;
            synchronized(frameLock){previous=generation;failure=null;}
            String kind=step.getString("kind");JSONObject returned=new JSONObject();
            switch(kind){
                case "capture":main(view::refresh,deadline);break;
                case "activate":activate(step,deadline);break;
                case "touch":touch(step,deadline);break;
                case "dialogText":case "dialogClick":{
                    long waveformBeforeControl;
                    synchronized(frameLock){waveformBeforeControl=retainedWaveformSerial;}
                    dialog(step,deadline);
                    if(kind.equals("dialogClick")&&"android.widget.Button".equals(step.getString("className"))){
                        String label=step.getString("label"),id=step.getString("id");
                        if("Seek to selected waveform bin".equals(label))seeks.put(id,index);
                        if("Play".equals(label)){plays.put(id,index);playFloors.put(id,waveformBeforeControl);}
                    }
                    break;
                }
                case "retainedWaveform":{
                    JSONObject source=waveformSources.get(step.getString("waveformStep"));
                    Integer seek=seeks.get(step.getString("seekStep")),play=plays.get(step.getString("playStep"));
                    if(source==null||seek==null||play==null||source.getInt("index")>=seek||seek>=play)
                        throw new IOException("E_PERMISSION: waveform witness needs the actual PCM read, retained seek and Play controls");
                    returned=awaitRetainedWaveform(Math.max(afterWaveform,playFloors.get(step.getString("playStep"))),source,step,deadline);afterWaveform=returned.getLong("observationSerial");break;
                }
                case "cancel":if(!interaction)throw new IOException("E_PERMISSION: device interruption not granted");file.cancel();break;
                case "query":{
                    JSONObject request=step.getJSONObject("request");if(!READS.contains(request.getString("method")))throw new IOException("E_PERMISSION: a device observation cannot grant another native effect");
                    returned=new JSONObject(file.request(request.toString()));
                    if("mediaWaveform".equals(request.getString("method")))waveformSources.put(step.getString("id"),
                        new JSONObject().put("request",request).put("result",returned).put("index",index));
                    break;
                }
                default:throw new IOException("E_TYPE: actual device trial action");
            }
            if(step.optBoolean("waitForFrame",kind.equals("capture")||kind.equals("activate")||kind.equals("touch")))actual=awaitFrame(previous,deadline);
            else actual=awaitFrame(-1,deadline);
            JSONObject row=new JSONObject().put("step",step.getString("id")).put("kind",kind).put("drawn",actual).put("nativeResult",returned);
            if(step.optBoolean("screen"))row.put("screen",capture(step.getString("id"),deadline));
            require(row,step.optJSONArray("after"));observations.put(row);sampleResources();
            if(observations.toString().getBytes(StandardCharsets.UTF_8).length>maximumBytes-written)throw new IOException("E_RESOURCE_EXHAUSTED: retained device observation record");
        }
        JSONObject device=new JSONObject().put("manufacturer",android.os.Build.MANUFACTURER).put("model",android.os.Build.MODEL)
            .put("fingerprint",android.os.Build.FINGERPRINT).put("sdk",android.os.Build.VERSION.SDK_INT).put("abis",new JSONArray(Arrays.asList(android.os.Build.SUPPORTED_ABIS)))
            .put("fontScale",view.getResources().getConfiguration().fontScale).put("densityDpi",view.getResources().getDisplayMetrics().densityDpi);
        JSONObject report=new JSONObject().put("schema","asterion.android-product-observations/1").put("planSha256",expectedSha256).put("device",device)
            .put("candidate",capabilities).put("observations",observations).put("wallNanoseconds",SystemClock.elapsedRealtimeNanos()-start)
            .put("processCpuMilliseconds",android.os.Process.getElapsedCpuTime()-cpu).put("sampledNativeHeapPeak",peakNative).put("sampledJavaHeapPeak",peakJava)
            .put("sampledPssPeak",peakPss).put("resourceSamples",samples).put("resourceScope","actual process including acceptance instrumentation; sampled peaks")
            .put("nativeAdmission",new JSONObject().put("maximumBytes",admittedLimit).put("admittedPeakBytes",admittedPeak)
                .put("measuresOpaqueVendorHeap",false).put("measuresWholeProcessPss",false))
            .put("networkConfinementObserved",false).put("ownerQualityReview","uncollected").put("releaseAccepted",false);
        persist(report);return report;
    }
    private void persist(JSONObject report) throws Exception {
        byte[] bytes=report.toString().getBytes(StandardCharsets.UTF_8);if(bytes.length>maximumBytes-written)throw new IOException("E_RESOURCE_EXHAUSTED: durable device observation record");
        File target=new File(outputRoot,"device-observations.json");if(target.exists())throw new IOException("E_CONFLICT: one actual frozen trial per evidence directory");
        File temporary=File.createTempFile("native-observation-",".json",outputRoot);boolean saved=false;
        try{try(FileOutputStream output=new FileOutputStream(temporary)){output.write(bytes);output.getFD().sync();}
            java.nio.file.Files.move(temporary.toPath(),target.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE);saved=true;written+=bytes.length;
            java.io.FileDescriptor directory=android.system.Os.open(outputRoot.getAbsolutePath(),android.system.OsConstants.O_RDONLY|android.system.OsConstants.O_DIRECTORY,0);
            try{android.system.Os.fsync(directory);}finally{android.system.Os.close(directory);}
        }finally{if(!saved)temporary.delete();}
    }
    @Override public void close(){closed=true;file.cancel();synchronized(frameLock){frameLock.notifyAll();}
        new android.os.Handler(Looper.getMainLooper()).post(()->view.setFrameObserver(null));}
}
