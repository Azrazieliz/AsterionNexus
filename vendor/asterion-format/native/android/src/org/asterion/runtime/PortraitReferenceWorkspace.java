package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapRegionDecoder;
import android.graphics.Rect;
import android.graphics.Color;
import android.widget.*;
import android.view.View;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Independent, score-free original-pair review in the existing document host.
 * The embedding owner opens a distinct reviewer package with a frozen native
 * portraitReference grant. Nothing in a prediction response, Intent, UI or
 * research session can create this opening capability.
 */
public final class PortraitReferenceWorkspace {
    public interface ReceiptSink {
        void retain(JSONObject receipt) throws Exception;
    }
    public static final class WorkspaceGrant {
        private final File exactFile;
        private final JSONObject options;
        private final String publicKey;
        private final PrivateKey key;
        private final long maximumPreviewBytes;
        private final int maximumDisplaySide;
        private final ReceiptSink receipts;

        public WorkspaceGrant(File file, JSONObject ownerOptions, String publicKey,
                PrivateKey independentReviewerKey, long maximumPreviewBytes,
                int maximumDisplaySide, ReceiptSink receipts) throws Exception {
            this.exactFile=file.getCanonicalFile();
            this.options=NexusCorpusClient.copy(ownerOptions);
            JSONObject task=options.getJSONObject("taskRuntime");
            JSONObject grant=task.getJSONObject("portraitReference");
            NexusCorpusClient.require(exactFile.isFile()&&!options.has("create")&&options.getBoolean("edit")&&
                grant.getBoolean("reviewGrant")&&grant.getBoolean("evaluationGrant")&&
                !task.has("research")&&!task.has("canonicalAuthority")&&
                independentReviewerKey!=null&&receipts!=null,
                "E_PERMISSION: separately opened independent review authority required");
            NexusCorpusClient.digest(publicKey);
            NexusCorpusClient.require(maximumPreviewBytes>0&&maximumPreviewBytes<=grant.getLong("maximumOriginalBytes")&&
                maximumDisplaySide>=256&&maximumDisplaySide<=4096,
                "E_RESOURCE: independent review preview bounds");
            this.publicKey=publicKey;this.key=independentReviewerKey;
            this.maximumPreviewBytes=maximumPreviewBytes;this.maximumDisplaySide=maximumDisplaySide;
            this.receipts=receipts;
        }
        public NativePackage open(File file,boolean componentAllowed)throws Exception {
            NexusCorpusClient.require(exactFile.equals(file.getCanonicalFile()),
                "E_AUTHORITY: independent review grant cannot retarget another package");
            JSONObject actual=NexusCorpusClient.copy(options);
            if(!componentAllowed)actual.remove("wasm");
            NativePackage nativeFile=new NativePackage(file,actual.toString());
            try {
                JSONObject cap=new JSONObject(nativeFile.requestDirect("{\"method\":\"capabilities\"}"));
                NexusCorpusClient.require(cap.getBoolean("edit")&&"Authorized".equals(cap.getString("authority")),
                    "E_AUTHORITY: actual authorized independent reviewer package");
                nativeFile.bindPortraitReference(new PortraitReferenceWorkspace(
                    actual.getJSONObject("taskRuntime").getJSONObject("portraitReference"),cap,
                    publicKey,key,maximumPreviewBytes,maximumDisplaySide,receipts));
                return nativeFile;
            }catch(Exception e){nativeFile.close();throw e;}
        }
    }

    private final JSONObject grant;
    private final String reviewer,revision,publicKey;
    private final PrivateKey signer;
    private final long maximumPreviewBytes;
    private final int maximumDisplaySide;
    private final ReceiptSink receipts;
    private PortraitReferenceWorkspace(JSONObject grant,JSONObject cap,String publicKey,PrivateKey signer,
            long maximumPreviewBytes,int maximumDisplaySide,ReceiptSink receipts)throws Exception {
        this.grant=NexusCorpusClient.copy(grant);this.reviewer=cap.getString("namespace");
        this.revision=cap.getString("revision");this.publicKey=publicKey;this.signer=signer;
        this.maximumPreviewBytes=maximumPreviewBytes;this.maximumDisplaySide=maximumDisplaySide;this.receipts=receipts;
    }
    private static long now(){return System.currentTimeMillis()/1000;}
    private static String hex(byte[] bytes){
        StringBuilder text=new StringBuilder(bytes.length*2);
        for(byte v:bytes){int n=v&255;text.append(Character.forDigit(n>>>4,16)).append(Character.forDigit(n&15,16));}
        return text.toString();
    }
    private JSONObject call(NativePackage file,JSONObject q)throws Exception {
        JSONObject answer=new JSONObject(file.requestDirect(q.put("method","nativeCalibrationReference")
            .put("consumerRevision",revision).toString()));
        NexusCorpusClient.require("asterion.native-portrait-reference/1".equals(answer.getString("protocol")),
            "E_INTEGRITY: exact native independent review response");
        return answer;
    }
    private static void requireActive(AtomicBoolean cancelled)throws IOException {
        if(cancelled.get()||Thread.currentThread().isInterrupted())throw new IOException("E_CANCELLED: independent review interrupted");
    }
    private JSONObject prepare(NativePackage file,String plan)throws Exception {
        JSONObject result=call(file,new JSONObject().put("operation","prepare").put("plan",plan));
        JSONObject presentation=result.getJSONObject("presentation");
        NexusCorpusClient.digest(result.getString("presentationDigest"));
        NexusCorpusClient.require("awaiting-independent-original-inspection".equals(result.getString("state"))&&
            "asterion.blind-portrait-presentation/1".equals(presentation.getString("schema"))&&
            plan.equals(presentation.getString("plan"))&&reviewer.equals(presentation.getString("reviewer"))&&
            revision.equals(presentation.getString("reviewerRevision"))&&!presentation.getBoolean("predictionScoresSupplied")&&
            !result.getBoolean("labelSupplied")&&!result.getBoolean("canonicalWrite")&&
            result.getLong("notBefore")<=now()&&result.getLong("expires")>now(),
            "E_EVIDENCE: current score-free independent original-pair presentation required");
        return result;
    }
    private JSONObject publish(NativePackage file,JSONObject prepared,String decision,String rationale,boolean nativeInspected,AtomicBoolean cancelled)throws Exception {
        requireActive(cancelled);
        JSONObject presentation=prepared.getJSONObject("presentation");
        String plan=presentation.getString("plan"),digest=prepared.getString("presentationDigest");
        NexusCorpusClient.require(prepared.getLong("expires")>now(),"E_REVOKED: review rights expired; reopen exact plan");
        JSONObject inspection=new JSONObject().put("presentationDigest",digest)
            .put("originalsInspected",true).put("regionsInspected",true).put("nativeResolutionInspected",nativeInspected);
        JSONObject request=new JSONObject().put("operation","preflight").put("plan",plan)
            .put("decision",decision).put("rationale",rationale).put("previewInspection",inspection);
        JSONObject challenge=call(file,request),body=challenge.getJSONObject("body");
        String expected=challenge.getString("digest");NexusCorpusClient.digest(expected);
        NexusCorpusClient.require(challenge.getBoolean("requiresOwnerSignature")&&
            reviewer.equals(body.getString("reviewer"))&&revision.equals(body.getString("reviewerRevision"))&&
            plan.equals(body.getString("plan"))&&decision.equals(body.getString("decision"))&&
            rationale.equals(body.getString("rationale"))&&body.getLong("expires")>now()&&
            NexusCorpusClient.canonicalJson(inspection).equals(NexusCorpusClient.canonicalJson(body.getJSONObject("previewInspection")))&&
            NexusCorpusClient.canonicalJson(presentation.getJSONObject("sourcePair")).equals(
                NexusCorpusClient.canonicalJson(body.getJSONObject("sourcePair")))&&
            !body.getBoolean("predictionScoresSupplied")&&!body.getBoolean("canonicalWrite"),
            "E_CONFLICT: signed native adjudication differs from the inspected pair");
        requireActive(cancelled);
        Signature signature=Signature.getInstance("Ed25519");signature.initSign(signer);
        signature.update(expected.getBytes(StandardCharsets.US_ASCII));
        JSONObject proof=new JSONObject().put("publicKey",publicKey).put("signature",hex(signature.sign()));
        requireActive(cancelled);
        JSONObject result=call(file,request.put("operation","capture").put("expectedDigest",expected).put("proof",proof));
        NexusCorpusClient.require(!result.getBoolean("canonicalWrite")&&
            ("unresolved".equals(decision)?"unresolved".equals(result.getString("state"))&&!result.getBoolean("labelSupplied"):
                "independently-adjudicated".equals(result.getString("state"))&&!result.getBoolean("calibrationAccepted")&&
                publicKey.equals(result.getString("ownerPublicKey"))&&grant.getString("consumerNamespace").equals(result.getString("consumer"))),
            "E_INTEGRITY: native reference publication state");
        // The authorized host retains the signed reference receipt, not a
        // UI label or a claim that calibration itself has already succeeded.
        receipts.retain(NexusCorpusClient.copy(result));
        return result;
    }
    /** Unlinked private backing bytes remain accessible through this exact
     * descriptor only for the current review lifetime. Full-resolution tiles
     * use native encoded pixel coordinates, not an upscaled thumbnail. */
    private static final class OriginalImage implements AutoCloseable {
        final Bitmap preview;
        final int width,height;
        final long expires;
        private final RandomAccessFile backing;
        private BitmapRegionDecoder decoder;
        private ForeignMemory.Lease decoderLease;
        private boolean closed;
        boolean nativeSeen;
        OriginalImage(Bitmap preview,int width,int height,long expires,RandomAccessFile backing){
            this.preview=preview;this.width=width;this.height=height;this.expires=expires;this.backing=backing;
        }
        synchronized Bitmap tile(Rect bounds)throws Exception{
            NexusCorpusClient.require(!closed&&now()<expires&&bounds.left>=0&&bounds.top>=0&&bounds.right<=width&&
                bounds.bottom<=height&&bounds.width()>0&&bounds.height()>0,
                "E_REVOKED: exact original inspection is unavailable or expired");
            long bitmapBytes=ForeignMemory.frameBitmapBytes(bounds.width(),bounds.height());
            ForeignMemory.Lease retained=ForeignMemory.reserve(bitmapBytes);
            Bitmap result=null;
            try{
                if(preview.getWidth()==width&&preview.getHeight()==height){
                    Bitmap selected=Bitmap.createBitmap(preview,bounds.left,bounds.top,bounds.width(),bounds.height());
                    // createBitmap may alias its input for a full-size selection.
                    result=selected==preview?preview.copy(Bitmap.Config.ARGB_8888,false):selected;
                }else{
                    if(decoder==null){
                        ForeignMemory.Lease admitted=ForeignMemory.reserve(Math.addExact(65536L,backing.length()));
                        try{
                            backing.seek(0);decoder=BitmapRegionDecoder.newInstance(backing.getFD(),false);
                            if(decoder==null)throw new IOException("E_UNAVAILABLE: native-resolution region decoder for this original");
                            NexusCorpusClient.require(decoder.getWidth()==width&&decoder.getHeight()==height,
                                "E_INTEGRITY: original region decoder geometry differs");
                            decoderLease=admitted;admitted=null;
                        }finally{if(admitted!=null){if(decoder!=null){decoder.recycle();decoder=null;}admitted.close();}}
                    }
                    BitmapFactory.Options options=new BitmapFactory.Options();options.inSampleSize=1;options.inScaled=false;
                    options.inPreferredConfig=Bitmap.Config.ARGB_8888;
                    result=decoder.decodeRegion(bounds,options);
                }
                if(result==null)throw new IOException("E_UNAVAILABLE: native-resolution original tile");
                if(result.getWidth()!=bounds.width()||result.getHeight()!=bounds.height()||result.getAllocationByteCount()>bitmapBytes||now()>=expires)
                    throw new IOException("E_INTEGRITY: original tile extent or rights changed");
                ForeignMemory.track(result,retained);retained=null;
                Bitmap actual=result;result=null;return actual;
            }finally{if(result!=null)result.recycle();if(retained!=null)retained.close();}
        }
        @Override public synchronized void close()throws IOException{
            if(closed)return;closed=true;
            try{if(decoder!=null)decoder.recycle();}finally{
                try{if(decoderLease!=null){decoderLease.close();decoderLease=null;}backing.close();}
                finally{ForeignMemory.collect();}
            }
            // Preview may already be referenced by an Android display list.
            // Its foreign reservation follows its actual GC lifetime.
        }
    }
    private OriginalImage original(Context context,NativePackage file,JSONObject prepared,int index,AtomicBoolean cancelled)throws Exception{
        requireActive(cancelled);
        JSONObject presentation=prepared.getJSONObject("presentation");
        String side=index==0?"left":"right";
        JSONObject binding=presentation.getJSONArray("originalBindings").getJSONObject(index);
        JSONObject handle=prepared.getJSONObject("originals").getJSONObject(side);
        JSONObject pin=presentation.getJSONObject("sourcePair").getJSONObject(side);
        String digest=pin.getString("sha256");NexusCorpusClient.digest(digest);
        JSONObject exact=binding.getJSONObject("resource");
        for(String k:new String[]{"namespace","revision","object"})
            NexusCorpusClient.require(exact.getString(k).equals(handle.getString(k)),"E_INTEGRITY: original review handle changed");
        long size=binding.getLong("bytes"),expiry=prepared.getLong("expires");
        NexusCorpusClient.require(size>0&&size<=maximumPreviewBytes&&expiry>now()&&digest.equals(binding.getString("sha256")),
            "E_RESOURCE: exact independent original preview exceeds current grant");
        File spool=File.createTempFile("portrait-review-",".tmp",context.getCacheDir());
        RandomAccessFile backing=null;Bitmap image=null;ForeignMemory.Lease retained=null;
        try(ForeignMemory.Lease transfer=ForeignMemory.reserve(4L*1024*1024)) {
            backing=new RandomAccessFile(spool,"rw");
            // Unlink before writing any original bytes. Process death cannot
            // leave a named review original in the application cache.
            if(!spool.delete())throw new IOException("E_STORAGE: failed to unlink private review backing");
            MessageDigest hash=MessageDigest.getInstance("SHA-256");
            for(long start=0;start<size;){
                    requireActive(cancelled);
                    if(now()>=expiry)throw new IOException("E_REVOKED: original inspection expired");
                    long end=Math.min(size,start+32768);
                    JSONObject query=NexusCorpusClient.copy(handle).put("method","nativeResourceRead")
                        .put("id",handle.getString("object")).put("retention","export").put("start",start).put("end",end);
                    JSONObject actual=new JSONObject(file.requestDirect(query.toString()));
                    NexusCorpusClient.require(handle.getString("namespace").equals(actual.getString("namespace"))&&
                        handle.getString("revision").equals(actual.getString("revision"))&&handle.getString("object").equals(actual.getString("resource"))&&
                        digest.equals(actual.getString("sha256"))&&actual.getLong("start")==start&&actual.getLong("end")==end,
                        "E_INTEGRITY: actual original range differs from review pin");
                    Object raw=actual.get("bytes");
                    JSONArray values=raw instanceof JSONObject?((JSONObject)raw).getJSONArray("nativeBytes"):(JSONArray)raw;
                    NexusCorpusClient.require(values.length()==end-start,"E_INTEGRITY: incomplete original review range");
                    byte[] bytes=new byte[values.length()];
                    for(int i=0;i<bytes.length;i++){int v=values.getInt(i);if(v<0||v>255)throw new IOException("E_TYPE: original byte");bytes[i]=(byte)v;}
                    hash.update(bytes);backing.write(bytes);start=end;
            }
            NexusCorpusClient.require(backing.length()==size&&digest.equals(hex(hash.digest()))&&now()<expiry,
                "E_INTEGRITY: verified complete original bytes under current review rights");
            BitmapFactory.Options opts=new BitmapFactory.Options();opts.inJustDecodeBounds=true;opts.inScaled=false;
            backing.seek(0);BitmapFactory.decodeFileDescriptor(backing.getFD(),null,opts);
            NexusCorpusClient.require(opts.outWidth>0&&opts.outHeight>0,"E_TYPE: actual original not decodable");
            int width=opts.outWidth,height=opts.outHeight;
            requireActive(cancelled);
            opts.inSampleSize=1;while((Math.max(width,height)+(long)opts.inSampleSize-1)/opts.inSampleSize>maximumDisplaySide){
                if(opts.inSampleSize>Integer.MAX_VALUE/2)throw new IOException("E_RESOURCE: native original preview scale");
                opts.inSampleSize*=2;
            }
            opts.inJustDecodeBounds=false;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;
            long bitmapBytes=ForeignMemory.frameBitmapBytes((int)((width+(long)opts.inSampleSize-1)/opts.inSampleSize),
                (int)((height+(long)opts.inSampleSize-1)/opts.inSampleSize));
            retained=ForeignMemory.reserve(bitmapBytes);
            backing.seek(0);image=BitmapFactory.decodeFileDescriptor(backing.getFD(),null,opts);
            if(image==null)throw new IOException("E_UNAVAILABLE: actual original preview");
            if(image.getWidth()>maximumDisplaySide||image.getHeight()>maximumDisplaySide||image.getAllocationByteCount()>bitmapBytes||now()>=expiry){
                throw new IOException("E_RESOURCE: original review display bound or expired rights");
            }
            requireActive(cancelled);
            ForeignMemory.track(image,retained);retained=null;
            OriginalImage verified=new OriginalImage(image,width,height,expiry,backing);image=null;backing=null;return verified;
        }finally{
            if(image!=null)image.recycle();
            if(retained!=null)retained.close();
            if(backing!=null)backing.close();
            if(spool.exists()&&!spool.delete())throw new IOException("E_STORAGE: failed to remove empty private review spool");
        }
    }
    private Bitmap mask(JSONObject prepared,int index)throws Exception {
        String side=index==0?"left":"right";
        JSONObject presentation=prepared.getJSONObject("presentation");
        JSONObject mask=presentation.getJSONObject("reviewMasks").getJSONObject(side);
        JSONObject region=presentation.getJSONObject("sourcePair").getJSONObject(side);
        JSONArray shape=mask.getJSONArray("shape"),values=mask.getJSONArray("values");
        NexusCorpusClient.require("asterion.grounded-review-mask/2".equals(mask.getString("schema"))&&
            "E08-perception-grid".equals(mask.getString("frame"))&&mask.getString("digest").equals(region.getString("maskDigest"))&&shape.length()==2,
            "E_INTEGRITY: exact assigned review mask frame and geometry");
        int h=shape.getInt(0),w=shape.getInt(1);
        NexusCorpusClient.require(w>0&&h>0&&w<=maximumDisplaySide&&h<=maximumDisplaySide&&(long)w*h==values.length(),
            "E_RESOURCE: exact mask display bound");
        long bitmapBytes=ForeignMemory.frameBitmapBytes(w,h);
        try(ForeignMemory.Lease transfer=ForeignMemory.reserve(ForeignMemory.frameArrayBytes(w,h))){
            ForeignMemory.Lease retained=ForeignMemory.reserve(bitmapBytes);Bitmap bitmap=null;
            try{
                int[] pixels=new int[values.length()];boolean any=false;
                for(int i=0;i<pixels.length;i++){Object v=values.get(i);if(!(v instanceof Boolean))throw new IOException("E_TYPE: binary review mask");
                    if((Boolean)v){pixels[i]=Color.WHITE;any=true;}else pixels[i]=Color.BLACK;}
                NexusCorpusClient.require(any,"E_EVIDENCE: nonempty actual subject region");
                bitmap=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
                if(bitmap.getAllocationByteCount()>bitmapBytes)throw new IOException("E_RESOURCE: mask bitmap exceeds retained allocation");
                ForeignMemory.track(bitmap,retained);retained=null;
                Bitmap actual=bitmap;bitmap=null;return actual;
            }finally{if(bitmap!=null)bitmap.recycle();if(retained!=null)retained.close();}
        }
    }

    /** Existing PackageView worker and lifetime; not an autonomous authority
     * or a background research/calibration service. */
    final class Pane implements AutoCloseable {
        private final View view;private final NativePackage file;
        private final ExecutorService worker;private final Consumer<Exception> errors;
        private AlertDialog dialog,detailDialog,confirmation;
        private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
        private final ArrayList<OriginalImage> originals=new ArrayList<>();
        private final ArrayList<Bitmap> images=new ArrayList<>();
        private Runnable expiryAction;
        private boolean closed,busy;private int generation;
        private AtomicBoolean active;
        private void interrupt(){generation++;if(active!=null)active.set(true);file.cancel();}
        Pane(View view,NativePackage file,ExecutorService worker,Consumer<Exception> errors){
            this.view=view;this.file=file;this.worker=worker;this.errors=errors;
        }
        private void discard(ArrayList<OriginalImage> sources,ArrayList<Bitmap> masks){
            for(OriginalImage source:sources)try{source.close();}catch(IOException e){if(!closed)errors.accept(e);}
            // Displayed masks follow their actual display-list/GC lifetime.
            sources.clear();masks.clear();ForeignMemory.collect();
        }
        private void clear(){
            if(expiryAction!=null){main.removeCallbacks(expiryAction);expiryAction=null;}
            if(confirmation!=null){confirmation.dismiss();confirmation=null;}
            if(detailDialog!=null){detailDialog.dismiss();detailDialog=null;}
            discard(originals,images);
        }
        private TextView label(LinearLayout layout,String value){
            TextView t=new TextView(view.getContext());t.setText(value);t.setTextIsSelectable(true);layout.addView(t);return t;
        }
        private void addImage(LinearLayout layout,Bitmap bitmap){
            ImageView image=new ImageView(view.getContext());image.setAdjustViewBounds(true);
            image.setImageBitmap(bitmap);layout.addView(image,new LinearLayout.LayoutParams(-1,-2));
        }
        // Open a native-pixel tile browser. The image area is laid out in
        // encoded pixels with scroll containers; navigation never invents an
        // original-space mapping for the independent E08 perception grid.
        private void inspectOriginal(OriginalImage source){
            if(closed||busy)return;
            if(now()>=source.expires){if(dialog!=null)dialog.dismiss();errors.accept(new IOException("E_REVOKED: original inspection expired"));return;}
            Context c=view.getContext();LinearLayout layout=new LinearLayout(c);layout.setOrientation(1);
            final int side=Math.min(1024,maximumDisplaySide);
            final int columns=(int)((source.width+(long)side-1)/side),rows=(int)((source.height+(long)side-1)/side);
            TextView coordinates=label(layout,"Original pixels · select a tile");
            LinearLayout controls=new LinearLayout(c);layout.addView(controls);
            EditText x=new EditText(c),y=new EditText(c);x.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
            y.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);x.setSingleLine(true);y.setSingleLine(true);
            x.setHint("Column");y.setHint("Row");x.setText("1");y.setText("1");
            controls.addView(x,new LinearLayout.LayoutParams(0,-2,1));controls.addView(y,new LinearLayout.LayoutParams(0,-2,1));
            Button show=new Button(c);show.setText("View tile");controls.addView(show);
            HorizontalScrollView horizontal=new HorizontalScrollView(c);ScrollView vertical=new ScrollView(c);
            ImageView tile=new ImageView(c);tile.setScaleType(ImageView.ScaleType.CENTER);
            horizontal.addView(tile);vertical.addView(horizontal);layout.addView(vertical,new LinearLayout.LayoutParams(-1,0,1));
            AlertDialog detail=new AlertDialog.Builder(c).setTitle("Native-resolution original inspection").setView(layout)
                .setPositiveButton("Close",null).create();
            detailDialog=detail;final Bitmap[] shown={null};final AtomicBoolean dismissed=new AtomicBoolean();
            detail.setOnDismissListener(d->{dismissed.set(true);tile.setImageDrawable(null);
                if(shown[0]!=null){shown[0]=null;ForeignMemory.collect();}if(detailDialog==detail)detailDialog=null;});
            Runnable select=()->{
                if(closed||dismissed.get()||busy)return;
                try{
                    int col=Integer.parseInt(x.getText().toString()),row=Integer.parseInt(y.getText().toString());
                    if(col<1||col>columns||row<1||row>rows){coordinates.setText("Select column 1–"+columns+" and row 1–"+rows);return;}
                    int left=(col-1)*side,top=(row-1)*side;
                    Rect bounds=new Rect(left,top,(int)Math.min(source.width,left+(long)side),(int)Math.min(source.height,top+(long)side));
                    show.setEnabled(false);busy=true;final int token=generation;
                    worker.execute(()->{
                        Bitmap value=null;
                        try{
                            value=source.tile(bounds);final Bitmap ready=value;value=null;
                            main.post(()->{busy=false;if(closed||dismissed.get()||token!=generation||now()>=source.expires){ready.recycle();return;}
                                if(shown[0]!=null){tile.setImageDrawable(null);shown[0]=null;ForeignMemory.collect();}
                                shown[0]=ready;ready.setDensity(Bitmap.DENSITY_NONE);tile.setImageBitmap(ready);
                                tile.setLayoutParams(new android.widget.FrameLayout.LayoutParams(ready.getWidth(),ready.getHeight()));
                                source.nativeSeen=true;
                                coordinates.setText("Tile "+col+"/"+columns+", "+row+"/"+rows+" · pixels "+bounds.left+", "+bounds.top+" to "+bounds.right+", "+bounds.bottom+" (1:1)");
                                horizontal.scrollTo(0,0);vertical.scrollTo(0,0);show.setEnabled(true);
                            });
                        }catch(Exception e){if(value!=null)value.recycle();main.post(()->{busy=false;if(!closed&&!dismissed.get()&&token==generation){show.setEnabled(true);errors.accept(e);}});}
                    });
                }catch(NumberFormatException e){coordinates.setText("Enter the original tile column and row.");}
            };
            show.setOnClickListener(v->select.run());detail.show();
            detail.getWindow().setLayout(-1,Math.max(1,view.getResources().getDisplayMetrics().heightPixels*4/5));
            coordinates.setText(source.width+" × "+source.height+" original pixels · "+columns+" columns × "+rows+" rows");
            select.run();
        }
        void open(){
            if(closed||busy)return;
            try{
                JSONObject plans=grant.getJSONObject("plans");ArrayList<String> ids=new ArrayList<>();
                for(Iterator<String> it=plans.keys();it.hasNext();)ids.add(it.next());
                java.util.Collections.sort(ids);
                NexusCorpusClient.require(!ids.isEmpty(),"E_UNAVAILABLE: no independent reviewer plan assigned");
                String[] labels=new String[ids.size()];for(int i=0;i<labels.length;i++)labels[i]="Assigned pair "+(i+1);
                new AlertDialog.Builder(view.getContext()).setTitle("Independent portrait reference")
                    .setItems(labels,(d,i)->load(ids.get(i))).setNegativeButton("Close",null).show();
            }catch(Exception e){errors.accept(e);}
        }
        private void load(String plan){
            if(closed||busy)return;busy=true;final int token=++generation;
            final AtomicBoolean cancelled=new AtomicBoolean();active=cancelled;
            final Context context=view.getContext().getApplicationContext();
            dialog=new AlertDialog.Builder(view.getContext()).setTitle("Preparing exact independent originals")
                .setMessage("Verifying both originals and the assigned native regions.")
                .setNegativeButton("Cancel",(d,w)->interrupt()).create();dialog.setOnCancelListener(d->interrupt());dialog.show();
            worker.execute(()->{
                ArrayList<OriginalImage> ready=new ArrayList<>();ArrayList<Bitmap> masks=new ArrayList<>();
                try{
                    JSONObject p=prepare(file,plan);
                    JSONArray bindings=p.getJSONObject("presentation").getJSONArray("originalBindings");
                    long left=bindings.getJSONObject(0).getLong("bytes"),right=bindings.getJSONObject(1).getLong("bytes");
                    NexusCorpusClient.require(left>0&&right>0&&left<=maximumPreviewBytes&&right<=maximumPreviewBytes-left,
                        "E_RESOURCE: aggregate original pair exceeds review storage grant");
                    long pixels=Math.multiplyExact((long)maximumDisplaySide,maximumDisplaySide);
                    NexusCorpusClient.require(Math.multiplyExact(pixels,24L)<=Runtime.getRuntime().maxMemory()/2,
                        "E_RESOURCE: review bitmap and decoder staging exceed host heap bound");
                    for(int i=0;i<2;i++){requireActive(cancelled);ready.add(original(context,file,p,i,cancelled));requireActive(cancelled);masks.add(mask(p,i));}
                    requireActive(cancelled);
                    main.post(()->{busy=false;if(closed||token!=generation){discard(ready,masks);return;}
                        if(dialog!=null)dialog.dismiss();show(p,ready,masks);});
                }catch(Exception e){
                    // These descriptors have not been exposed to any UI.
                    for(OriginalImage source:ready)try{source.close();}catch(IOException cleanup){e.addSuppressed(cleanup);}
                    for(Bitmap b:masks)if(!b.isRecycled())b.recycle();
                    main.post(()->{busy=false;if(closed||token!=generation)return;if(dialog!=null)dialog.dismiss();errors.accept(e);});
                }
            });
        }
        private void show(JSONObject prepared,ArrayList<OriginalImage> ready,ArrayList<Bitmap> masks){
            clear();originals.addAll(ready);images.addAll(masks);
            try{
                Context c=view.getContext();LinearLayout layout=new LinearLayout(c);layout.setOrientation(1);
                ScrollView scroll=new ScrollView(c);scroll.addView(layout);
                JSONObject p=prepared.getJSONObject("presentation");
                label(layout,"Independent original-pair review. No prediction scores or proposed identity supplied.");
                for(int i=0;i<2;i++){
                    String side=i==0?"left":"right";JSONObject region=p.getJSONObject("sourcePair").getJSONObject(side);
                    OriginalImage source=ready.get(i);
                    label(layout,(i==0?"Original A":"Original B")+" — "+source.width+" × "+source.height+" px — SHA-256 "+region.getString("sha256"));
                    addImage(layout,source.preview);
                    Button inspect=new Button(c);inspect.setText("Inspect native-resolution original "+(i==0?"A":"B"));
                    layout.addView(inspect);inspect.setOnClickListener(v->inspectOriginal(source));
                    label(layout,"Assigned subject region "+region.getLong("region")+" — actual binary E08 perception grid; not an assumed pixel overlay.");
                    addImage(layout,masks.get(i));
                }
                CheckBox originalCheck=new CheckBox(c);originalCheck.setText("I inspected both original images.");layout.addView(originalCheck);
                CheckBox regionCheck=new CheckBox(c);regionCheck.setText("I inspected both assigned native region masks.");layout.addView(regionCheck);
                EditText rationale=new EditText(c);rationale.setHint("Independent identity reasoning, attribution and uncertainty");layout.addView(rationale);
                RadioGroup choices=new RadioGroup(c);String[] decision={"same","distinct","unresolved"};
                String[] titles={"Same identity","Distinct identities","Unresolved / insufficient evidence"};
                for(int i=0;i<3;i++){RadioButton b=new RadioButton(c);b.setId(View.generateViewId());b.setTag(decision[i]);b.setText(titles[i]);choices.addView(b);}
                layout.addView(choices);
                dialog=new AlertDialog.Builder(c).setTitle("Adjudicate exact original pair").setView(scroll)
                    .setPositiveButton("Sign adjudication",null).setNegativeButton("Close",null).create();
                dialog.setOnDismissListener(d->clear());dialog.show();
                long lifetime=prepared.getLong("expires")-now();final AlertDialog review=dialog;
                expiryAction=()->{if(!closed&&dialog==review){interrupt();review.dismiss();errors.accept(new IOException("E_REVOKED: independent original review expired"));}};
                main.postDelayed(expiryAction,lifetime<=0?0:Math.min(lifetime,Long.MAX_VALUE/1000)*1000);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                    if(busy||closed)return;
                    RadioButton selected=choices.findViewById(choices.getCheckedRadioButtonId());
                    String text=rationale.getText().toString().trim();
                    if(!originalCheck.isChecked()||!regionCheck.isChecked()||selected==null||text.isEmpty()){
                        rationale.setError("Inspect both originals and masks, select a decision, and explain it.");return;
                    }
                    if(prepared.optLong("expires")<=now()){dialog.dismiss();errors.accept(new IOException("E_REVOKED: reopen and inspect a current review grant"));return;}
                    String value=(String)selected.getTag();
                    if(!"unresolved".equals(value)&&(!ready.get(0).nativeSeen||!ready.get(1).nativeSeen)){
                        rationale.setError("Inspect native-resolution regions of both original images, or select unresolved.");return;
                    }
                    final boolean nativeInspected=ready.get(0).nativeSeen&&ready.get(1).nativeSeen;
                    confirmation=new AlertDialog.Builder(c).setTitle("Authorize independent adjudication")
                        .setMessage("Sign this exact pair and decision. This does not change canonical identities or accept calibration.")
                        .setPositiveButton("Sign",(d,w)->{if(!closed&&review.isShowing()&&dialog==review&&prepared.optLong("expires")>now())submit(prepared,value,text,nativeInspected);})
                        .setNegativeButton("Cancel",null).show();
                });
            }catch(Exception e){clear();errors.accept(e);}
        }
        private void submit(JSONObject prepared,String decision,String rationale,boolean nativeInspected){
            if(closed||busy)return;busy=true;final int token=++generation;
            final AtomicBoolean cancelled=new AtomicBoolean();active=cancelled;
            if(dialog!=null)dialog.dismiss();
            dialog=new AlertDialog.Builder(view.getContext()).setTitle("Signing independent reference")
                .setMessage("Rechecking original rights and exact native adjudication.")
                .setNegativeButton("Interrupt",(d,w)->interrupt()).create();dialog.setOnCancelListener(d->interrupt());dialog.show();
            worker.execute(()->{try{
                JSONObject result=publish(file,prepared,decision,rationale,nativeInspected,cancelled);
                main.post(()->{busy=false;if(closed||token!=generation)return;if(dialog!=null)dialog.dismiss();
                    new AlertDialog.Builder(view.getContext()).setTitle("Independent review retained")
                        .setMessage("unresolved".equals(result.optString("state"))?"Unresolved decision retained; no calibration label supplied.":
                            "Signed native reference retained for separately authorized calibration enrollment.")
                        .setPositiveButton("Close",null).show();});
            }catch(Exception e){main.post(()->{busy=false;if(closed||token!=generation)return;if(dialog!=null)dialog.dismiss();errors.accept(e);});}});
        }
        @Override public void close(){closed=true;interrupt();if(dialog!=null)dialog.dismiss();clear();}
    }
}
