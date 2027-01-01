package org.asterion.runtime;

import android.content.Context;
import android.app.AlertDialog;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeProvider;
import android.os.Bundle;
import org.json.JSONArray;
import android.view.MotionEvent;
import android.view.View;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Embeddable native view. The host owns and closes the package after releasing this view. */
public final class PackageView extends View implements AutoCloseable {
    public interface InputSelection { void selected(java.util.List<android.net.Uri> originals); }
    public interface InputPicker { void choose(String[] mimeTypes, boolean multiple, InputSelection selection); }
    public interface OutputSelection { void selected(android.net.Uri destination); }
    public interface OutputPicker { void choose(String mime,String name,OutputSelection selection); }
    /** Same-application retention of actual completed production. Runs on the
     * native worker before presentation; no output, authority or receipt may
     * be supplied by the observer in place of the real returned result. */
    public interface ProductionObserver { void completed(NativePackage source,String output) throws IOException; }
    /** Resolve only the exact previously retained source selected by the
     * user. The host may restore its cloud original; native must independently
     * verify full file identity and its signed context grant afterwards. */
    public interface ContextSourceResolver {
        void prepare(String namespace,String revision) throws IOException;
        void selected(String namespace,String revision,boolean active) throws IOException;
    }
    private volatile ContextSourceResolver contextSourceResolver;
    public void setContextSourceResolver(ContextSourceResolver resolver){contextSourceResolver=resolver;}
    /** Presentation only. Never remove a retained machine dependency or
     * rewrite a signed operation's fixed input. */
    private boolean creativeContextOnly;
    public void setCreativeContextOnly(boolean enabled){creativeContextOnly=enabled;}
    private JSONArray visibleContextSources(JSONArray sources)throws org.json.JSONException{
        if(!creativeContextOnly||sources==null)return sources;
        JSONArray visible=new JSONArray();
        for(int i=0;i<sources.length();i++){
            JSONObject source=sources.getJSONObject(i);
            String profile=source.optString("profile");
            if(!"E08".equals(profile)&&!"K07".equals(profile))visible.put(source);
        }
        return visible;
    }

    public interface VisualKnowledge {
        void select(android.widget.Button summary);
        String resolve() throws IOException;
    }
    private volatile VisualKnowledge visualKnowledge;
    public void setVisualKnowledge(VisualKnowledge source){visualKnowledge=source;}
    private volatile ProductionObserver productionObserver, taskResultObserver, taskStateObserver;
    public void setTaskStateObserver(ProductionObserver observer){taskStateObserver=observer;}
    public void setTaskResultObserver(ProductionObserver observer){taskResultObserver=observer;}
    public void setProductionObserver(ProductionObserver observer){productionObserver=observer;}

    /** Open the existing signed production form directly for an embedded
     * permanent intelligence. Entry only prepares a form; it never invokes
     * generation, acquisition or a user-selected JSON operation. */
    public void openIntegratedProduction(String profile,String manifestChunk,String knowledgeType){
        if(closed)return;
        worker.execute(()->{try{
            JSONObject caps=new JSONObject(file.request("{\"method\":\"capabilities\"}"));
            if(!profile.matches("E0[1-9]")||!profile.equals(caps.getString("profile"))||!caps.getBoolean("compute")||
                !"Authorized".equals(caps.getString("authority"))||manifestChunk==null||!manifestChunk.matches("[0-9a-f]{64}"))
                throw new IOException("The integrated intelligence is unavailable.");
            String owner=caps.getString("namespace"),revision=caps.getString("revision");
            JSONObject query=new JSONObject().put("method","nativeQuery").put("namespace",owner).put("revision",revision)
                .put("operation","manifestMetadata").put("manifestChunk",manifestChunk);
            JSONObject metadata=new JSONObject(file.request(query.toString()));
            String root=metadata.getJSONObject("exports").getJSONObject("asterion.profile").getString("object");
            query.remove("manifestChunk");query.put("operation","get").put("kind","objects").put("id",root).put("limit",1);
            JSONArray records=new JSONObject(file.request(query.toString())).getJSONArray("records");
            if(records.length()!=1)throw new IOException("The intelligence has no unique signed workspace.");
            JSONArray production=records.getJSONObject(0).getJSONObject("payload").getJSONObject("content").getJSONArray("executable.production");
            if(production.length()!=1)throw new IOException("The intelligence has no unique operational workspace.");
            file.request(new JSONObject().put("method","viewSection").put("section","laboratory").toString());
            JSONObject request=new JSONObject().put("method","derivativeAction").put("operation","prepare")
                .put("namespace",owner).put("revision",revision).put("expected",revision)
                .put("object",production.getString(0)).put("action","produce");
            JSONObject prompt=new JSONObject(file.request(request.toString())).getJSONObject("actionPrompt");
            if(!prompt.getJSONObject("contract").getJSONObject("inputs").has("instruction"))prompt.put("hideInstruction",true);
            if(knowledgeType!=null){
                if(!"E09".equals(profile)||!knowledgeType.matches("K0[1-7]"))throw new IOException("Select an established Knowledge type.");
                boolean allowed=false;JSONArray controls=prompt.optJSONArray("parameterControls");
                for(int i=0;controls!=null&&i<controls.length();i++){
                    JSONObject control=controls.getJSONObject(i);JSONArray choices=control.optJSONArray("choices");
                    if("derivative".equals(control.optString("id")))for(int j=0;choices!=null&&j<choices.length();j++)
                        if(knowledgeType.equals(choices.getString(j)))allowed=true;
                }
                if(!allowed)throw new IOException("This learned File Creator does not expose that Knowledge type.");
                JSONObject defaults=prompt.optJSONObject("inputDefaults");if(defaults==null){defaults=new JSONObject();prompt.put("inputDefaults",defaults);}
                defaults.put("derivative",knowledgeType);
            }
            post(()->{if(!closed)editTask(prompt);});
        }catch(Exception error){post(()->{if(!closed)taskError(error);});}});
    }
    /** Observation of the real drawn view, for the embedding host's inspection
     * and separately authorized device acceptance. It grants no native action. */
    public interface FrameObserver {
        void drawn(long generation,String nativeState,String nativeTree,String audioState,int width,int height);
        void failed(String reason);
        /** Real retained-slot sink counters, separate from the main view's transport. */
        default void retainedWaveformPlayback(String actualCounters) {}
    }
    private final NativePackage file;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final AudioTransport audio;
    private NativeResultPane resultPane;
    private final NativeTextPane textPane;
    private final NativeCollectionPane collectionPane;
    private final NativeResearchPane researchPane;
    private final PortraitReferenceWorkspace.Pane portraitReferencePane;
    private AcquisitionPanel acquisitionPane;
    private AcquisitionBatchPanel acquisitionBatch;
    private CreatorPanel creatorPane;
    private Bitmap bitmap;
    private volatile boolean closed;
    private final ViewReleaseBarrier lifetime=new ViewReleaseBarrier();
    private final android.os.Handler main=new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.Set<AlertDialog> childDialogs=new java.util.HashSet<>();
    private boolean pending;
    private JSONObject accessibilityTree=new JSONObject();
    private int focused=-1,keyboardFocus=-1,hovered=-1;
    private int appliedScale=-1;
    private final Nodes nodes=new Nodes();
    private int tick, fromX, fromY;
    private int touchPointerId=-1;
    private long touchFrame=-1;
    private float touchStartX,touchStartY;
    private boolean pinching=false;
    private float pinchStartSpan=0,pinchSpan=0,pinchX=0,pinchY=0;
    private long previousTapTime=0,previousTapFrame=-1;
    private float previousTapX=0,previousTapY=0;
    private Runnable pendingTap;
    private void cancelTouch(){touchPointerId=-1;touchFrame=-1;pinching=false;}
    private void cancelPendingTap(){if(pendingTap!=null){removeCallbacks(pendingTap);pendingTap=null;}}
    private void sendNativePointer(int x,int y,int startX,int startY,Double factor,boolean doubleTap){
        if(closed||pending||bitmap==null)return;
        try{
            JSONObject request=new JSONObject().put("method","pointer").put("frame",accessibilityTree.getLong("frame"))
                .put("x",x).put("y",y).put("fromX",startX).put("fromY",startY);
            if(factor!=null)request.put("magnification",factor).put("doubleTap",doubleTap);
            render(request.toString());
        }catch(Exception e){Toast.makeText(getContext(),"Control unavailable",Toast.LENGTH_SHORT).show();}
    }
    private int nativeX(float x){return (int)(x*bitmap.getWidth()/Math.max(1,getWidth()));}
    private int nativeY(float y){return (int)(y*bitmap.getHeight()/Math.max(1,getHeight()));}
    private boolean isMediaAt(float x,float y){
        for(int i=nodeCount()-1;i>=0;i--){
            JSONObject node=entries().optJSONObject(i);
            if(node!=null&&bounds(i).contains((int)x,(int)y)){
                String role=node.optString("role"),label=node.optString("label");
                return "image".equals(role)||label.startsWith("Interactive native mesh");
            }
        }
        return false;
    }
    private String audioSignature="";
    private InputPicker inputPicker;
    private OutputPicker outputPicker;
    private FrameObserver frameObserver;
    private long frameGeneration,reportedFrame;
    private String frameState="{}",frameTree="{}",frameAudio="{}";
    /** Last successfully rendered native atlas tab; no native I/O on the UI thread. */
    public String currentAtlasTab(){
        try{return new JSONObject(frameState).optString("atlasTab","identity");}
        catch(org.json.JSONException invalid){return "identity";}
    }
    /** Last successfully rendered presentation only, not a trust or edit grant. */
    public String currentPresentation(){return frameState;}
    public void setInputPicker(InputPicker picker){
        inputPicker=picker==null?null:(types,multiple,selection)->{
            if(!closed)picker.choose(types,multiple,uris->{if(!closed)selection.selected(uris);});
        };
    }
    public void setOutputPicker(OutputPicker picker){
        outputPicker=picker==null?null:(mime,name,selection)->{
            if(!closed)picker.choose(mime,name,uri->{if(!closed)selection.selected(uri);});
        };
    }
    /** Read the exact visible raw/candidate handles for an independent host
     * review. This is observation only, not a read or scoring grant. */
    public String retainedRefinementReviewCohort()throws org.json.JSONException{
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())
            throw new IllegalStateException("Retained comparison observation belongs to the view thread");
        JSONObject cohort=closed||resultPane==null?null:resultPane.retainedRefinementReviewCohort();
        return cohort==null?null:cohort.toString();
    }
    /** Deliver previously authorized independent same-canvas restoration
     * proof for one exact pair or all alternatives in the active cohort.
     * This creates no evidence or grant. True means queued, not passed. */
    public boolean applyAuthorizedRefinementReview(String signedSelectionRequest)throws Exception {
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())
            throw new IllegalStateException("Retained comparison delivery belongs to the view thread");
        if(closed||resultPane==null||signedSelectionRequest==null||signedSelectionRequest.length()>98_304)return false;
        JSONObject request=new JSONObject(signedSelectionRequest);
        if(!"selectIndependentRefinementSet".equals(request.optString("operation"))&&signedSelectionRequest.length()>24_576)return false;
        return resultPane.applyAuthorizedRefinement(request);
    }
    public void setFrameObserver(FrameObserver observer){
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper())throw new IllegalStateException("Frame observation belongs to the view thread");
        frameObserver=observer;reportedFrame=0;invalidate();
    }
    private final Runnable advance = new Runnable(){
        @Override public void run(){
            // Keep the frame under a finger stable while the user is
            // scrubbing, orbiting or choosing. Audio's own clock continues.
            if(closed)return;
            if(touchPointerId>=0||pendingTap!=null){postDelayed(this,50);return;}
            render("{\"method\":\"tick\",\"tick\":" + (++tick) + "}");
        }
    };
    public PackageView(Context context, NativePackage file) {
        super(context);
        this.file = file;
        this.audio = new AudioTransport(file);
        this.textPane = new NativeTextPane(this,file,worker,this::editCommand,this::editTask);
        this.researchPane = new NativeResearchPane(this,file,worker,this::taskError);
        PortraitReferenceWorkspace reference=file.portraitReferenceWorkspace();
        this.portraitReferencePane=reference==null?null:reference.new Pane(this,file,worker,this::taskError);
        this.collectionPane = new NativeCollectionPane(this,file,worker,this::taskError,this::openCreatedFile);
        this.researchPane.bindApprovedCollection((value,run)->collectionPane.show(value,run));
        worker.execute(()->{try{NativeAcceleration.initialize(getContext());}
            catch(IOException error){post(()->{if(!closed)taskError(error);});}});
        setFocusable(true);
        setFocusableInTouchMode(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription("Asterion representation");
    }
    /** Existing owner research pane; no implicit grant is created by UI. */
    public void openResearch(){researchPane.open();}
    public void openResearchRun(String retainedRun){researchPane.reopen(retainedRun);}
    public void openPortraitReference(){if(portraitReferencePane!=null)portraitReferencePane.open();}
    /** The embedding host supplies an existing authorized job selection, not an
     * owner-entered locator, JSON request or signing key. Opening only inspects. */
    public void openAcquisition(String job,String sourceNamespace,String sourceRevision){
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()){
            main.post(()->openAcquisition(job,sourceNamespace,sourceRevision));return;
        }
        if(closed)return;
        if(job==null||job.isEmpty()||sourceNamespace==null||sourceNamespace.isEmpty()||sourceRevision==null||sourceRevision.isEmpty()){
            taskError(new IOException("No authorized acquisition was selected."));return;
        }
        if(acquisitionBatch!=null){
            if(acquisitionBatch.active()){taskError(new IOException("Pause the current acquisition batch before selecting one job."));return;}
            acquisitionBatch.close();acquisitionBatch=null;
        }
        if(acquisitionPane!=null&&!acquisitionPane.matches(job,sourceNamespace,sourceRevision)){
            if(acquisitionPane.active()){taskError(new IOException("Pause the current acquisition before opening another."));return;}
            acquisitionPane.dialog.dismiss();acquisitionPane=null;
        }
        if(acquisitionPane==null)acquisitionPane=new AcquisitionPanel(job,sourceNamespace,sourceRevision);
        acquisitionPane.open();
    }
    /** One explicit owner Start for a trusted host's existing signed E09 jobs.
     * The host supplies one separate native opening per job over the same
     * producer revision and retains those handles until the view is released.
     * It must not drive the same job from any other runner. Opening only
     * inspects; per-job isolated registries prevent capture-path collisions
     * while common authenticated corpus indexes may still be shared. */
    public void openAcquisitionBatch(java.util.Map<String,NativePackage> selectedJobs,String sourceNamespace,String sourceRevision){
        final java.util.Map<String,NativePackage> roster;
        try{roster=AcquisitionBatchCursor.isolatedRoster(selectedJobs);}
        catch(IllegalArgumentException error){
            main.post(()->{if(!closed)taskError(new IOException(error.getMessage()));});return;
        }
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()){
            main.post(()->openAcquisitionBatch(roster,sourceNamespace,sourceRevision));return;
        }
        if(closed)return;
        if(sourceNamespace==null||sourceNamespace.isEmpty()||sourceRevision==null||sourceRevision.isEmpty()){
            taskError(new IOException("No authorized acquisition producer was selected."));return;
        }
        if(acquisitionPane!=null){
            if(acquisitionPane.active()){taskError(new IOException("Pause the current acquisition before opening this batch."));return;}
            acquisitionPane.close();acquisitionPane=null;
        }
        if(acquisitionBatch!=null&&!acquisitionBatch.matches(roster,sourceNamespace,sourceRevision)){
            if(acquisitionBatch.active()){taskError(new IOException("Pause the current acquisition batch before opening another."));return;}
            acquisitionBatch.close();acquisitionBatch=null;
        }
        if(acquisitionBatch==null)acquisitionBatch=new AcquisitionBatchPanel(roster,sourceNamespace,sourceRevision);
        acquisitionBatch.open();
    }
    public void refresh() { render(null); }
    private void render(String event) {
        if (closed || resultPane!=null || getWidth() <= 0 || getHeight() <= 0) return;
        removeCallbacks(advance);
        if (pending && event == null) return;
        pending = true;
        float scale = Math.min(1f, 960f / Math.max(getWidth(), getHeight()));
        int w = Math.max(260, Math.round(getWidth()*scale)), h = Math.max(200, Math.round(getHeight()*scale));
        final int textScale=Math.max(75,Math.min(200,Math.round(getResources().getConfiguration().fontScale*100)));
        worker.execute(() -> {
            if(closed)return;
            try {
                // The first size/scale frame initializes layout before events are accepted.
                if(appliedScale!=textScale&&event==null){
                    file.request("{\"method\":\"textScale\",\"percent\":"+textScale+"}");
                    appliedScale=textScale;
                }
                JSONObject selection=null,prompt=null,editor=null,conversation=null,nativeMenu=null,nativeSearch=null,taskPrompt=null,taskReply=null,creatorReply=null,collectionReply=null,researchReply=null,textReply=null,researchSurface=null;
                if (event != null) {
                    String response=file.request(event);
                    if(response.startsWith("{")){
                        JSONObject reply=new JSONObject(response);
                        // A native selection exposes operational context for
                        // exploration. It is not a request for scalar editing.
                        if(!(reply.has("selection")&&reply.has("content")))selection=reply.optJSONObject("context");
                        prompt=reply.optJSONObject("commandPrompt");
                        editor=reply.optJSONObject("editorPrompt");
                        if(reply.has("resolution")||(("committed".equals(reply.optString("status"))||"awaiting-joint-publication".equals(reply.optString("status")))&&reply.has("contextId")))conversation=reply;
                        nativeMenu=reply.optJSONObject("nativeMenu");nativeSearch=reply.optJSONObject("nativeSearchPrompt");
                        taskPrompt=reply.optJSONObject("taskPrompt");if(taskPrompt==null)taskPrompt=reply.optJSONObject("actionPrompt");
                        if("asterion.action-task/1".equals(reply.optString("protocol"))){
                            taskReply=reply;
                            ProductionObserver observer=taskStateObserver;
                            if(observer!=null)observer.completed(file,reply.toString());
                        }
                        if("asterion.native-creator/1".equals(reply.optString("protocol")))creatorReply=reply;
                        if("asterion.native-collection/1".equals(reply.optString("protocol")))collectionReply=reply;
                        if("asterion.research-view/1".equals(reply.optString("protocol")))researchSurface=reply;
                        if("asterion.native-research/1".equals(reply.optString("protocol")))researchReply=reply;
                        if("asterion.native-text/1".equals(reply.optString("protocol"))&&reply.optBoolean("open")&&
                            ("read".equals(reply.optString("operation"))||"compare".equals(reply.optString("operation"))))textReply=reply;
                    }
                }
                final JSONObject selectedContext=selection,commandContext=prompt,editorContext=editor,conversationReply=conversation,menuContext=nativeMenu,searchContext=nativeSearch;
                final JSONObject productionPrompt=taskPrompt,productionTask=taskReply;
                final JSONObject constructionJob=creatorReply;
                final JSONObject collectionWork=collectionReply;
                final JSONObject research=researchSurface;
                final JSONObject researchWork=researchReply;
                final JSONObject authoredText=textReply;
                if(closed)return;
                JSONObject state = new JSONObject(file.request("{\"method\":\"viewState\"}"));
                String signature=state.optString("media")+"@"+state.optLong("mediaGeneration");
                if(!signature.equals(audioSignature)){audio.close();audioSignature=signature;}
                int clock = audio.advance(state.optInt("tick"), state.optBoolean("playing"),!state.has("media")||state.optBoolean("mediaLoop"),
                    state.optLong("timeMs",(long)state.optInt("tick")*50),state.optJSONObject("mediaRange"));
                if(audio.finished()&&state.has("media")){
                    file.request(new JSONObject().put("method","mediaSelect").put("object",state.getString("media")).put("playing",false).toString());
                    state.put("playing",false);
                }
                if (clock != state.optInt("tick")) {
                    file.request("{\"method\":\"tick\",\"tick\":"+clock+"}");
                    state.put("tick",clock);
                }
                if(closed)return;
                final Bitmap next;
                long bitmapBytes=ForeignMemory.frameBitmapBytes(w,h);
                try(ForeignMemory.Lease transfer=ForeignMemory.reserve(ForeignMemory.frameArrayBytes(w,h))){
                    ForeignMemory.Lease retained=ForeignMemory.reserve(bitmapBytes);
                    try {
                        int[] pixels=file.frame(w,h);
                        Bitmap candidate=Bitmap.createBitmap(pixels,w,h,Bitmap.Config.ARGB_8888);
                        if((long)candidate.getAllocationByteCount()>bitmapBytes){
                            // Never submitted to a Canvas: safe to discard immediately.
                            candidate.recycle();
                            throw new IOException("E_RESOURCE_EXHAUSTED: Android bitmap exceeds its admitted extent");
                        }
                        ForeignMemory.track(candidate,retained);retained=null;
                        next=candidate;
                    } finally {if(retained!=null)retained.close();}
                }
                JSONObject tree=new JSONObject(file.request("{\"method\":\"accessibilityTree\"}"));
                String actualState=state.toString(),actualTree=tree.toString(),actualAudio=audio.observation().toString();
                post(() -> {
                    if (closed) return;
                    boolean changed=!String.valueOf(tree.optJSONArray("nodes")).equals(String.valueOf(accessibilityTree.optJSONArray("nodes")));
                    bitmap=next; accessibilityTree=tree;pending=false; invalidate();
                    frameGeneration++;frameState=actualState;frameTree=actualTree;frameAudio=actualAudio;
                    if(changed){
                        if(focused>=nodeCount())focused=-1;
                        if(keyboardFocus>=nodeCount())keyboardFocus=-1;
                        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
                    }
                    tick=state.optInt("tick");
                    setContentDescription(state.optBoolean("reading")?state.optString("presentationTitle","Asterion document"):state.optString("selected"));
                    if(selectedContext!=null)editContext(selectedContext);
                    if(commandContext!=null)editCommand(commandContext);
                    if(editorContext!=null)editForm(editorContext);
                    if(conversationReply!=null)showConversation(conversationReply);
                    if(menuContext!=null)showNativeMenu(menuContext);
                    if(searchContext!=null)searchNativeKnowledge(searchContext);
                    if(productionPrompt!=null)editTask(productionPrompt);
                    if(productionTask!=null)showTask(productionTask,true);
                    if(constructionJob!=null)showCreator(constructionJob,true);
                    if(collectionWork!=null)collectionPane.show(collectionWork,true);
                    if(research!=null)researchPane.open(research);
                    if(researchWork!=null)researchPane.show(researchWork);
                    if(authoredText!=null)textPane.show(authoredText);
                    removeCallbacks(advance);
                    if (resultPane==null&&state.optBoolean("playing")) postDelayed(advance,50);
                });
            } catch (Exception problem) {
                post(() -> { if (!closed) { pending=false; setContentDescription("Asterion view: action unavailable");
                    if(frameObserver!=null)frameObserver.failed(String.valueOf(problem.getMessage()));
                    Toast.makeText(getContext(),String.valueOf(problem.getMessage()),Toast.LENGTH_LONG).show();invalidate(); }});
            }
        });
    }
    private void editTask(JSONObject descriptor){
        if(closed)return;
        try{
            final boolean single="single".equals(descriptor.optString("execution"));
            final VisualKnowledge studies=visualKnowledge;
            final boolean supportsStudies=single&&studies!=null&&descriptor.has("contract")&&
                descriptor.getJSONObject("contract").getJSONObject("inputs").has("visualKnowledge");
            final boolean protectedCorrection=descriptor.optBoolean("protectedTextCorrection");
            android.widget.LinearLayout form=new android.widget.LinearLayout(getContext());form.setOrientation(1);
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(form);
            EditText instruction=new EditText(getContext());instruction.setMinLines(3);instruction.setContentDescription("Production request");
            instruction.setHint(descriptor.optString("instructionPlaceholder","Describe the result you want."));form.addView(instruction);
            if(supportsStudies){
                android.widget.Button knowledge=new android.widget.Button(getContext());
                knowledge.setText("Select compatible Knowledge");
                knowledge.setOnClickListener(v->studies.select(knowledge));form.addView(knowledge);
            }
            final JSONObject fixedInputs=descriptor.optJSONObject("fixedInputs");
            final boolean fixedInstruction=fixedInputs!=null&&fixedInputs.has("instruction");
            final boolean hiddenInstruction=descriptor.optBoolean("hideInstruction")||fixedInstruction;
            if(hiddenInstruction)instruction.setVisibility(View.GONE);
            JSONObject inputs=descriptor.optJSONObject("inputDefaults")==null?new JSONObject():new JSONObject(descriptor.getJSONObject("inputDefaults").toString());
            if(inputs.has("instruction")&&!inputs.isNull("instruction"))instruction.setText(inputs.getString("instruction"));
            if(protectedCorrection){
                JSONObject selected=descriptor.getJSONObject("selection").getJSONObject("textRange");
                android.widget.TextView source=new android.widget.TextView(getContext());
                source.setText("Selected text: "+selected.getString("text")+"\nThe original remains retained. Unselected source text is protected by the document producer.");
                source.setTextIsSelectable(true);form.addView(source,0);instruction.setVisibility(View.VISIBLE);
            }else if(!hiddenInstruction){
                android.widget.CheckBox optional=new android.widget.CheckBox(getContext());
                optional.setText("Add a written instruction (optional)");
                optional.setChecked(instruction.length()>0);
                instruction.setVisibility(optional.isChecked()?View.VISIBLE:View.GONE);
                optional.setOnCheckedChangeListener((button,checked)->instruction.setVisibility(checked?View.VISIBLE:View.GONE));
                form.addView(optional,0);
            }
            JSONArray themeVersions=descriptor.optJSONArray("themeComparisonVersions");
            NativeThemeComparisonPane themeComparison=themeVersions==null?null:new NativeThemeComparisonPane(getContext(),themeVersions);
            if(themeComparison!=null)form.addView(themeComparison.view());
            JSONObject method=descriptor.optJSONObject("methodologySelection");
            final boolean directMethodology=method!=null&&method.optBoolean("directConstruction",method.optBoolean("singleConstruction"));
            final NativeMethodologyPane methodology=method==null?null:new NativeMethodologyPane(getContext(),method,inputs,fixedInputs);
            if(methodology!=null)form.addView(methodology.view());
            JSONObject originals=inputs.optJSONObject("nativeInputs")==null?new JSONObject():new JSONObject(inputs.getJSONObject("nativeInputs").toString());JSONArray slots=descriptor.optJSONArray("inputSlots");
            final AlertDialog[] productionDialog={null};
            final java.util.Set<String> importingOriginals=new java.util.HashSet<>();
            final java.util.concurrent.atomic.AtomicBoolean retiredOriginalForm=new java.util.concurrent.atomic.AtomicBoolean();
            final Runnable refreshOriginalGate=()->{
                AlertDialog current=productionDialog[0];
                if(current!=null&&current.isShowing())current.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(importingOriginals.isEmpty());
            };
            if(slots!=null)for(int i=0;i<slots.length();i++){
                final JSONObject slot=slots.getJSONObject(i);final String id=slot.getString("id");final android.widget.TextView selection=new android.widget.TextView(getContext());
                final boolean fixedNativeInputs=fixedInputs!=null&&fixedInputs.has("nativeInputs");
                JSONArray previous=originals.optJSONArray(id);
                if(previous!=null&&previous.length()>0)selection.setText(previous.length()+" retained original input(s)");
                android.widget.Button pick=new android.widget.Button(getContext());pick.setAllCaps(false);pick.setText("Choose "+slot.optString("label",id));pick.setEnabled(!fixedNativeInputs);
                pick.setOnClickListener(v->{
                    if(inputPicker==null){Toast.makeText(getContext(),"The opening host has not connected its granted document picker.",Toast.LENGTH_LONG).show();return;}
                    JSONArray allowed=slot.optJSONArray("acceptedMimeTypes");if(allowed==null)allowed=slot.optJSONArray("mimeTypes");
                    String[] types=new String[allowed==null?0:allowed.length()];for(int j=0;j<types.length;j++)types[j]=allowed.optString(j);
                    inputPicker.choose(types,slot.optBoolean("multiple"),uris->{
                        if(uris==null||uris.isEmpty())return;
                        final java.util.List<android.net.Uri> requested=new java.util.ArrayList<>(uris);
                        Runnable capture=()->{
                            if(closed||retiredOriginalForm.get()||!importingOriginals.add(id))return;
                            pick.setEnabled(false);selection.setText("Capturing the selected original…");refreshOriginalGate.run();
                            worker.execute(()->{
                                JSONArray handles=new JSONArray();Exception error=null;
                                try{
                                    long maximum=slot.getLong("maxBytes");
                                    if(!slot.optBoolean("multiple")&&requested.size()!=1)throw new IOException("Choose one original for "+slot.optString("label",id));
                                    if(slot.has("maximumItems")&&requested.size()>slot.getInt("maximumItems"))throw new IOException("Too many originals for "+slot.optString("label",id));
                                    for(android.net.Uri uri:requested){
                                        if(closed||retiredOriginalForm.get())return;
                                        String mime=getContext().getContentResolver().getType(uri);boolean admitted=types.length==0;
                                        for(String type:types)if(type.equals(mime)||(type.endsWith("/*")&&mime!=null&&mime.startsWith(type.substring(0,type.length()-1))))admitted=true;
                                        if(!admitted)throw new IOException("E_TYPE: the selected original does not match this native input slot");
                                        handles.put(new JSONObject(file.importGrantedUri(getContext(),uri,maximum)));
                                    }
                                }catch(Exception failure){error=failure;}
                                final Exception failure=error;
                                post(()->{
                                    if(closed||retiredOriginalForm.get())return;
                                    try{
                                        if(failure!=null)throw failure;
                                        originals.put(id,handles);selection.setText(handles.length()+" original input(s) selected");
                                    }catch(Exception invalid){
                                        JSONArray retained=originals.optJSONArray(id);
                                        selection.setText(retained!=null&&retained.length()>0?
                                            "Selection not changed. "+retained.length()+" previous original input(s) retained.":
                                            "No original was selected.");
                                        taskError(invalid);
                                    }finally{
                                        importingOriginals.remove(id);pick.setEnabled(true);refreshOriginalGate.run();
                                    }
                                });
                            });
                        };
                        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())capture.run();else post(capture);
                    });
                });form.addView(pick);form.addView(selection);
                if(!fixedNativeInputs){android.widget.Button clear=new android.widget.Button(getContext());clear.setAllCaps(false);clear.setText("Clear "+slot.optString("label",id));
                    clear.setOnClickListener(v->{if(!importingOriginals.contains(id)){originals.remove(id);selection.setText("No original selected");}});form.addView(clear);}
            }
            JSONArray parameters=descriptor.optJSONArray("parameterControls");java.util.LinkedHashMap<String,View> controls=new java.util.LinkedHashMap<>();
            final boolean historicalBenchmark=descriptor.optBoolean("historicalBenchmark");
            final java.util.ArrayList<View> baselineControls=new java.util.ArrayList<>();
            final android.widget.TextView sharedStudyNote=new android.widget.TextView(getContext());
            sharedStudyNote.setText("These controls and originals are applied to both exact revisions. Neither producer file is changed.");
            sharedStudyNote.setVisibility(View.GONE);
            if(historicalBenchmark)form.addView(sharedStudyNote);
            if(parameters!=null)for(int i=0;i<parameters.length();i++){
                JSONObject field=parameters.getJSONObject(i);String id=field.getString("id");
                if(fixedInputs!=null&&fixedInputs.has(id)){android.widget.TextView fixed=new android.widget.TextView(getContext());fixed.setText(field.optString("label",id)+": "+String.valueOf(fixedInputs.opt(id)));form.addView(fixed);continue;}
                final Object initial=inputs.has(id)&&!inputs.isNull(id)?inputs.get(id):field.opt("default");
                if(method!=null&&"count".equals(id)&&!method.isNull("fixedCount")){if(!directMethodology){android.widget.TextView fixed=new android.widget.TextView(getContext());fixed.setText("Population: "+method.getLong("fixedCount"));form.addView(fixed);}continue;}
                android.widget.TextView label=new android.widget.TextView(getContext());label.setText(field.optString("label",id));form.addView(label);
                View control;
                if("choice".equals(field.optString("type"))){android.widget.Spinner choices=new android.widget.Spinner(getContext());JSONArray options=field.getJSONArray("options");java.util.ArrayList<String> labels=new java.util.ArrayList<>();int chosen=0;
                    for(int j=0;j<options.length();j++){JSONObject option=options.getJSONObject(j);labels.add(option.optString("label",String.valueOf(option.get("value"))));if(option.get("value").equals(initial))chosen=j;}
                    choices.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));choices.setSelection(chosen);control=choices;
                }else if("boolean".equals(field.optString("type"))){android.widget.CheckBox value=new android.widget.CheckBox(getContext());value.setChecked(Boolean.TRUE.equals(initial));control=value;
                }else{EditText value=new EditText(getContext());value.setSingleLine(!field.optBoolean("multiline"));if(field.optBoolean("multiline"))value.setMinLines(3);value.setText(initial==null||initial==JSONObject.NULL?"":String.valueOf(initial));
                    if("number".equals(field.optString("type"))||"integer".equals(field.optString("type")))value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                    control=value;}
                control.setContentDescription(field.optString("label",id));controls.put(id,control);form.addView(control);
                final boolean baselineControl=historicalBenchmark&&id.startsWith("study.Baseline.");
                if(baselineControl){baselineControls.add(label);baselineControls.add(control);}
                // Only expose a range declared by the real operation. Keep
                // the precise typed field so the visual scale never narrows
                // the admitted numerical domain or silently changes a default.
                String numericType=field.optString("type");
                double minimum=field.optDouble("minimum",Double.NaN),maximum=field.optDouble("maximum",Double.NaN);
                if(control instanceof EditText&&("number".equals(numericType)||"integer".equals(numericType))&&Double.isFinite(minimum)&&Double.isFinite(maximum)&&maximum>minimum&&Double.isFinite(maximum-minimum)){
                    final boolean integer="integer".equals(numericType);
                    final double lo=integer?Math.ceil(minimum):minimum,hi=integer?Math.floor(maximum):maximum;
                    if(hi>lo&&(!integer||Math.abs(lo)<=9007199254740991d&&Math.abs(hi)<=9007199254740991d)){
                        final int steps=integer&&hi-lo<1000?(int)(hi-lo):1000;
                        EditText exact=(EditText)control;android.widget.SeekBar range=new android.widget.SeekBar(getContext());range.setMax(steps);
                        range.setContentDescription(field.optString("label",id)+" visual adjustment");
                        final Runnable synchronize=()->{try{double value=Double.parseDouble(exact.getText().toString().trim());
                            if(Double.isFinite(value)&&value>=lo&&value<=hi){range.setEnabled(true);range.setProgress((int)Math.round((value-lo)/(hi-lo)*steps));}else range.setEnabled(false);
                        }catch(NumberFormatException ignored){range.setEnabled(false);}};
                        range.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                            public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean user){if(user){double value=progress==steps?hi:lo+(hi-lo)*progress/steps;
                                exact.setText(integer?Long.toString(Math.round(value)):Double.toString(value));}}
                            public void onStartTrackingTouch(android.widget.SeekBar bar){}
                            public void onStopTrackingTouch(android.widget.SeekBar bar){}
                        });
                        exact.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                            public void onTextChanged(CharSequence s,int start,int before,int count){synchronize.run();}
                            public void afterTextChanged(android.text.Editable editable){}});
                        synchronize.run();form.addView(range);if(baselineControl)baselineControls.add(range);
                    }
                }
            }
            JSONArray offers=visibleContextSources(descriptor.optJSONArray("producers"));android.widget.Spinner producers=new android.widget.Spinner(getContext());
            if(descriptor.has("producerRole")&&!descriptor.isNull("producerRole")){
                java.util.ArrayList<String> labels=new java.util.ArrayList<>();if(offers!=null)for(int i=0;i<offers.length();i++){JSONObject offer=offers.getJSONObject(i);labels.add(offer.optString("profile","Executable")+" · "+offer.getString("operation"));}
                if(labels.isEmpty())labels.add("Attach a compatible executable to this file");
                producers.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));producers.setContentDescription("Actual native construction executable");
                if(directMethodology&&offers!=null&&offers.length()==1)producers.setSelection(0);else form.addView(producers);
            }
            JSONArray cooperation=descriptor.optJSONArray("cooperationSlots");
            java.util.LinkedHashMap<String,java.util.ArrayList<android.widget.CheckBox>> cooperationControls=new java.util.LinkedHashMap<>();
            final java.util.function.BooleanSupplier sharedStudy=()->{
                if(!historicalBenchmark)return false;
                if(fixedInputs!=null&&fixedInputs.optJSONObject("baselineSource")!=null)return true;
                java.util.ArrayList<android.widget.CheckBox> choices=cooperationControls.get("baselineSource");
                if(choices!=null)for(android.widget.CheckBox choice:choices)if(choice.isChecked())return true;
                return false;
            };
            final Runnable refreshBenchmark=()->{
                boolean shared=sharedStudy.getAsBoolean();
                for(View control:baselineControls)control.setVisibility(shared?View.GONE:View.VISIBLE);
                sharedStudyNote.setVisibility(shared?View.VISIBLE:View.GONE);
            };
            java.util.LinkedHashMap<String,java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.CheckBox>>> driverControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.SeekBar>>> periodControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<java.util.LinkedHashMap<String,EditText>>> intensityControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.CheckBox>>> featureControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.Spinner>>> lockControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<android.widget.Spinner>> themeControls=new java.util.LinkedHashMap<>();
            java.util.LinkedHashMap<String,java.util.ArrayList<android.widget.Spinner[]>> drawingControls=new java.util.LinkedHashMap<>();
            if(cooperation!=null)for(int i=0;i<cooperation.length();i++){
                JSONObject slot=cooperation.getJSONObject(i);String id=slot.getString("id");
                if(fixedInputs!=null&&fixedInputs.has(id)){android.widget.TextView note=new android.widget.TextView(getContext());note.setText(slot.optString("label",id)+": bound by this operation");form.addView(note);continue;}
                java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.CheckBox>> byOffer=new java.util.ArrayList<>();driverControls.put(id,byOffer);
                java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.SeekBar>> periodsByOffer=new java.util.ArrayList<>();periodControls.put(id,periodsByOffer);
                java.util.ArrayList<java.util.LinkedHashMap<String,EditText>> intensitiesByOffer=new java.util.ArrayList<>();intensityControls.put(id,intensitiesByOffer);
                java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.CheckBox>> featuresByOffer=new java.util.ArrayList<>();featureControls.put(id,featuresByOffer);
                java.util.ArrayList<java.util.LinkedHashMap<String,android.widget.Spinner>> locksByOffer=new java.util.ArrayList<>();lockControls.put(id,locksByOffer);
                java.util.ArrayList<android.widget.Spinner> themesByOffer=new java.util.ArrayList<>();themeControls.put(id,themesByOffer);
                android.widget.TextView heading=new android.widget.TextView(getContext());heading.setText(slot.optString("label",id));form.addView(heading);
                JSONArray compatible=visibleContextSources(slot.getJSONArray("offers"));java.util.ArrayList<android.widget.CheckBox> choices=new java.util.ArrayList<>();
                java.util.ArrayList<android.widget.Spinner[]> drawingChoices=new java.util.ArrayList<>();
                if(slot.optBoolean("nativeVectorResultChoice")||slot.optBoolean("nativeRetainedSceneChoice"))drawingControls.put(id,drawingChoices);
                for(int j=0;j<compatible.length();j++){
                    JSONObject offer=compatible.getJSONObject(j);android.widget.CheckBox choice=new android.widget.CheckBox(getContext());
                    String title=offer.isNull("title")?"":offer.optString("title");
                    if(title.isEmpty())title=offer.optString("profile","Knowledge")+" · "+offer.getString("namespace");
                    choice.setText(title);choice.setContentDescription(title);choices.add(choice);form.addView(choice);
                    java.util.LinkedHashMap<String,android.widget.CheckBox> driverChoices=new java.util.LinkedHashMap<>();byOffer.add(driverChoices);
                    java.util.LinkedHashMap<String,android.widget.SeekBar> periodChoices=new java.util.LinkedHashMap<>();periodsByOffer.add(periodChoices);
                    java.util.LinkedHashMap<String,EditText> intensityChoices=new java.util.LinkedHashMap<>();intensitiesByOffer.add(intensityChoices);
                    LinearLayout driverPane=new LinearLayout(getContext());driverPane.setOrientation(LinearLayout.VERTICAL);driverPane.setPadding(24,0,0,0);driverPane.setVisibility(View.GONE);
                    JSONArray drivers=offer.optJSONArray("driverChoices");
                    if(drivers!=null)for(int k=0;k<drivers.length();k++){
                        JSONObject driver=drivers.getJSONObject(k);String key=driver.getString("id");
                        android.widget.CheckBox item=new android.widget.CheckBox(getContext());
                        String detail=driver.isNull("effect")?"":" · "+driver.optString("effect");
                        if(!driver.isNull("target"))detail+="\nAffected source region: "+String.valueOf(driver.opt("target"));
                        if(!driver.isNull("period"))detail+="\nPeriod: "+String.valueOf(driver.opt("period"));
                        if(!driver.isNull("periodInterval"))detail+=" · allowed: "+String.valueOf(driver.opt("periodInterval"));
                        JSONArray dependencies=driver.optJSONArray("dependencies");
                        if(dependencies!=null&&dependencies.length()>0)detail+="\nRequires: "+dependencies.toString();
                        item.setText(driver.optString("label",key)+detail);item.setContentDescription(driver.optString("label",key)+detail);
                        item.setChecked(true);driverChoices.put(key,item);driverPane.addView(item);
                        LinearLayout driverParameters=new LinearLayout(getContext());driverParameters.setOrientation(LinearLayout.VERTICAL);
                        JSONArray periodOptions=driver.optJSONArray("periodOptions");
                        if(periodOptions!=null&&periodOptions.length()>0){
                            LinearLayout periodPane=new LinearLayout(getContext());periodPane.setOrientation(LinearLayout.VERTICAL);
                            android.widget.TextView periodLabel=new android.widget.TextView(getContext());periodLabel.setText("Period: automatic (within native interval)");
                            android.widget.SeekBar periodSlider=new android.widget.SeekBar(getContext());periodSlider.setMax(periodOptions.length());periodSlider.setProgress(0);
                            periodSlider.setContentDescription("Exact cycle period for "+driver.optString("label",key));
                            periodSlider.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                                public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean user){
                                    if(progress==0){periodLabel.setText("Period: automatic (within native interval)");return;}
                                    JSONArray pair=periodOptions.optJSONArray(progress-1);
                                    if(pair!=null)periodLabel.setText(String.format(java.util.Locale.getDefault(),"Period: %.4g s (%d/%d s)",pair.optDouble(0)/pair.optDouble(1),pair.optLong(0),pair.optLong(1)));
                                }
                                public void onStartTrackingTouch(android.widget.SeekBar bar){}
                                public void onStopTrackingTouch(android.widget.SeekBar bar){}
                            });
                            periodPane.addView(periodLabel);periodPane.addView(periodSlider);driverParameters.addView(periodPane);periodChoices.put(key,periodSlider);
                        }
                        JSONObject intensity=driver.optJSONObject("intensityControl");
                        if(intensity!=null){
                            double lower=intensity.getDouble("minimum"),upper=intensity.getDouble("maximum");
                            if(!Double.isFinite(lower)||!Double.isFinite(upper)||lower<0||lower>1||upper<1||upper<=lower)throw new IOException("Invalid actual Motion intensity interval");
                            android.widget.TextView intensityLabel=new android.widget.TextView(getContext());
                            EditText exact=new EditText(getContext());exact.setSingleLine(true);exact.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                            exact.setContentDescription("Exact intensity for "+driver.optString("label",key));exact.setText("1");
                            android.widget.SeekBar range=new android.widget.SeekBar(getContext());range.setMax(1000);range.setContentDescription("Movement intensity for "+driver.optString("label",key));
                            Runnable sync=()->{try{
                                double factor=Double.parseDouble(exact.getText().toString().trim());
                                if(!Double.isFinite(factor)||factor<lower||factor>upper)throw new IllegalArgumentException();
                                exact.setError(null);range.setProgress((int)Math.round((factor-lower)/(upper-lower)*1000.0));
                                intensityLabel.setText(factor==1.0?"Original amplitude (1×)":factor+"× authored harmonic amplitude");
                            }catch(RuntimeException invalid){exact.setError("Outside authored intensity interval");}};
                            range.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener(){
                                public void onProgressChanged(android.widget.SeekBar bar,int progress,boolean user){if(user)exact.setText(Double.toString(lower+(upper-lower)*progress/1000.0));}
                                public void onStartTrackingTouch(android.widget.SeekBar bar){}
                                public void onStopTrackingTouch(android.widget.SeekBar bar){}
                            });
                            exact.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence value,int start,int count,int after){}
                                public void onTextChanged(CharSequence value,int start,int before,int count){sync.run();}
                                public void afterTextChanged(android.text.Editable editable){}});
                            sync.run();driverParameters.addView(intensityLabel);driverParameters.addView(range);driverParameters.addView(exact);intensityChoices.put(key,exact);
                        }
                        driverPane.addView(driverParameters);
                        item.setOnCheckedChangeListener((button,checked)->driverParameters.setVisibility(checked?View.VISIBLE:View.GONE));
                    }
                    java.util.LinkedHashMap<String,android.widget.CheckBox> features=new java.util.LinkedHashMap<>();featuresByOffer.add(features);
                    JSONArray knowledge=offer.optJSONArray("knowledgeChoices");android.widget.Spinner versions=null;
                    java.util.LinkedHashMap<String,android.widget.Spinner> rosterChoices=new java.util.LinkedHashMap<>();locksByOffer.add(rosterChoices);
                    JSONObject roster=slot.optJSONObject("lockRoster");
                    if(roster!=null&&knowledge!=null){
                        JSONArray states=roster.getJSONArray("states");
                        java.util.ArrayList<String> labels=new java.util.ArrayList<>();labels.add("Automatic");
                        for(int k=0;k<states.length();k++)labels.add(states.getJSONObject(k).getString("label"));
                        JSONArray priorLocks=inputs.optJSONArray(roster.getString("input"));
                        for(int k=0;k<knowledge.length();k++){
                            JSONObject feature=knowledge.getJSONObject(k);String key=feature.getString("id");
                            android.widget.TextView label=new android.widget.TextView(getContext());label.setText(feature.optString("label",key));driverPane.addView(label);
                            android.widget.Spinner lock=new android.widget.Spinner(getContext());lock.setContentDescription(feature.optString("label",key)+" source lock");
                            lock.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));
                            if(priorLocks!=null)for(int r=0;r<priorLocks.length();r++){
                                JSONObject prior=priorLocks.getJSONObject(r);
                                if(!offer.getString("namespace").equals(prior.optString("namespace"))||!offer.getString("revision").equals(prior.optString("revision"))||!key.equals(prior.optString("feature")))continue;
                                for(int j2=0;j2<states.length();j2++)if(states.getJSONObject(j2).getString("id").equals(prior.optString("state")))lock.setSelection(j2+1);
                            }
                            rosterChoices.put(key,lock);driverPane.addView(lock);
                        }
                    }
                    if("characterSources".equals(id)&&knowledge!=null){
                        EditText filter=new EditText(getContext());filter.setSingleLine(true);filter.setHint("Find a Character feature");filter.setContentDescription("Find actual Character features");
                        driverPane.addView(filter);
                        android.widget.TextView count=new android.widget.TextView(getContext());count.setText("0 selected");driverPane.addView(count);
                        java.util.LinkedHashMap<String,String> search=new java.util.LinkedHashMap<>();
                        Runnable updateCount=()->{int n=0;for(android.widget.CheckBox field:features.values())if(field.isChecked())n++;count.setText(n+" selected");};
                        for(int k=0;k<knowledge.length();k++){
                            JSONObject feature=knowledge.getJSONObject(k);String key=feature.getString("id");
                            android.widget.CheckBox field=new android.widget.CheckBox(getContext());String label=feature.optString("label",key);
                            field.setText(label);field.setContentDescription(label);features.put(key,field);
                            android.widget.Spinner representation=new android.widget.Spinner(getContext());representation.setContentDescription("Representation of "+label);
                            java.util.ArrayList<String> representationLabels=new java.util.ArrayList<>();representationLabels.add("All corresponding representations");
                            JSONArray actualRepresentations=feature.optJSONArray("representations");for(int a=0;actualRepresentations!=null&&a<actualRepresentations.length();a++)representationLabels.add(actualRepresentations.getJSONObject(a).optString("label"));
                            representation.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,representationLabels));representation.setVisibility(View.GONE);field.setTag(representation);
                            search.put(key,(label+" "+feature.optString("role","")+" "+key).toLowerCase(java.util.Locale.ROOT));driverPane.addView(field);
                            driverPane.addView(representation);field.setOnCheckedChangeListener((button,checked)->{representation.setVisibility(checked?View.VISIBLE:View.GONE);updateCount.run();});
                        }
                        filter.addTextChangedListener(new android.text.TextWatcher(){
                            public void beforeTextChanged(CharSequence value,int start,int count,int after){}
                            public void onTextChanged(CharSequence value,int start,int before,int count){
                                String query=value.toString().trim().toLowerCase(java.util.Locale.ROOT);
                                for(java.util.Map.Entry<String,android.widget.CheckBox> row:features.entrySet()){boolean visible=search.get(row.getKey()).contains(query);row.getValue().setVisibility(visible?View.VISIBLE:View.GONE);((View)row.getValue().getTag()).setVisibility(visible&&row.getValue().isChecked()?View.VISIBLE:View.GONE);}
                            }
                            public void afterTextChanged(android.text.Editable editable){}
                        });
                    }else if("themeSource".equals(id)&&knowledge!=null){
                        versions=new android.widget.Spinner(getContext());java.util.ArrayList<String> labels=new java.util.ArrayList<>();labels.add("Choose version");
                        for(int k=0;k<knowledge.length();k++){JSONObject version=knowledge.getJSONObject(k);labels.add(version.optString("label",version.getString("id")));}
                        versions.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));
                        versions.setContentDescription("Exact Theme version");driverPane.addView(versions);
                        android.widget.TextView note=new android.widget.TextView(getContext());note.setText("Construct the first verified feasible native state within the actual search grant.");driverPane.addView(note);
                    }else if("styleKnowledgeSource".equals(id)){
                        android.widget.TextView note=new android.widget.TextView(getContext());note.setText("Apply this Art Style to an actual retained native depiction or constructed Theme. Protect any existing native features.");driverPane.addView(note);
                        versions=new android.widget.Spinner(getContext());java.util.ArrayList<String> labels=new java.util.ArrayList<>();labels.add("Constructed Theme / bound native subject");
                        JSONArray subjects=offer.optJSONArray("retainedSubjectChoices");for(int k=0;subjects!=null&&k<subjects.length();k++){JSONObject row=subjects.getJSONObject(k);labels.add(row.optString("label",row.getJSONObject("handle").getString("object")));}
                        versions.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));versions.setContentDescription("Actual retained native Style subject");driverPane.addView(versions);
                        LinearLayout protection=new LinearLayout(getContext());protection.setOrientation(1);driverPane.addView(protection);
                        versions.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                            public void onItemSelected(android.widget.AdapterView<?> parent,View item,int position,long itemId){
                                features.clear();protection.removeAllViews();if(position<=0||subjects==null)return;JSONObject row=subjects.optJSONObject(position-1);if(row==null)return;
                                JSONArray ids=row.optJSONArray("protectedFeatureChoices");for(int k=0;ids!=null&&k<ids.length();k++){
                                    String feature=ids.optString(k);android.widget.CheckBox protect=new android.widget.CheckBox(getContext());protect.setText(feature);protect.setContentDescription("Protect "+feature);features.put(feature,protect);protection.addView(protect);
                                }
                            }
                            public void onNothingSelected(android.widget.AdapterView<?> parent){features.clear();protection.removeAllViews();}
                        });
                    }
                    themesByOffer.add(versions);
                    final boolean selectableContext=!features.isEmpty()||versions!=null||"styleKnowledgeSource".equals(id);
                    form.addView(driverPane);
                    if(slot.optBoolean("nativeVectorResultChoice")){
                        JSONArray drawings=offer.optJSONArray("vectorDrawingOptions");if(drawings==null)drawings=new JSONArray();
                        final JSONArray available=drawings;
                        android.widget.Spinner drawing=new android.widget.Spinner(getContext()),layer=new android.widget.Spinner(getContext());
                        drawing.setContentDescription("Saved drawing");layer.setContentDescription("Layer to animate");
                        java.util.ArrayList<String> titles=new java.util.ArrayList<>();
                        for(int r=0;r<available.length();r++)titles.add(available.getJSONObject(r).getString("title"));
                        if(titles.isEmpty())titles.add("No compatible saved drawing");
                        drawing.setAdapter(new android.widget.ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_dropdown_item,titles));
                        drawing.setVisibility(View.GONE);layer.setVisibility(View.GONE);form.addView(drawing);form.addView(layer);
                        drawingChoices.add(new android.widget.Spinner[]{drawing,layer});
                        drawing.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                            public void onNothingSelected(android.widget.AdapterView<?> parent){}
                            public void onItemSelected(android.widget.AdapterView<?> parent,View value,int index,long key){
                                JSONObject selected=available.optJSONObject(index);
                                JSONArray layers=selected==null?null:selected.optJSONArray("layers");
                                java.util.ArrayList<String> names=new java.util.ArrayList<>();
                                if(layers!=null)for(int k=0;k<layers.length();k++)names.add(layers.optJSONObject(k).optString("label"));
                                layer.setAdapter(new android.widget.ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_dropdown_item,names));
                            }
                        });
                        choice.setEnabled(available.length()>0);
                        if(!choice.isEnabled()){
                            android.widget.TextView note=new android.widget.TextView(getContext());note.setText("No compatible saved editable drawing found.");form.addView(note);
                        }
                    }else if(slot.optBoolean("nativeRetainedSceneChoice")){
                        JSONArray scenes=offer.optJSONArray("retainedSceneOptions");if(scenes==null)scenes=new JSONArray();
                        android.widget.Spinner scene=new android.widget.Spinner(getContext());
                        scene.setContentDescription("Saved editable 3D scene");scene.setVisibility(View.GONE);
                        java.util.ArrayList<String> names=new java.util.ArrayList<>();
                        for(int k=0;k<scenes.length();k++)names.add(scenes.getJSONObject(k).getString("title"));
                        if(names.isEmpty())names.add("No saved editable 3D scene");
                        scene.setAdapter(new android.widget.ArrayAdapter<>(getContext(),android.R.layout.simple_spinner_dropdown_item,names));
                        drawingChoices.add(new android.widget.Spinner[]{scene});form.addView(scene);
                        choice.setEnabled(scenes.length()>0);
                        if(!choice.isEnabled()){android.widget.TextView note=new android.widget.TextView(getContext());
                            note.setText("No saved editable 3D scene found in this clip.");form.addView(note);}
                    }
                    final android.widget.Spinner[] exactPickers=drawingChoices.isEmpty()?null:drawingChoices.get(drawingChoices.size()-1);
                    choice.setOnCheckedChangeListener((button,checked)->{
                        if(checked&&!slot.optBoolean("multiple"))for(android.widget.CheckBox other:choices)if(other!=choice)other.setChecked(false);
                        if(exactPickers!=null)for(android.widget.Spinner picker:exactPickers)picker.setVisibility(checked?View.VISIBLE:View.GONE);
                        driverPane.setVisibility(checked&&(!driverChoices.isEmpty()||selectableContext)?View.VISIBLE:View.GONE);
                        if(historicalBenchmark&&"baselineSource".equals(id))refreshBenchmark.run();
                    });
                }
                if(compatible.length()==0){android.widget.TextView note=new android.widget.TextView(getContext());note.setText("Attach a compatible Knowledge file to make a selection.");form.addView(note);}
                cooperationControls.put(id,choices);
            }
            if(historicalBenchmark)refreshBenchmark.run();
            AlertDialog.Builder builder=new AlertDialog.Builder(getContext()).setTitle(protectedCorrection?"Correct selected text":descriptor.optString("title","Production request")).setView(scroll)
                .setNegativeButton("Close",null).setPositiveButton(protectedCorrection?"Correct":directMethodology?"Create":"Start",null);
            if(!single)builder.setNeutralButton("Retained tasks",(d,w)->showRetainedTasks(descriptor.optString("object",null),null));
            AlertDialog dialog=builder.create();
            productionDialog[0]=dialog;
            dialog.setOnDismissListener(ignored->retiredOriginalForm.set(true));
            if(!protectedCorrection&&(cooperation!=null&&cooperation.length()>0||descriptor.has("producerRole")&&!descriptor.isNull("producerRole")&&
                (!directMethodology||offers==null||offers.length()!=1))){
                android.widget.Button knowledge=new android.widget.Button(getContext());knowledge.setAllCaps(false);knowledge.setText("Choose contextual Knowledge");
                knowledge.setOnClickListener(v->showContextClips(descriptor,single,dialog,null));form.addView(knowledge,0);
            }
            dialog.setOnShowListener(d->{
                refreshOriginalGate.run();dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{
                if(!importingOriginals.isEmpty())throw new IOException("Wait for the selected originals to finish loading.");
                if(slots!=null)for(int i=0;i<slots.length();i++){JSONObject slot=slots.getJSONObject(i);if(slot.optBoolean("required")&&(originals.optJSONArray(slot.getString("id"))==null||originals.getJSONArray(slot.getString("id")).length()==0))throw new IOException("Choose "+slot.optString("label",slot.getString("id")));}
                final boolean sharedControls=sharedStudy.getAsBoolean();
                if(parameters!=null)for(int i=0;i<parameters.length();i++){JSONObject field=parameters.getJSONObject(i);String id=field.getString("id"),type=field.optString("type");View control=controls.get(id);if(control==null||sharedControls&&id.startsWith("study.Baseline."))continue;Object value;
                    if(control instanceof android.widget.Spinner)value=field.getJSONArray("options").getJSONObject(((android.widget.Spinner)control).getSelectedItemPosition()).get("value");
                    else if(control instanceof android.widget.CheckBox)value=((android.widget.CheckBox)control).isChecked();
                    else{String text=((EditText)control).getText().toString();if(("integer".equals(type)||"number".equals(type))&&field.optBoolean("nullable")&&text.trim().isEmpty())value=JSONObject.NULL;
                        else if("integer".equals(type))value=Long.parseLong(text.trim());else if("number".equals(type))value=Double.parseDouble(text.trim());else{if(field.has("maximumCharacters")&&text.codePointCount(0,text.length())>field.getLong("maximumCharacters"))throw new IOException(field.optString("label",id)+": exceeds the native text extent");value=field.optBoolean("nullable")&&text.isEmpty()?JSONObject.NULL:text;}
                        if(value instanceof Number){double number=((Number)value).doubleValue();if(!Double.isFinite(number)||field.has("minimum")&&number<field.getDouble("minimum")||field.has("maximum")&&number>field.getDouble("maximum"))throw new IOException(field.optString("label",id)+": outside the native control range");}}
                    if(field.has("contextPointer")){
                        if(!id.startsWith("theme.context"))throw new IOException("Unexpected scoped context control.");
                        JSONObject context=inputs.getJSONObject("context");
                        setExistingContextValue(context,field.getString("contextPointer"),value);
                    }else inputs.put(id,value);
                }
                JSONObject contract=descriptor.optJSONObject("contract"),roles=contract==null?null:contract.optJSONObject("inputs");
                if(protectedCorrection&&instruction.getText().toString().trim().isEmpty())throw new IOException("Describe the change to the selected passage.");
                if((!hiddenInstruction||protectedCorrection)&&!fixedInstruction&&(roles==null||roles.has("instruction")))inputs.put("instruction",instruction.getVisibility()==View.VISIBLE?instruction.getText().toString():"");
                if(methodology!=null)methodology.bind(inputs);
                if(themeComparison!=null)themeComparison.bind(inputs);
                if(roles!=null&&roles.has("nativeInputs")&&(fixedInputs==null||!fixedInputs.has("nativeInputs")))inputs.put("nativeInputs",originals);
                if(descriptor.has("producerRole")&&!descriptor.isNull("producerRole")){
                    if(offers==null||offers.length()==0)throw new IOException("Attach a compatible native executable before construction.");
                    if(producers.getSelectedItemPosition()<0)throw new IOException("Choose a compatible native executable.");
                    JSONObject offer=offers.getJSONObject(producers.getSelectedItemPosition()),producer=new JSONObject(),values=new JSONObject();
                    for(String key:new String[]{"namespace","revision","operation","constructionRole","lease","lease_epoch","generation","binding"})if(offer.has(key))producer.put(key,offer.get(key));
                    JSONObject producerRoles=offer.getJSONObject("contract").getJSONObject("inputs"),defaults=offer.optJSONObject("inputs");
                    for(java.util.Iterator<String> names=producerRoles.keys();names.hasNext();){String name=names.next();if(name.equals(offer.getString("constructionRole"))||name.equals("instruction")||name.equals("seed")||name.equals("revision"))continue;
                        if(name.equals("nativeInputs"))values.put(name,originals);else if(inputs.has(name))values.put(name,inputs.get(name));else if(defaults!=null&&defaults.has(name))values.put(name,defaults.get(name));else values.put(name,JSONObject.NULL);}
                    producer.put("inputs",values);inputs.put("producer",producer);
                }
                if(cooperation!=null)for(int i=0;i<cooperation.length();i++){
                    JSONObject slot=cooperation.getJSONObject(i);String id=slot.getString("id");JSONArray selected=new JSONArray(),compatible=visibleContextSources(slot.getJSONArray("offers"));
                    java.util.ArrayList<android.widget.CheckBox> choices=cooperationControls.get(id);
                    if(choices==null)continue; // signed fixed input
                    JSONArray selectedFeatures=new JSONArray();JSONObject selectedTheme=null,selectedStyle=null;
                    for(int j=0;j<choices.size();j++)if(choices.get(j).isChecked()){
                        JSONObject offer=compatible.getJSONObject(j),handle=new JSONObject();
                        for(String key:new String[]{"namespace","revision","operation","lease","lease_epoch","generation","selector","binding","object"})if(offer.has(key))handle.put(key,offer.get(key));
                        JSONObject related=slot.optJSONObject("requiredRelatedContracts");if(related!=null)for(java.util.Iterator<String> keys=related.keys();keys.hasNext();){String key=keys.next();handle.put(key,offer.getJSONObject(key));}
                        java.util.LinkedHashMap<String,android.widget.CheckBox> drivers=driverControls.get(id).get(j);
                        if(!drivers.isEmpty()){
                            JSONArray picked=new JSONArray();for(java.util.Map.Entry<String,android.widget.CheckBox> entry:drivers.entrySet())if(entry.getValue().isChecked())picked.put(entry.getKey());
                            if(picked.length()==0)throw new IOException("Select at least one movement in "+offer.optString("title","Motion"));
                            JSONArray declared=offer.getJSONArray("driverChoices");for(int k=0;k<declared.length();k++){
                                JSONObject driver=declared.getJSONObject(k);if(!drivers.get(driver.getString("id")).isChecked())continue;
                                JSONArray dependencies=driver.getJSONArray("dependencies");for(int q=0;q<dependencies.length();q++){
                                    String required=dependencies.getString(q);if(!drivers.containsKey(required)||!drivers.get(required).isChecked())throw new IOException(driver.optString("label",driver.getString("id"))+" requires "+required);
                                }
                            }
                            handle.put("drivers",picked);
                            JSONObject periods=new JSONObject();
                            java.util.LinkedHashMap<String,android.widget.SeekBar> sliders=periodControls.get(id).get(j);
                            for(int k=0;k<declared.length();k++){
                                JSONObject driver=declared.getJSONObject(k);String key=driver.getString("id");
                                android.widget.SeekBar slider=sliders.get(key);
                                if(drivers.get(key).isChecked()&&slider!=null&&slider.getProgress()>0)
                                    periods.put(key,driver.getJSONArray("periodOptions").getJSONArray(slider.getProgress()-1));
                            }
                            if(periods.length()>0)handle.put("periods",periods);
                            JSONObject intensities=new JSONObject();java.util.LinkedHashMap<String,EditText> amplitude=intensityControls.get(id).get(j);
                            for(int k=0;k<declared.length();k++){
                                JSONObject driver=declared.getJSONObject(k);String key=driver.getString("id");EditText exact=amplitude.get(key);
                                if(!drivers.get(key).isChecked()||exact==null)continue;
                                double factor=Double.parseDouble(exact.getText().toString().trim());JSONObject bounds=driver.getJSONObject("intensityControl");
                                if(!Double.isFinite(factor)||factor<bounds.getDouble("minimum")||factor>bounds.getDouble("maximum"))throw new IOException("Intensity outside the actual Motion interval");
                                if(factor!=1.0)intensities.put(key,factor);
                            }
                            if(intensities.length()>0)handle.put("intensities",intensities);
                        }
                        if("characterSources".equals(id)){
                            java.util.LinkedHashMap<String,android.widget.CheckBox> features=featureControls.get(id).get(j);int n=0;
                            for(java.util.Map.Entry<String,android.widget.CheckBox> feature:features.entrySet())if(feature.getValue().isChecked()){
                                Object representationId=JSONObject.NULL;int selectedRepresentation=((android.widget.Spinner)feature.getValue().getTag()).getSelectedItemPosition();
                                if(selectedRepresentation>0){JSONArray rows=offer.getJSONArray("knowledgeChoices");JSONObject actualFeature=null;for(int a=0;a<rows.length();a++)if(feature.getKey().equals(rows.getJSONObject(a).getString("id"))){actualFeature=rows.getJSONObject(a);break;}
                                    if(actualFeature==null)throw new IOException("Selected Character feature no longer exists");representationId=actualFeature.getJSONArray("representations").getJSONObject(selectedRepresentation-1).getString("id");}
                                selectedFeatures.put(new JSONObject().put("namespace",offer.getString("namespace")).put("revision",offer.getString("revision"))
                                    .put("feature",feature.getKey()).put("representation",representationId).put("conditioningPaths",new JSONArray()));n++;
                            }
                            if(n==0)throw new IOException("Choose actual features of each selected Character.");
                        }else if("themeSource".equals(id)){
                            android.widget.Spinner versions=themeControls.get(id).get(j);
                            if(versions==null||versions.getSelectedItemPosition()<=0)throw new IOException("Choose an actual Theme version.");
                            JSONObject search=offer.getJSONObject("themeSearch");String version=offer.getJSONArray("knowledgeChoices").getJSONObject(versions.getSelectedItemPosition()-1).getString("id");
                            selectedTheme=new JSONObject(search.toString()).put("version",version).put("context",new JSONObject()).put("conditioningPaths",new JSONArray()).put("directRealization","conditioning");
                        }else if("styleKnowledgeSource".equals(id)){
                            android.widget.Spinner subjects=themeControls.get(id).get(j);int selectedSubject=subjects==null?0:subjects.getSelectedItemPosition();
                            Object subjectSource=JSONObject.NULL;JSONArray protectedFeatures=new JSONArray();
                            if(selectedSubject>0){subjectSource=offer.getJSONArray("retainedSubjectChoices").getJSONObject(selectedSubject-1).getJSONObject("handle");
                                for(java.util.Map.Entry<String,android.widget.CheckBox> feature:featureControls.get(id).get(j).entrySet())if(feature.getValue().isChecked())protectedFeatures.put(feature.getKey());}
                            selectedStyle=new JSONObject().put("subject",JSONObject.NULL).put("subjectSource",subjectSource).put("subjectPath","").put("protectedFeatures",protectedFeatures).put("conditioningPaths",new JSONArray()).put("directRealization","conditioning");
                        }
                        if(slot.optBoolean("nativeVectorResultChoice")){
                            android.widget.Spinner[] pickers=drawingControls.get(id).get(j);
                            JSONObject drawing=offer.getJSONArray("vectorDrawingOptions").getJSONObject(pickers[0].getSelectedItemPosition());
                            JSONObject paintLayer=drawing.getJSONArray("layers").getJSONObject(pickers[1].getSelectedItemPosition());
                            inputs.put("drawingObject",drawing.getString("object"));inputs.put("vectorLayer",paintLayer.getInt("value"));
                        }else if(slot.optBoolean("nativeRetainedSceneChoice")){
                            android.widget.Spinner picker=drawingControls.get(id).get(j)[0];
                            JSONObject scene=offer.getJSONArray("retainedSceneOptions").getJSONObject(picker.getSelectedItemPosition());
                            inputs.put("retainedSceneObject",scene.getString("object"));
                        }
                        selected.put(handle);
                    }
                    JSONObject roster=slot.optJSONObject("lockRoster");
                    if(roster!=null){
                        JSONArray locks=new JSONArray();JSONArray states=roster.getJSONArray("states");
                        for(int j=0;j<choices.size();j++)if(choices.get(j).isChecked()){
                            JSONObject offer=compatible.getJSONObject(j);
                            for(java.util.Map.Entry<String,android.widget.Spinner> row:lockControls.get(id).get(j).entrySet()){
                                int chosen=row.getValue().getSelectedItemPosition();
                                if(chosen>0)locks.put(new JSONObject().put("namespace",offer.getString("namespace")).put("revision",offer.getString("revision"))
                                    .put("feature",row.getKey()).put("state",states.getJSONObject(chosen-1).getString("id")));
                            }
                        }
                        inputs.put(roster.getString("input"),locks);
                    }
                    if("characterSources".equals(id))inputs.put("characterSelections",selectedFeatures);
                    else if("themeSource".equals(id))inputs.put("themeSelection",selectedTheme==null?JSONObject.NULL:selectedTheme);
                    else if("styleKnowledgeSource".equals(id))inputs.put("styleSelection",selectedStyle==null?JSONObject.NULL:selectedStyle);
                    if(slot.optBoolean("required")&&selected.length()==0)throw new IOException("Choose "+slot.optString("label",id));
                    if(!slot.optBoolean("multiple")&&selected.length()>1||slot.has("maximumSelections")&&selected.length()>slot.getInt("maximumSelections"))throw new IOException("Too many files selected for "+slot.optString("label",id));
                    inputs.put(id,slot.optBoolean("multiple")?selected:selected.length()==0?JSONObject.NULL:selected.get(0));
                }
                if(descriptor.optBoolean("studyForm")){
                    JSONObject baseline=new JSONObject(),candidate=new JSONObject();
                    for(int i=0;parameters!=null&&i<parameters.length();i++){
                        JSONObject field=parameters.getJSONObject(i);String id=field.getString("id");
                        if(!inputs.has(id))continue;
                        if(id.startsWith("study.Baseline."))baseline.put(id.substring("study.Baseline.".length()),inputs.get(id));
                        else if(id.startsWith("study.Candidate."))candidate.put(id.substring("study.Candidate.".length()),inputs.get(id));
                    }
                    if(sharedControls)baseline=new JSONObject(candidate.toString());
                    if(slots!=null&&slots.length()>0){
                        baseline.put("nativeInputs",originals);candidate.put("nativeInputs",new JSONObject(originals.toString()));
                    }
                    inputs.put("baselineInputs",baseline);inputs.put("candidateInputs",candidate);
                }
                // Signed fixed inputs remain exactly as prepared. Filter UI-only
                // fields against the actual ordinary/task request contract.
                if(fixedInputs!=null)for(java.util.Iterator<String> names=fixedInputs.keys();names.hasNext();){String name=names.next();
                    if(inputs.has(name)&&!java.util.Objects.equals(inputs.get(name),fixedInputs.get(name))&&!inputs.get(name).toString().equals(fixedInputs.get(name).toString()))throw new IOException("The form conflicts with a signed input: "+name);
                    inputs.put(name,fixedInputs.get(name));}
                if(roles!=null){JSONObject bound=new JSONObject();for(java.util.Iterator<String> names=roles.keys();names.hasNext();){String name=names.next();if(inputs.has(name))bound.put(name,inputs.get(name));}
                    for(java.util.Iterator<String> names=inputs.keys();names.hasNext();){String name=names.next();if(!roles.has(name)&&fixedInputs!=null&&fixedInputs.has(name))bound.put(name,inputs.get(name));}
                    // Preserve the local JSONObject captured by the listener.
                    for(java.util.Iterator<String> names=inputs.keys();names.hasNext();){names.next();names.remove();}
                    for(java.util.Iterator<String> names=bound.keys();names.hasNext();){String name=names.next();inputs.put(name,bound.get(name));}}
                JSONObject request=new JSONObject().put("method",single?"derivativeAction":"derivativeTask").put("operation",single?"invoke":"start").put("namespace",descriptor.getString("namespace"))
                    .put("revision",descriptor.getString("revision")).put("expected",descriptor.getString("revision")).put("object",descriptor.getString("object")).put("action",descriptor.getString("action"))
                    .put("selection",descriptor.opt("selection")).put("inputs",inputs);
                dialog.dismiss();if(single)runAction(request,supportsStudies?studies:null);else render(request.toString());
            }catch(Exception e){taskError(e);}});});dialog.show();
        }catch(Exception e){taskError(e);}
    }
    private void showContextClips(JSONObject descriptor,boolean single,AlertDialog production,JSONArray after){
        if(closed||!production.isShowing())return;
        worker.execute(()->{try{
            JSONObject request=new JSONObject().put("method","nativeContextClips").put("operation","list").put("expected",descriptor.getString("revision")).put("limit",12);
            if(after!=null)request.put("after",after);
            JSONObject page=new JSONObject(file.request(request.toString()));
            if(!"asterion.context-clips/1".equals(page.getString("protocol"))||!descriptor.getString("revision").equals(page.getString("receiverRevision")))throw new IOException("The receiving workspace revision changed.");
            post(()->{if(closed||!production.isShowing())return;try{
                android.widget.LinearLayout content=new android.widget.LinearLayout(getContext());content.setOrientation(1);
                android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(content);
                android.widget.TextView intro=new android.widget.TextView(getContext());
                intro.setText("Select an independently authorized Knowledge or Executable source. Changing context refreshes this production form; unsaved form controls will reset.");content.addView(intro);
                AlertDialog choices=new AlertDialog.Builder(getContext()).setTitle("Contextual Knowledge").setView(scroll).setNegativeButton("Close",null).create();
                JSONArray entries=visibleContextSources(page.getJSONArray("entries"));
                if(inputPicker!=null&&page.optBoolean("attachmentAvailable")&&page.optLong("maximumAttachmentBytes")>0){
                    android.widget.Button attach=new android.widget.Button(getContext());attach.setAllCaps(false);attach.setText("Attach independent Asterion file");content.addView(attach);
                    attach.setOnClickListener(v->inputPicker.choose(new String[]{"*/*"},false,originals->{
                        if(closed||!production.isShowing()||originals.size()!=1)return;
                        attach.setEnabled(false);worker.execute(()->{try{
                            JSONObject result=new JSONObject(file.attachGrantedUri(getContext(),originals.get(0),page.getLong("maximumAttachmentBytes"),descriptor.getString("revision")));
                            if(!result.optBoolean("attached")||!descriptor.getString("revision").equals(result.getJSONObject("recipient").getString("revision")))
                                throw new IOException("E_INTEGRITY: exact independent context attachment was not admitted");
                            JSONObject prepared=refreshContextForm(descriptor,single);
                            post(()->{if(!closed){choices.dismiss();production.dismiss();editTask(prepared);}});
                        }catch(Exception e){post(()->{if(!closed){attach.setEnabled(true);taskError(e);}});}});
                    }));
                }
                if(entries.length()==0){android.widget.TextView empty=new android.widget.TextView(getContext());
                    empty.setText("No user-selectable source on this page. Existing signed machine context is retained.");content.addView(empty);}
                for(int i=0;i<entries.length();i++){
                    final JSONObject entry=entries.getJSONObject(i);
                    android.widget.TextView info=new android.widget.TextView(getContext());
                    String title=entry.isNull("title")?entry.getString("namespace"):entry.optString("title");
                    info.setText(title+" · "+entry.optString("profile","Source")+"\n"+entry.optString("purpose",entry.optString("state"))+
                        "\n"+(entry.optBoolean("selected")?"In context":"Not in context")+"\n"+entry.optString("revision")+
                        (entry.has("sourceVerified")&&!entry.optBoolean("sourceVerified")?"\nOriginal verified only on selection":""));
                    info.setTextIsSelectable(true);content.addView(info);
                    final boolean selected=entry.optBoolean("selected");
                    android.widget.Button choose=new android.widget.Button(getContext());choose.setAllCaps(false);choose.setText(selected?"Detach from task context":"Select for task context");
                    choose.setEnabled(selected||entry.optBoolean("available"));content.addView(choose);
                    choose.setOnClickListener(v->{choose.setEnabled(false);worker.execute(()->{try{
                        ContextSourceResolver resolver=contextSourceResolver;
                        if(!selected&&resolver!=null&&entry.has("sourceVerified")&&!entry.getBoolean("sourceVerified"))
                            resolver.prepare(entry.getString("namespace"),entry.getString("revision"));
                        JSONObject command=new JSONObject().put("method","nativeContextClips").put("operation",selected?"detach":"select").put("expected",descriptor.getString("revision"))
                            .put("sourceNamespace",entry.getString("namespace")).put("sourceRevision",entry.getString("revision"));
                        JSONObject changed=new JSONObject(file.request(command.toString()));
                        if(selected?!changed.optBoolean("detached"):!changed.optBoolean("attached"))throw new IOException("The selected source context did not change.");
                        if(resolver!=null)resolver.selected(entry.getString("namespace"),entry.getString("revision"),!selected);
                        JSONObject form=refreshContextForm(descriptor,single);
                        post(()->{if(!closed){choices.dismiss();production.dismiss();editTask(form);}});
                    }catch(Exception e){post(()->{if(!closed){choices.dismiss();production.dismiss();taskError(e);refresh();}});}});});
                }
                JSONArray next=page.optJSONArray("after");
                if(next!=null){android.widget.Button more=new android.widget.Button(getContext());more.setAllCaps(false);more.setText("Next sources");
                    more.setOnClickListener(v->{choices.dismiss();showContextClips(descriptor,single,production,next);});content.addView(more);}
                if(after!=null){android.widget.Button first=new android.widget.Button(getContext());first.setAllCaps(false);first.setText("First sources");
                    first.setOnClickListener(v->{choices.dismiss();showContextClips(descriptor,single,production,null);});content.addView(first);}
                choices.show();
            }catch(Exception e){taskError(e);}});
        }catch(Exception e){post(()->taskError(e));}});
    }
    private JSONObject refreshContextForm(JSONObject descriptor,boolean single)throws Exception{
        JSONObject refresh=new JSONObject().put("method",single?"derivativeAction":"derivativeTask").put("operation","prepare")
            .put("namespace",descriptor.getString("namespace")).put("revision",descriptor.getString("revision")).put("expected",descriptor.getString("revision"))
            .put("object",descriptor.getString("object")).put("action",descriptor.getString("action")).put("selection",descriptor.opt("selection"));
        JSONObject prepared=new JSONObject(file.request(refresh.toString()));
        JSONObject form=prepared.optJSONObject(single?"actionPrompt":"taskPrompt");
        if(form==null)throw new IOException("The actual production operation could not be refreshed.");return form;
    }
    private void runAction(JSONObject request,VisualKnowledge studies){
        if(closed)return;
        AlertDialog progress=new AlertDialog.Builder(getContext()).setTitle("Creating native output")
            .setMessage("The selected file is carrying out its production request.").setCancelable(false)
            .setNegativeButton("Cancel",(dialog,which)->file.cancel()).create();progress.show();
        worker.execute(()->{try{
            if(studies!=null){
                JSONArray operators=new JSONArray(studies.resolve());
                if(operators.length()>0)request.getJSONObject("inputs").put("visualKnowledge",operators);
                if(closed)return;
            }
            JSONObject output=new JSONObject(file.request(request.toString()));
            ProductionObserver observer=productionObserver;
            if(observer!=null)try{observer.completed(file,output.toString());}
                catch(IOException retention){post(()->{if(!closed)taskError(retention);});}
            post(()->{progress.dismiss();if(closed)return;
                if("asterion.native-creator/1".equals(output.optString("protocol"))){showCreator(output,true);return;}
                if("asterion.native-research/1".equals(output.optString("protocol"))){researchPane.show(output);return;}
                if("asterion.native-collection/1".equals(output.optString("protocol"))){collectionPane.show(output,true);return;}
                JSONArray produced=output.optJSONArray("outputs"),objects=output.optJSONArray("objects"),artifacts=output.optJSONArray("artifacts");
                if((produced!=null&&produced.length()>0)||(objects!=null&&objects.length()>0)||(artifacts!=null&&artifacts.length()>0))showTaskOutputs(output);
                else if(output.optJSONArray("values")!=null)showWrittenCandidates(output);
                else{Toast.makeText(getContext(),output.optString("state",output.optString("status","No retained native output"))+(output.has("reason")?": "+output.optString("reason"):""),Toast.LENGTH_LONG).show();refresh();}
            });
        }catch(Exception error){post(()->{progress.dismiss();if(!closed){taskError(error);refresh();}});}});
    }
    private void showWrittenCandidates(JSONObject output){
        try{
            JSONArray values=output.getJSONArray("values");
            java.util.ArrayList<String> documents=new java.util.ArrayList<>();
            java.util.ArrayList<String> labels=new java.util.ArrayList<>();
            StringBuilder cues=new StringBuilder();
            for(int i=0;i<values.length();i++){
                JSONObject value=values.getJSONObject(i).optJSONObject("value");
                if(value!=null&&value.opt("text") instanceof String&&!value.getString("text").isEmpty()){
                    documents.add(value.getString("text"));
                    JSONObject evidence=values.getJSONObject(i).optJSONObject("knowledge");
                    String label="Candidate "+documents.size();
                    if(evidence!=null){
                        if(documents.size()==1&&evidence.optJSONArray("paths")!=null){
                            JSONArray paths=evidence.getJSONArray("paths");
                            JSONArray sources=evidence.getJSONArray("sources");
                            for(int j=0;j<sources.length();j++){
                                JSONObject source=sources.getJSONObject(j);
                                String revision=source.getString("revision");
                                cues.append(source.getString("profile")).append(" · ").append(revision,0,Math.min(12,revision.length())).append("\n");
                            }
                            for(int j=0;j<paths.length();j++){
                                JSONObject path=paths.getJSONObject(j);
                                cues.append(path.getInt("depth")).append(" · ").append(path.getString("profile")).append(" · ")
                                    .append(path.getJSONArray("when").join(" + ").replace("\"", ""))
                                    .append(" → ").append(path.getString("associate")).append(" · ")
                                    .append(path.getInt("support")).append(" supporting, ").append(path.getInt("exceptions")).append(" exceptions\n");
                            }
                            JSONArray withheld=evidence.getJSONArray("withheld");
                            if(withheld.length()>0)cues.append("Insufficient agreement · ").append(withheld.join(", ").replace("\"", "")).append("\n");
                        }
                        JSONArray matched=evidence.getJSONArray("matched");
                        label+=evidence.getJSONArray("activated").length()==0?" · no matching cues":
                            matched.length()==0?" · no associated terms":" · "+matched.join(", ").replace("\"", "");
                    }
                    labels.add(label);
                }
            }
            if(documents.isEmpty()){Toast.makeText(getContext(),"No text candidate was returned by the intelligence.",Toast.LENGTH_LONG).show();return;}
            android.widget.LinearLayout column=new android.widget.LinearLayout(getContext());column.setOrientation(1);
            android.widget.TextView state=new android.widget.TextView(getContext());
            state.setText(output.optBoolean("complete")?"Generated candidates · quality pending review":"Partial candidates · bounded search stopped");column.addView(state);
            if(cues.length()>0){
                android.widget.Button inspect=new android.widget.Button(getContext());
                inspect.setText("Inspect writing associations");
                inspect.setOnClickListener(v->new AlertDialog.Builder(getContext()).setTitle("Observed associations · factual status unknown")
                    .setMessage(cues.toString()).setPositiveButton("Close",null).show());
                column.addView(inspect);
            }
            android.widget.Spinner choices=new android.widget.Spinner(getContext());

            choices.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));column.addView(choices);
            android.widget.TextView text=new android.widget.TextView(getContext());text.setTextIsSelectable(true);text.setText(documents.get(0));
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(text);column.addView(scroll);
            choices.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                public void onItemSelected(android.widget.AdapterView<?> parent,View view,int position,long id){text.setText(documents.get(position));}
                public void onNothingSelected(android.widget.AdapterView<?> parent){}
            });
            AlertDialog dialog=new AlertDialog.Builder(getContext()).setTitle("Writing").setView(column)
                .setNegativeButton("Close",null).setPositiveButton("Export text",null).create();
            dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(outputPicker==null){taskError(new IOException("Choose an export destination through the host workspace."));return;}
                final byte[] bytes=documents.get(choices.getSelectedItemPosition()).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                outputPicker.choose("text/plain","writing.txt",uri->{if(uri==null||closed)return;worker.execute(()->{
                    try{
                        try(java.io.OutputStream out=getContext().getContentResolver().openOutputStream(uri,"wt")){
                            if(out==null)throw new IOException("Text destination unavailable");out.write(bytes);out.flush();
                        }
                        try(java.io.InputStream input=getContext().getContentResolver().openInputStream(uri)){
                            if(input==null)throw new IOException("Could not reopen the written text");
                            byte[] block=new byte[8192];int offset=0,count;
                            while((count=input.read(block))!=-1){if(count>bytes.length-offset)throw new IOException("Text export extent differs");
                                for(int i=0;i<count;i++)if(block[i]!=bytes[offset+i])throw new IOException("Text export bytes differ");offset+=count;}
                            if(offset!=bytes.length)throw new IOException("Text export is incomplete");
                        }
                        post(()->{if(!closed)Toast.makeText(getContext(),"Text exported and read back",Toast.LENGTH_SHORT).show();});
                    }catch(Exception error){post(()->{if(!closed)taskError(error);});}
                });});
            }));dialog.show();
        }catch(Exception error){taskError(error);}
    }
    private void taskError(Exception error){if(!closed)Toast.makeText(getContext(),String.valueOf(error.getMessage()),Toast.LENGTH_LONG).show();}
    private void showCreator(JSONObject value,boolean run){
        if(closed)return;
        try{
            if(creatorPane!=null&&creatorPane.matches(value)){creatorPane.open(run);return;}
            if(creatorPane!=null&&creatorPane.control.outstanding()){
                taskError(new IOException("Wait for the current construction checkpoint before opening another job."));return;
            }
            CreatorPanel next=new CreatorPanel(value);
            if(creatorPane!=null)creatorPane.close();
            creatorPane=next;next.open(run);
        }catch(Exception error){taskError(error);}
    }
    // Source pins, individual job authority and checkpoint retention remain
    // in nativeAcquisition. This cursor only interleaves one approved UI
    // slice at a time; it does not author curricula or resume paused jobs.
    static final class AcquisitionBatchCursor {
        final java.util.List<String> jobs;
        int next;
        AcquisitionBatchCursor(java.util.List<String> jobs){this.jobs=checkedRoster(jobs);}
        static java.util.List<String> checkedRoster(java.util.List<String> jobs){
            if(jobs==null||jobs.isEmpty()||jobs.size()>16)
                throw new IllegalArgumentException("Select one to sixteen existing authorized acquisition jobs.");
            java.util.LinkedHashSet<String> exact=new java.util.LinkedHashSet<>();
            for(String job:jobs){
                if(job==null||!job.matches("[A-Za-z0-9_-]{1,128}")||!exact.add(job))
                    throw new IllegalArgumentException("The acquisition roster contains an invalid or duplicate job.");
            }
            return java.util.Collections.unmodifiableList(new java.util.ArrayList<>(exact));
        }
        static <T> java.util.Map<String,T> isolatedRoster(java.util.Map<String,T> supplied){
            if(supplied==null)throw new IllegalArgumentException("Select existing authorized acquisition sessions.");
            java.util.Map<String,T> copy=new java.util.LinkedHashMap<>(supplied);
            checkedRoster(new java.util.ArrayList<>(copy.keySet()));
            java.util.IdentityHashMap<T,Boolean> distinct=new java.util.IdentityHashMap<>();
            for(T receiver:copy.values()){
                if(receiver==null||distinct.put(receiver,Boolean.TRUE)!=null)
                    throw new IllegalArgumentException("Each acquisition job needs its own isolated native session.");
            }
            return java.util.Collections.unmodifiableMap(copy);
        }
        String choose(java.util.function.Predicate<String> canAdvance){
            for(int i=0;i<jobs.size();i++){
                String candidate=jobs.get(next);
                next=(next+1)%jobs.size();
                if(canAdvance.test(candidate))return candidate;
            }
            return null;
        }
        static boolean eligible(String status,boolean blocked){return !blocked&&"active".equals(status);}
    }
    private final class AcquisitionBatchPanel {
        final AcquisitionBatchCursor cursor;
        final java.util.Map<String,NativePackage> receivers;
        final String namespace,revision;
        final AlertDialog dialog;
        final android.widget.TextView detail;
        final android.widget.Button start,pause;
        final java.util.Map<String,JSONObject> states=new java.util.HashMap<>();
        final java.util.Map<String,String> failures=new java.util.HashMap<>();
        final java.util.Set<String> indexes=new java.util.HashSet<>();
        int inspectAt=-1;
        String lastAcquired;
        boolean inFlight,driving,runAfterInspect;
        AcquisitionBatchPanel(java.util.Map<String,NativePackage> jobs,String namespace,String revision){
            receivers=jobs;cursor=new AcquisitionBatchCursor(new java.util.ArrayList<>(jobs.keySet()));
            this.namespace=namespace;this.revision=revision;
            LinearLayout body=new LinearLayout(getContext());body.setOrientation(LinearLayout.VERTICAL);
            detail=conversationText("");detail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(detail);
            start=control(body,"Start selected jobs",()->inspect(true));
            pause=control(body,"Pause this batch",()->{runAfterInspect=false;driving=false;update();});
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(body);
            dialog=new AlertDialog.Builder(getContext()).setTitle("Acquire competence across selected jobs")
                .setView(scroll).setNegativeButton("Close panel",null).create();
        }
        android.widget.Button control(LinearLayout layout,String title,Runnable run){
            android.widget.Button button=new android.widget.Button(getContext());button.setAllCaps(false);button.setText(title);
            button.setOnClickListener(v->run.run());layout.addView(button);return button;
        }
        boolean matches(java.util.Map<String,NativePackage> jobs,String source,String pin){
            return receivers.equals(jobs)&&namespace.equals(source)&&revision.equals(pin);
        }
        boolean active(){return inFlight||driving||inspectAt>=0;}
        void open(){dialog.show();if(!active())inspect(false);}
        void close(){driving=false;runAfterInspect=false;inspectAt=-1;dialog.dismiss();}
        void inspect(boolean run){
            if(active())return;
            runAfterInspect=run;inspectAt=0;lastAcquired=null;failures.clear();indexes.clear();states.clear();dispatch();
        }
        String status(String job){JSONObject state=states.get(job);return state==null?"":state.optString("status");}
        boolean allowed(String job){return AcquisitionBatchCursor.eligible(status(job),failures.containsKey(job));}
        void dispatch(){
            if(closed||acquisitionBatch!=this||inFlight)return;
            if(inspectAt==cursor.jobs.size()){
                inspectAt=-1;driving=runAfterInspect;runAfterInspect=false;
            }
            final String operation=inspectAt>=0?"inspect":"advance";
            final String job=inspectAt>=0?cursor.jobs.get(inspectAt++):
                driving?cursor.choose(this::allowed):null;
            if(job==null){driving=false;update();return;}
            JSONObject previous=states.get(job);
            final long sequence=previous==null?-1:previous.optLong("sequence",-1);
            final String sibling="advance".equals(operation)&&lastAcquired!=null&&!lastAcquired.equals(job)?lastAcquired:null;
            inFlight=true;update();
            worker.execute(()->{
                try{
                    JSONObject value=requestAcquisition(receivers.get(job),operation,job,namespace,revision,sibling);
                    final boolean preparing="asterion.nexus-acquisition-index-frontier/1".equals(value.getString("protocol"));
                    if(!preparing&&"advance".equals(operation)){
                        long next=value.getLong("sequence");
                        if(next<sequence||("active".equals(value.optString("status"))&&next==sequence))
                            throw new IOException("The native checkpoint did not advance.");
                    }
                    main.post(()->{
                        if(closed||acquisitionBatch!=this)return;
                        inFlight=false;
                        if(preparing)indexes.add(job);
                        else{
                            indexes.remove(job);states.put(job,value);
                            if("advance".equals(operation)&&"active".equals(value.optString("status")))lastAcquired=job;
                        }
                        dispatch();
                    });
                }catch(Exception failure){
                    main.post(()->{
                        if(closed||acquisitionBatch!=this)return;
                        inFlight=false;indexes.remove(job);failures.put(job,String.valueOf(failure.getMessage()));dispatch();
                    });
                }
            });
        }
        void update(){
            start.setEnabled(!active()&&(!failures.isEmpty()||cursor.jobs.stream().anyMatch(this::allowed)));
            start.setText(failures.isEmpty()?"Start or continue selected jobs":"Retry and continue selected jobs");
            pause.setEnabled(driving||runAfterInspect);
            StringBuilder message=new StringBuilder("Each job keeps its own authorized source, progress, and candidate. Paused jobs must be resumed individually.");
            for(String job:cursor.jobs){
                JSONObject state=states.get(job);String error=failures.get(job);
                message.append("\n").append(job);
                if(state!=null)message.append(" · ").append(state.optString("derivative")).append(" · ").append(status(job))
                    .append(" · checkpoint ").append(state.optLong("sequence"));
                if(indexes.contains(job))message.append(" · preparing its source index");
                if("complete".equals(status(job)))message.append(" · candidate not published");
                if(error!=null)message.append(" · stopped: ").append(error);
            }
            detail.setText(message.toString());
        }
    }
    // A single native slice per executor turn. Closing the panel does not
    // cancel work on a live package; closing the package ends this driver and
    // the signed journal remains the authority on the next open.
    private final class AcquisitionPanel{
        final String job,namespace,revision;
        final AlertDialog dialog;
        final android.widget.TextView detail;
        final android.widget.Button start,pause,cancel;
        JSONObject current,index;
        String command,error;
        String inFlight;
        boolean driving;
        AcquisitionPanel(String job,String namespace,String revision){
            this.job=job;this.namespace=namespace;this.revision=revision;
            LinearLayout body=new LinearLayout(getContext());body.setOrientation(LinearLayout.VERTICAL);
            detail=conversationText("");detail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(detail);
            start=control("Start",body);pause=control("Pause",body);cancel=control("Cancel acquisition",body);
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(body);
            dialog=new AlertDialog.Builder(getContext()).setTitle("Acquire competence").setView(scroll)
                .setNegativeButton("Close panel",null).create();
            pause.setOnClickListener(v->{driving=false;command="pause";dispatch();});
            cancel.setOnClickListener(v->{
                AlertDialog confirm=new AlertDialog.Builder(getContext()).setTitle("Cancel acquisition?")
                    .setMessage("This job cannot be resumed after cancellation.")
                    .setNegativeButton("Keep job",null).setPositiveButton("Cancel job",(d,w)->{
                        if(closed||acquisitionPane!=this)return;driving=false;command="cancel";dispatch();
                    }).create();
                childDialogs.add(confirm);confirm.setOnDismissListener(d->childDialogs.remove(confirm));confirm.show();
            });
        }
        android.widget.Button control(String name,LinearLayout body){
            android.widget.Button button=new android.widget.Button(getContext());button.setAllCaps(false);button.setText(name);body.addView(button);return button;
        }
        boolean matches(String id,String source,String pin){return job.equals(id)&&namespace.equals(source)&&revision.equals(pin);}
        boolean active(){return inFlight!=null||driving||command!=null;}
        String status(){return current==null?"":current.optString("status");}
        void open(){dialog.show();if(!active())command="inspect";dispatch();}
        void close(){driving=false;command=null;dialog.dismiss();}
        JSONObject request(String operation)throws Exception{
            return requestAcquisition(file,operation,job,namespace,revision,null);
        }
        void dispatch(){
            update();if(inFlight!=null||closed||acquisitionPane!=this)return;
            final String operation=command!=null?command:driving&&"active".equals(status())?"advance":null;
            if(operation==null)return;
            command=null;inFlight=operation;update();
            worker.execute(()->{
                try{
                    JSONObject value=request(operation);
                    main.post(()->{
                        if(closed||acquisitionPane!=this)return;
                        inFlight=null;error=null;
                        if("asterion.nexus-acquisition-index-frontier/1".equals(value.optString("protocol")))index=value;
                        else{
                            if("advance".equals(operation)&&"active".equals(value.optString("status"))&&current!=null&&
                                value.optLong("sequence")<=current.optLong("sequence")){
                                driving=false;error="The native checkpoint did not advance. Retry when the source is ready.";
                            }
                            current=value;index=null;
                            if(!"active".equals(status()))driving=false;
                        }
                        dispatch();
                    });
                }catch(Exception failure){
                    main.post(()->{
                        if(closed||acquisitionPane!=this)return;
                        inFlight=null;driving=false;error=String.valueOf(failure.getMessage());dispatch();
                    });
                }
            });
        }
        void update(){
            String state=status();boolean operable="paused".equals(state)||"active".equals(state);
            start.setText("paused".equals(state)?"Resume":current==null&&error!=null?"Retry inspection":
                current!=null&&current.optLong("sequence")>1?"Continue":"Start");
            start.setEnabled((operable||current==null&&error!=null)&&!active());
            if(current==null&&error!=null)start.setOnClickListener(v->{error=null;command="inspect";dispatch();});
            else start.setOnClickListener(v->{error=null;driving=true;if("paused".equals(status()))command="resume";dispatch();});
            boolean interruptionPending=command!=null||"pause".equals(inFlight)||"cancel".equals(inFlight);
            pause.setEnabled("active".equals(state)&&!interruptionPending);
            cancel.setEnabled(operable&&!interruptionPending);
            String message=current==null?"Checking the retained acquisition…":
                current.optString("derivative")+" · "+state+" · checkpoint "+current.optLong("sequence");
            JSONObject progress=current==null?null:current.optJSONObject("progress");
            if(progress!=null&&progress.has("step"))message+="\nNumerical step "+progress.optLong("step");
            if(index!=null)message+="\nPreparing the selected source index.";
            if(command!=null&&inFlight!=null)message+="\nWaiting for the current checkpoint before "+("pause".equals(command)?"pausing":"cancelling")+".";
            if("pause".equals(inFlight))message+="\nPausing at the retained checkpoint.";
            if("cancel".equals(inFlight))message+="\nCancelling the retained job.";
            if("complete".equals(state))message+="\nThe candidate is ready for independent review. It has not been published.";
            if(error!=null)message+="\n"+error;
            detail.setText(message);
        }
    }
    private JSONObject requestAcquisition(NativePackage receiver,String operation,String job,String namespace,String revision,String sibling)throws Exception{
        if(closed)throw new IOException("The acquisition package was closed.");
        JSONObject request=new JSONObject().put("method","nativeAcquisition").put("operation",operation)
            .put("job",job).put("expected",revision);
        if(sibling!=null)request.put("reuseFromJob",sibling);
        JSONObject value=new JSONObject(receiver.request(request.toString()));
        if(!job.equals(value.getString("job"))||!namespace.equals(value.getString("sourceNamespace"))||!revision.equals(value.getString("sourceRevision")))
            throw new IOException("E_STALE: the authorized acquisition selection changed.");
        String protocol=value.getString("protocol");
        if("asterion.native-corpus-acquisition/1".equals(protocol)){
            String state=value.getString("status");
            if(value.optLong("sequence",-1)<0||(!"active".equals(state)&&!"paused".equals(state)&&!"complete".equals(state)&&
                !"rejected".equals(state)&&!"cancelled".equals(state)))
                throw new IOException("E_INTEGRITY: unknown acquisition state.");
        }else if(!"advance".equals(operation)||!"asterion.nexus-acquisition-index-frontier/1".equals(protocol)||
            !"source-index-pending".equals(value.getString("status"))||value.optInt("pagesAdvanced")<=0){
            throw new IOException("E_PENDING: the acquisition did not advance its authorized source index.");
        }
        return value;
    }
    // Main-thread control for a single Creator journal. Native requests are
    // serialized by PackageView's worker; only a settled checkpoint can arm
    // the next one. Pause never invokes package-wide cancellation.
    static final class CreatorRunControl{
        boolean visible,driving,paused,inspection,preview,cancellation;
        String inFlight;
        boolean outstanding(){return inFlight!=null||cancellation;}
        void open(boolean run){
            if(visible)return;
            visible=true;inspection=true;
            if(run&&!cancellation){driving=true;paused=false;}
        }
        void resume(){if(visible&&!cancellation){driving=true;paused=false;inspection=true;}}
        void pause(){driving=false;paused=true;}
        void cancel(){driving=false;paused=false;preview=false;cancellation=true;}
        void dismiss(){visible=false;driving=false;inspection=false;preview=false;}
        String next(boolean terminal){
            if(inFlight!=null)return null;
            if(terminal){driving=false;cancellation=false;}
            if(cancellation){cancellation=false;return inFlight="cancel";}
            if(!visible)return null;
            if(inspection){inspection=false;return inFlight="inspect";}
            if(preview){preview=false;return inFlight="preview";}
            if(driving&&!terminal)return inFlight="advance";
            return null;
        }
        boolean settled(String operation,boolean failed){
            if(!operation.equals(inFlight))return false;
            inFlight=null;
            if(failed){driving=false;inspection=false;preview=false;}
            return true;
        }
    }
    private final class CreatorPanel{
        final String id,sourceNamespace,sourceRevision;final JSONObject promotion;final android.widget.TextView status;final AlertDialog dialog;
        final android.widget.Button proceed,pause,cancel,inspect,studies;
        final CreatorRunControl control=new CreatorRunControl();
        String lastStudyPin="";
        boolean inspectStudies;
        JSONObject latest;String error;long visibleGeneration;
        CreatorPanel(JSONObject value)throws Exception{
            id=value.getString("job");sourceNamespace=value.getString("producerNamespace");sourceRevision=value.getString("producerRevision");
            promotion=value.optJSONObject("promotion");latest=value;
            if(!matches(value)||id.isEmpty()||sourceNamespace.isEmpty()||sourceRevision.isEmpty())throw new IOException("E_INTEGRITY: exact native construction job");
            android.widget.LinearLayout layout=new android.widget.LinearLayout(getContext());layout.setOrientation(1);
            status=conversationText("");status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            layout.addView(status);proceed=control("Continue",layout);pause=control("Pause",layout);
            cancel=control("Cancel construction",layout);inspect=control("Open created file",layout);
            studies=control("Inspect private anatomical studies",layout);
            studies.setVisibility(View.GONE);
            studies.setOnClickListener(v->{
                if(!control.visible||control.outstanding()||control.driving||promotion!=null||
                    !latest.optBoolean("privateClinicalInspectionGranted"))return;
                error=null;inspectStudies=true;control.preview=true;dispatch();
            });
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(layout);
            dialog=new AlertDialog.Builder(getContext()).setTitle("File construction").setView(scroll).setNegativeButton("Close panel",null).create();
            dialog.setOnDismissListener(d->{if(!dialog.isShowing()){control.dismiss();dispatch();}});
            proceed.setOnClickListener(v->{error=null;control.resume();dispatch();});
            pause.setOnClickListener(v->{control.pause();dispatch();});
            cancel.setOnClickListener(v->confirmCancel());
            inspect.setOnClickListener(v->inspectCreated());
        }
        android.widget.Button control(String name,android.widget.LinearLayout layout){android.widget.Button button=new android.widget.Button(getContext());button.setAllCaps(false);button.setText(name);layout.addView(button);return button;}
        boolean terminal(JSONObject value){String phase=value.optString("phase");return phase.equals("complete")||phase.equals("rejected")||phase.equals("cancelled");}
        boolean samePromotion(JSONObject value)throws Exception{
            JSONObject returned=value.optJSONObject("promotion");
            if(promotion==null)return returned==null;
            return returned!=null&&promotion.getString("route").equals(returned.getString("route"))
                &&promotion.getString("identity").equals(returned.getString("identity"))
                &&promotion.getJSONObject("selection").toString().equals(returned.getJSONObject("selection").toString());
        }
        boolean matches(JSONObject value)throws Exception{
            return "asterion.native-creator/1".equals(value.optString("protocol"))&&id.equals(value.optString("job"))
                &&sourceNamespace.equals(value.optString("producerNamespace"))&&sourceRevision.equals(value.optString("producerRevision"))
                &&samePromotion(value);
        }
        JSONObject request(String operation,String afterPin)throws Exception{
            JSONObject q=new JSONObject().put("method","nativeCreator").put("operation",operation).put("job",id).put("consumerRevision",sourceRevision);
            if(afterPin!=null){
                if(!"preview".equals(operation)||promotion!=null)throw new IOException("E_PERMISSION: private clinical inspection requires the owning Creator.");
                q.put("clinicalPanel",new JSONObject().put("retainedAfter",afterPin));
            }
            if(promotion!=null){
                JSONObject selection=promotion.getJSONObject("selection");
                q=new JSONObject().put("method","nativeOriginalCharacter").put("operation",operation).put("namespace",selection.getString("namespace"))
                    .put("revision",selection.getString("revision")).put("expected",selection.getString("revision")).put("selection",selection)
                    .put("route",promotion.getString("route")).put("identity",promotion.getString("identity"));
            }
            JSONObject value=new JSONObject(file.request(q.toString()));
            if("preview".equals(operation)?!samePromotion(value):!matches(value))
                throw new IOException("E_STALE: exact native construction job changed");
            return value;
        }
        void update(){
            if(!control.visible)return;
            JSONObject value=latest;
            String phase=value.optString("phase","pending"),message=phase.replace('_',' ')+" · "+value.optString("derivative")+" · checkpoint "+value.optLong("sequence");
            if(value.has("pending")&&!value.isNull("pending")){
                JSONObject pending=value.optJSONObject("pending");
                String explanation=pending==null?"":pending.optString("reason","");
                message+="\n"+(explanation.isEmpty()?String.valueOf(value.opt("pending")):explanation);
            }
            if(value.optBoolean("published"))message+="\nThe independently reviewed file has been published.";if(promotion!=null)message+="\nOriginal design preserved as source evidence. Canonical registration is separate.";
            if(control.cancellation)message+="\nWaiting for the current checkpoint before cancelling.";
            else if("cancel".equals(control.inFlight))message+="\nCancelling the retained construction.";
            else if(control.paused&&!terminal(value))message+=control.inFlight==null?
                "\nPaused at the retained checkpoint. Continue preserves the exact sources and independent plan.":
                "\nPausing after the current checkpoint.";
            if(error!=null)message+="\n"+error;
            status.setText(message);
            boolean busy=control.outstanding();
            proceed.setText(control.paused?"Resume":"Continue");
            proceed.setEnabled(!busy&&!control.driving&&!terminal(value));
            pause.setEnabled(control.driving&&!control.cancellation&&!terminal(value));
            cancel.setEnabled(!control.cancellation&&!"cancel".equals(control.inFlight)&&!terminal(value));
            boolean published=value.optBoolean("published")&&value.optJSONObject("targetFile")!=null;
            inspect.setText(published?"Open created file":"Inspect unpublished candidate");
            inspect.setEnabled(!busy&&!control.driving&&(published||value.optBoolean("previewAvailable")));
            boolean clinical=promotion==null&&!published&&value.optBoolean("privateClinicalInspectionGranted");
            studies.setVisibility(clinical?View.VISIBLE:View.GONE);
            studies.setEnabled(clinical&&!busy&&!control.driving);
            studies.setText(lastStudyPin.isEmpty()?"Inspect private anatomical studies":"Next retained anatomical pair");
            if(clinical&&!lastStudyPin.isEmpty())status.append("\nLast private pair: "+lastStudyPin.substring(0,Math.min(lastStudyPin.length(),12))+" · not an acceptance decision");
            JSONObject verification=value.optJSONObject("verification"),witnesses=verification==null?null:verification.optJSONObject("witnesses");
            if(witnesses!=null){StringBuilder verdicts=new StringBuilder("\nIndependent review\nVerifier: "+verification.optString("verifierNamespace")+" @ "+verification.optString("verifierRevision")+"\nCandidate: "+verification.optString("candidateRevision")+" · "+verification.optString("candidateSha256")+"\nIndependent: "+verification.optBoolean("independent")+" · Actual execution: "+verification.optBoolean("actualExecution"));java.util.Iterator<String> names=witnesses.keys();
                while(names.hasNext()){String name=names.next();JSONObject witness=witnesses.optJSONObject(name);if(witness!=null)verdicts.append("\n").append(name.replace('_',' ')).append(": ").append(witness.optString("verdict","unknown"));}
                status.append(verdicts.toString());}
            if(value.has("uncertainty")&&!value.isNull("uncertainty"))status.append("\nRetained uncertainty: "+String.valueOf(value.opt("uncertainty")));
        }
        void open(boolean run){
            if(!dialog.isShowing()){control.dismiss();visibleGeneration++;dialog.show();}
            control.open(run);dispatch();
        }
        void close(){control.dismiss();dialog.dismiss();}
        void inspectCreated(){
            JSONObject target=latest.optJSONObject("targetFile");
            if(target!=null&&latest.optBoolean("published"))showFile(target);
            else if(latest.optBoolean("previewAvailable")){inspectStudies=false;control.preview=true;dispatch();}
        }
        void showFile(JSONObject target){
            long generation=visibleGeneration;
            openCreatedFile(target,()->!closed&&creatorPane==this&&dialog.isShowing()&&visibleGeneration==generation);
        }
        void confirmCancel(){
            AlertDialog confirmation=new AlertDialog.Builder(getContext()).setTitle("Cancel construction?")
                .setMessage("An unpublished construction cannot continue after cancellation. A file already published will be kept.")
                .setNegativeButton("Keep job",null).setPositiveButton("Cancel job",(d,w)->{
                    if(closed||creatorPane!=this||!control.visible||terminal(latest))return;
                    error=null;control.cancel();dispatch();
                }).create();
            childDialogs.add(confirmation);confirmation.setOnDismissListener(d->childDialogs.remove(confirmation));confirmation.show();
        }
        void dispatch(){
            if(closed||creatorPane!=this)return;
            if(!dialog.isShowing())control.dismiss();
            String operation=control.next(terminal(latest));
            update();
            if(operation==null)return;
            String candidateNamespace=latest.optString("namespace"),candidateRevision=latest.optString("revision");
            final String afterPin="preview".equals(operation)&&inspectStudies?lastStudyPin:null;
            inspectStudies=false;
            long checkpoint=latest.optLong("sequence",-1),generation=visibleGeneration;
            worker.execute(()->{
                try{
                    JSONObject value=request(operation,afterPin);
                    if("preview".equals(operation)){
                        if(afterPin!=null){
                            JSONObject descriptor=value.getJSONObject("preview");
                            if(!descriptor.getString("panelPin").matches("[a-f0-9]{64}")||
                                !value.getString("privateClinicalPanel").equals(descriptor.getString("object"))||
                                !value.getString("revision").equals(descriptor.getString("revision"))||
                                candidateRevision.equals(value.getString("revision"))||
                                !"K01".equals(value.getString("profile"))||value.optBoolean("canonicalMutation",true)||
                                value.optBoolean("empiricalAcceptance",true))
                                throw new IOException("E_INTEGRITY: invalid private anatomical pair.");
                        }
                        if(!candidateNamespace.equals(value.optString("namespace"))
                            ||!candidateRevision.equals(value.optString(afterPin==null?"revision":"clinicalParent"))||!value.optBoolean("privateCandidate")
                            ||!value.optBoolean("readOnly")||value.optBoolean("published"))
                            throw new IOException("E_STALE: the unpublished candidate changed. Inspect the retained job again.");
                    }else{
                        long returned=value.getLong("sequence");
                        if(returned<0||returned<checkpoint)
                            throw new IOException("E_STALE: the retained construction checkpoint moved backwards.");
                        if("advance".equals(operation)&&returned==checkpoint&&!terminal(value))
                            throw new IOException("E_PENDING: the native construction checkpoint did not advance.");
                    }
                    main.post(()->complete(operation,value,null,generation));
                }catch(Exception failure){main.post(()->complete(operation,null,failure,generation));}
            });
        }
        void complete(String operation,JSONObject value,Exception failure,long generation){
            if(closed||creatorPane!=this||!control.settled(operation,failure!=null))return;
            if(!dialog.isShowing())control.dismiss();
            if(failure!=null){
                error=String.valueOf(failure.getMessage());
                dispatch();
                return;
            }
            error=null;
            if("preview".equals(operation)){
                if(control.visible&&visibleGeneration==generation&&!control.cancellation){
                    if(value.has("privateClinicalPanel")&&value.optJSONObject("preview")!=null)
                        lastStudyPin=value.optJSONObject("preview").optString("panelPin","");
                    showFile(value);
                }
            }else{
                latest=value;
                if(control.visible&&visibleGeneration==generation&&control.driving&&!control.cancellation&&value.optBoolean("published")&&"complete".equals(value.optString("phase")))
                    showFile(value.optJSONObject("targetFile"));
            }
            dispatch();
        }
    }
    private void openCreatedFile(JSONObject target,java.util.function.BooleanSupplier visible){
        if(closed||target==null||!lifetime.retain())return;
        // Small landscapes keep the scrollable ordinary atlas. Where a
        // full pair fits, open both signed views immediately in that atlas.
        final boolean focusPair=target.has("privateClinicalPanel")&&getHeight()>=900&&getWidth()>=340;
        try{
            worker.execute(()->{
                NativePackage created=null;boolean handedOff=false;
                try{
                    if(closed)return;
                    JSONObject capability=new JSONObject(file.request(new JSONObject().put("method","nativeConstructedView").put("namespace",target.getString("namespace"))
                        .put("revision",target.getString("revision")).toString()));
                    if("K07".equals(capability.optString("profile"))){
                        main.post(()->{if(!closed&&visible.getAsBoolean())Toast.makeText(getContext(),"The Identification Taxonomy is available to authorized native queries.",Toast.LENGTH_LONG).show();});return;
                    }
                    java.io.File childPath=new java.io.File(capability.getString("path"));
                    String options=capability.getJSONObject("hostOptions").toString();
                    // Use the native-authorized options without inheriting any writer or research grant.
                    created=file.hasEmbeddedLibrary()?NativePackage.openEmbedded(childPath,options,file.nexusLibrary()):
                        new NativePackage(childPath,options);
                    if(focusPair){
                        if(!capability.optBoolean("privateCandidate")||!capability.optBoolean("readOnly")
                            ||!target.getString("revision").equals(capability.getString("revision"))
                            ||!target.getString("namespace").equals(capability.getString("namespace")))
                            throw new IOException("E_STALE: private study inspection changed.");
                        created.request(new JSONObject().put("method","viewSelect").put("pane","representation")
                            .put("expected",target.getString("revision")).put("object",target.getString("privateClinicalPanel")).toString());
                    }
                    final NativePackage independent=created;
                    handedOff=main.post(()->{
                        if(!closed&&visible.getAsBoolean())showCreatedFile(capability,independent);
                        else try{independent.close();}finally{lifetime.release();}
                    });
                }catch(Exception error){main.post(()->{if(!closed&&visible.getAsBoolean())taskError(error);});}
                finally{if(!handedOff){try{if(created!=null)created.close();}finally{lifetime.release();}}}
            });
        }catch(java.util.concurrent.RejectedExecutionException error){lifetime.release();if(!closed)taskError(error);}
    }
    private void showCreatedFile(JSONObject capability,NativePackage independent){
        if(closed){try{independent.close();}finally{lifetime.release();}return;}
        PackageView viewer=null;AlertDialog dialog=null;Runnable dispose=null;
        try{
            viewer=new PackageView(getContext(),independent);
            viewer.setInputPicker(inputPicker);viewer.setOutputPicker(outputPicker);viewer.setFrameObserver(frameObserver);
            android.widget.FrameLayout layout=new android.widget.FrameLayout(getContext());layout.addView(viewer,new android.widget.FrameLayout.LayoutParams(-1,-1));
            dialog=new AlertDialog.Builder(getContext()).setTitle((capability.optBoolean("privateCandidate")?"Unpublished candidate · ":"Created ")+capability.optString("profile","file")).setView(layout).setNegativeButton("Close",null).create();
            final PackageView child=viewer;final AlertDialog childDialog=dialog;
            java.util.concurrent.atomic.AtomicBoolean disposed=new java.util.concurrent.atomic.AtomicBoolean();
            dispose=()->{
                if(!disposed.compareAndSet(false,true))return;
                childDialogs.remove(childDialog);
                child.closeWithRelease(()->{try{independent.close();}finally{lifetime.release();}});
            };
            final Runnable cleanup=dispose;
            childDialogs.add(dialog);dialog.setOnDismissListener(d->cleanup.run());dialog.show();
            if(dialog.getWindow()!=null)dialog.getWindow().setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT,android.view.ViewGroup.LayoutParams.MATCH_PARENT);
            viewer.refresh();
        }catch(RuntimeException error){
            if(dialog!=null)dialog.dismiss();
            if(dispose!=null)dispose.run();
            else if(viewer!=null)viewer.closeWithRelease(()->{try{independent.close();}finally{lifetime.release();}});
            else {try{independent.close();}finally{lifetime.release();}}
            if(!closed)taskError(error);
        }
    }
    /** Replace one authored, existing Theme context value. The receiver
     * retains every unrelated observation and native input. */
    static void setExistingContextValue(JSONObject context,String pointer,Object value)throws Exception{
        if(!pointer.startsWith("/")||pointer.length()<2)throw new IOException("Missing Theme context field.");
        String[] parts=pointer.substring(1).split("/",-1);
        Object node=context;
        for(int i=0;i<parts.length;i++){
            String key=parts[i].replace("~1","/").replace("~0","~");
            boolean last=i==parts.length-1;
            if(node instanceof JSONObject){
                JSONObject object=(JSONObject)node;
                if(!object.has(key))throw new IOException("Theme context changed; reopen the selected version.");
                if(last){object.put(key,value);return;}node=object.get(key);
            }else if(node instanceof JSONArray){
                JSONArray array=(JSONArray)node;int index=Integer.parseInt(key);
                if(index<0||index>=array.length())throw new IOException("Theme context array changed.");
                if(last){array.put(index,value);return;}node=array.get(index);
            }else throw new IOException("Theme context field is not addressable.");
        }
    }
    public void showRetainedTasks(){showRetainedTasks(null,null);}
    private void showRetainedTasks(String object,Long after){
        worker.execute(()->{try{
            JSONObject request=new JSONObject().put("method","derivativeTask").put("operation","list").put("limit",16);
            if(object!=null)request.put("object",object);if(after!=null)request.put("after",after);
            JSONObject page=new JSONObject(file.request(request.toString()));post(()->{if(closed)return;try{
                JSONArray tasks=page.getJSONArray("tasks");String[] names=new String[tasks.length()];for(int i=0;i<names.length;i++){JSONObject row=tasks.getJSONObject(i);names[i]=row.optString("instruction",row.optString("action","Production"))+" · "+row.getJSONObject("task").getString("status");}
                AlertDialog.Builder dialog=new AlertDialog.Builder(getContext()).setTitle("Retained tasks").setItems(names,(d,index)->worker.execute(()->{try{
                    String id=tasks.getJSONObject(index).getJSONObject("task").getString("id");JSONObject actual=taskRequest(id,"state");post(()->showTask(actual,false));
                }catch(Exception e){post(()->taskError(e));}})).setNegativeButton("Close",null);
                if(!page.optBoolean("complete")&&!page.isNull("after"))dialog.setNeutralButton("More",(d,w)->showRetainedTasks(object,page.optLong("after")));
                dialog.show();
            }catch(Exception e){taskError(e);}});
        }catch(Exception e){post(()->taskError(e));}});
    }
    private JSONObject taskRequest(String id,String operation)throws Exception{
        return new JSONObject(file.request(new JSONObject().put("method","derivativeTask").put("task",id).put("operation",operation).toString()));
    }
    private void observeTaskState(JSONObject report)throws Exception{
        ProductionObserver observer=taskStateObserver;
        if(observer!=null&&"asterion.action-task/1".equals(report.optString("protocol")))observer.completed(file,report.toString());
    }
    private void showTask(JSONObject reply,boolean run){
        showTask(reply,run,null);
    }
    private void showTask(JSONObject reply,boolean run,JSONObject comparisonBase){
        if(closed)return;try{new TaskPanel(reply,comparisonBase).open(run);}catch(Exception e){taskError(e);}
    }
    private final class TaskPanel{
        final String id;final android.widget.TextView text;final AlertDialog dialog;final android.widget.Button proceed,pause,cancel;
        volatile boolean continuing=false,active=true,running=false;String rendered="";
        final JSONObject comparisonBase,restorationCorrection;
        TaskPanel(JSONObject initial,JSONObject comparisonBase)throws Exception{
            this.comparisonBase=comparisonBase;
            JSONObject correction=initial.optJSONObject("correction");
            restorationCorrection=comparisonBase!=null&&NativeResultPane.rasterRestoration(correction)?correction:null;
            id=initial.getJSONObject("task").getString("id");android.widget.LinearLayout layout=new android.widget.LinearLayout(getContext());layout.setOrientation(1);
            text=conversationText("");layout.addView(text);proceed=taskButton("Continue",layout);pause=taskButton("Pause",layout);cancel=taskButton("Cancel task",layout);
            dialog=new AlertDialog.Builder(getContext()).setTitle("Retained production task").setView(layout).setNegativeButton("Close",null).create();
            dialog.setOnDismissListener(d->{active=false;continuing=false;});
            proceed.setOnClickListener(v->advance(true));pause.setOnClickListener(v->interrupt("pause"));cancel.setOnClickListener(v->interrupt("cancel"));update(initial);
        }
        android.widget.Button taskButton(String label,android.widget.LinearLayout layout){android.widget.Button button=new android.widget.Button(getContext());button.setAllCaps(false);button.setText(label);layout.addView(button);return button;}
        void open(boolean run){dialog.show();if(run)advance(true);}
        void update(JSONObject value){if(closed||!active)return;JSONObject task=value.optJSONObject("task"),checkpoint=value.optJSONObject("checkpoint");if(task==null)return;
            String state=task.optString("status");text.setText(state+" · retained stage "+task.optLong("stage")+(checkpoint==null?"":"\n"+checkpoint.optString("phase")));
            boolean terminal=state.equals("completed")||state.equals("cancelled")||state.equals("invalidated")||state.equals("failed");
            proceed.setEnabled(!running&&!terminal);pause.setEnabled(!terminal);cancel.setEnabled(!terminal);
            final String exactCheckpoint=task.optString("checkpoint");
            if(state.equals("completed")&&!rendered.equals(exactCheckpoint)){rendered=exactCheckpoint;worker.execute(()->{try{
                observeTaskState(taskRequest(id,"state"));
                JSONObject output=taskRequest(id,"result");
                ProductionObserver observer=taskResultObserver;
                if(observer!=null)try{observer.completed(file,output.toString());}
                catch(Exception retention){post(()->{if(!closed&&active)taskError(retention);});}
                JSONObject displayed=comparisonBase==null?output:new JSONObject().put("previousResult",comparisonBase).put("currentResult",output);
                if(restorationCorrection!=null)displayed.put("retainedRasterCorrection",restorationCorrection);
                post(()->{if(!closed&&active&&rendered.equals(exactCheckpoint))showTaskOutputs(displayed);});
            }catch(Exception e){post(()->{if(!closed&&active&&rendered.equals(exactCheckpoint))taskError(e);});}});}
        }
        void advance(boolean resume){if(running||closed||!active)return;continuing=true;running=true;proceed.setEnabled(false);
            worker.execute(()->{try{
                JSONObject value=resume?taskRequest(id,"recover"):taskRequest(id,"state");
                if(resume&&value.getJSONObject("task").optString("status").equals("paused"))value=taskRequest(id,"resume");
                observeTaskState(value);
                while(active&&!closed&&continuing&&value.getJSONObject("task").optString("status").equals("queued")){
                    JSONObject stage=taskRequest(id,"run");value=taskRequest(id,"state");observeTaskState(value);final JSONObject current=value;post(()->update(current));
                    if(!stage.optBoolean("stageExecuted"))break;
                }
                final JSONObject current=value;post(()->{running=false;update(current);});
            }catch(Exception e){post(()->{running=false;taskError(e);proceed.setEnabled(true);});}});
        }
        void interrupt(String operation){continuing=false;if(running)file.cancel();worker.execute(()->{try{JSONObject value=taskRequest(id,operation);observeTaskState(value);post(()->update(value));}catch(Exception e){post(()->taskError(e));}});}
    }
    private void showTaskOutputs(JSONObject output){
        if(closed)return;
        try{
            if(resultPane!=null)resultPane.close();
            removeCallbacks(advance);
            worker.execute(()->{try{
                JSONObject state=new JSONObject(file.request("{\"method\":\"viewState\"}"));
                if(state.optBoolean("playing"))file.request("{\"method\":\"toggle\"}");
            }catch(Exception e){post(()->taskError(e));}finally{audio.close();}});
            resultPane=new NativeResultPane(getContext(),file,worker,this::taskError,
                (mime,name,selection)->{if(outputPicker==null){taskError(new IOException("The opening host has not connected its granted export destination picker."));return;}outputPicker.choose(mime,name,selection);},inputPicker,
                ()->{resultPane=null;if(!closed)refresh();},textPane::show,
                (variation,previous)->showTask(variation,true,previous),this::showTaskOutputs,this::editTask,value->showCreator(value,true),
                observed->{if(!closed&&frameObserver!=null)frameObserver.retainedWaveformPlayback(observed.toString());});
            resultPane.open(output,this::prepareNativeSceneSave);
        }catch(Exception e){if(resultPane!=null)resultPane.close();resultPane=null;taskError(e);}
    }
    private void editForm(JSONObject descriptor){
        if(closed)return;
        try{
            android.widget.LinearLayout form=new android.widget.LinearLayout(getContext());form.setOrientation(1);
            int pad=Math.round(16*getResources().getDisplayMetrics().density);form.setPadding(pad,0,pad,0);
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(form);
            JSONArray fields=descriptor.getJSONArray("fields");
            java.util.ArrayList<android.view.View> controls=new java.util.ArrayList<>();
            for(int i=0;i<fields.length();i++){
                JSONObject field=fields.getJSONObject(i);
                String label=field.getString("label"),kind=field.getString("kind");
                android.widget.TextView heading=new android.widget.TextView(getContext());heading.setText(label);form.addView(heading);
                android.view.View control;
                if(kind.equals("boolean")){
                    android.widget.CheckBox box=new android.widget.CheckBox(getContext());box.setChecked(field.getBoolean("value"));control=box;
                }else if(kind.equals("choice")){
                    android.widget.Spinner choices=new android.widget.Spinner(getContext());JSONArray options=field.getJSONArray("choices");
                    java.util.ArrayList<String> labels=new java.util.ArrayList<>();
                    for(int j=0;j<options.length();j++)labels.add(options.getString(j));
                    choices.setAdapter(new android.widget.ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,labels));
                    choices.setSelection(labels.indexOf(field.getString("value")));control=choices;
                }else{
                    EditText input=new EditText(getContext());input.setText(String.valueOf(field.get("value")));
                    if(kind.equals("integer")){
                        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                        heading.setText(label+" ("+field.getLong("min")+" to "+field.getLong("max")+")");
                    }
                    control=input;
                }
                control.setContentDescription(label);controls.add(control);form.addView(control);
            }
            AlertDialog dialog=new AlertDialog.Builder(getContext()).setTitle(descriptor.getString("title")).setView(scroll)
                .setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create();
            dialog.setOnShowListener(d->{
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setAllCaps(false);
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                    try{
                        JSONObject values=new JSONObject();
                        for(int i=0;i<fields.length();i++){
                            JSONObject field=fields.getJSONObject(i);android.view.View control=controls.get(i);Object value;
                            if(control instanceof android.widget.CheckBox)value=((android.widget.CheckBox)control).isChecked();
                            else if(control instanceof android.widget.Spinner)value=String.valueOf(((android.widget.Spinner)control).getSelectedItem());
                            else{
                                String raw=((EditText)control).getText().toString();
                                if(field.getString("kind").equals("integer")){
                                    long number=Long.parseLong(raw.trim());
                                    if(number<field.getLong("min")||number>field.getLong("max"))throw new IllegalArgumentException(field.getString("label")+": outside bounds");
                                    value=number;
                                }else value=raw;
                            }
                            values.put(field.getString("name"),value);
                        }
                        JSONObject request=new JSONObject().put("method",descriptor.has("node")?"workspaceEditorApply":"editorApply")
                            .put("expected",descriptor.getString("revision")).put("values",values);
                        if(descriptor.has("node"))request.put("node",descriptor.getString("node"));
                        else request.put("block",descriptor.getInt("block"));
                        dialog.dismiss();render(request.toString());
                    }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
                });
            });dialog.show();
        }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
    }
    private void editCommand(JSONObject prompt){
        if(closed)return;
        final boolean nativeRequest=prompt.optBoolean("native");
        EditText input=new EditText(getContext());input.setContentDescription(nativeRequest?"Question or requested change":"Modification request");
        input.setHint(nativeRequest?"Ask about the selection, or describe a precise change":"increase Rate of motion by 2");input.setMinLines(2);
        android.widget.LinearLayout commandForm=new android.widget.LinearLayout(getContext());commandForm.setOrientation(1);
        commandForm.addView(input);
        android.widget.CheckBox exploratory=new android.widget.CheckBox(getContext());
        exploratory.setText("Authorize a new exploratory study set");
        EditText variations=new EditText(getContext());variations.setSingleLine(true);
        variations.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);variations.setText("4");
        variations.setHint("Number of candidate obligations");variations.setContentDescription("Number of authorized creative candidates");
        variations.setEnabled(false);exploratory.setOnCheckedChangeListener((button,checked)->variations.setEnabled(checked));
        if(nativeRequest){commandForm.addView(exploratory);commandForm.addView(variations);}
        AlertDialog dialog=new AlertDialog.Builder(getContext()).setTitle(nativeRequest?"Ask or change":"Request a modification")
            .setMessage(prompt.optString("hint")).setView(commandForm).setNegativeButton("Cancel",null)
            .setPositiveButton(nativeRequest?"Continue":"Apply",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                JSONObject request=new JSONObject().put("method","contextCommand")
                    .put("expected",prompt.getString("revision")).put("text",input.getText().toString());
                if(nativeRequest){
                    Object selected=prompt.opt("selection");
                    request.put("selection",selected==null?JSONObject.NULL:selected);
                    request.put("context",new JSONObject().put("version",prompt.opt("version")));
                    if(exploratory.isChecked()){
                        long count=Long.parseLong(variations.getText().toString().trim());
                        if(count<=0||count>0xffffffffL)throw new IllegalArgumentException("Enter a positive representable candidate count.");
                        byte[] random=new byte[32];new java.security.SecureRandom().nextBytes(random);
                        JSONArray seed=new JSONArray();for(byte value:random)seed.put(value&255);
                        request.put("creativeAuthorization",new JSONObject().put("task_id",java.util.UUID.randomUUID().toString())
                            .put("seed",seed).put("variations",count).put("objective_scope",input.getText().toString()));
                    }
                }
                dialog.dismiss();render(request.toString());
            }catch(Exception e){input.setError(String.valueOf(e.getMessage()));}
        }));
        dialog.show();
    }
    /** Grounded answers, exact recorded alternatives and staged patch approval
     * share the native resolver. No UI-side paraphrase becomes an operation. */
    private void showConversation(JSONObject reply){
        if(closed)return;
        try{
            if("committed".equals(reply.optString("status"))){
                Toast.makeText(getContext(),"Change recorded in the new revision",Toast.LENGTH_LONG).show();return;
            }
            if("awaiting-joint-publication".equals(reply.optString("status"))){
                new AlertDialog.Builder(getContext()).setTitle("Candidate awaiting joint publication")
                    .setMessage("Current revision: "+reply.optString("revision")+"\nCandidate: "+reply.optString("candidateRevision")+
                        "\nThe common publication decision must authorize this candidate before it becomes current.")
                    .setPositiveButton("Keep current revision",null).show();return;
            }
            String state=reply.optString("state");
            if("constructing".equals(state)){
                JSONObject result=reply.getJSONObject("result");
                if("asterion.native-research/1".equals(result.optString("protocol"))){researchPane.show(result);return;}
                if("asterion.native-collection/1".equals(result.optString("protocol"))){collectionPane.show(result,true);return;}
                if(!"asterion.native-creator/1".equals(result.optString("protocol")))throw new IOException("E_CONTEXT: actual construction job response");
                showCreator(result,true);return;
            }
            if("creative-tasks".equals(state)){new CreativeSetPanel(reply.getJSONObject("result")).open();return;}
            if("revising".equals(state)){showTask(reply.getJSONObject("result"),true);return;}
            if("ambiguous".equals(state)){
                JSONArray alternatives=reply.getJSONArray("alternatives");
                if(alternatives.length()==0)throw new IOException("E_CONTEXT: no recorded clarification choices");
                if(alternatives.length()>1024)throw new IOException("E_LIMIT: clarification choices");
                String[] labels=new String[alternatives.length()];
                for(int i=0;i<labels.length;i++)labels[i]=nativeChoiceLabel(alternatives.getJSONObject(i),i);
                new AlertDialog.Builder(getContext()).setTitle("Clarify the request")
                    .setMessage(reply.optString("question","Choose the intended target and operation"))
                    .setItems(labels,(dialog,index)->{
                        try{
                            JSONObject choice=alternatives.getJSONObject(index);
                            JSONObject request=new JSONObject().put("method","contextCommand")
                                .put("expected",reply.getString("revision"))
                                .put("context",reply.getJSONObject("record").getJSONObject("context"))
                                .put("clarification",new JSONObject().put("resolution",reply.getString("resolution")).put("choice",choice.getString("id")));
                            render(request.toString());
                        }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
                    }).setNegativeButton("Cancel",null).show();return;
            }
            String text="";JSONObject answer=reply.optJSONObject("answer");
            if(answer!=null)text=answer.optString("text");
            if("awaiting-authorization".equals(state)){
                JSONObject patch=reply.getJSONObject("patch");StringBuilder details=new StringBuilder(text);
                JSONArray targets=patch.getJSONArray("targets");
                for(int i=0;i<targets.length();i++){
                    JSONObject change=targets.getJSONObject(i);
                    details.append("\n\n").append(change.optString("label",change.getString("pointer")));
                    details.append("\n").append(nativeDisplay(change.opt("expected"))).append(" → ").append(nativeDisplay(change.opt("replacement")));
                }
                android.widget.TextView content=conversationText(details.toString());
                android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(content);
                new AlertDialog.Builder(getContext()).setTitle("Review the requested change").setView(scroll)
                    .setNegativeButton("Keep current revision",null).setPositiveButton("Apply recorded change",(dialog,which)->{
                        try{
                            JSONObject request=new JSONObject().put("method","conversationCommit")
                                .put("expected",reply.getString("revision")).put("resolution",reply.getString("resolution"))
                                .put("patch",patch);
                            render(request.toString());
                        }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
                    }).show();return;
            }
            if("produced".equals(state)){
                JSONObject result=reply.optJSONObject("result");
                if(result!=null&&result.has("object")){
                    render(new JSONObject().put("method","viewSelect").put("expected",reply.getString("revision"))
                        .put("object",result.getString("object")).toString());return;
                }
                text="The native operation returned its recorded result. "+(result==null?"":result.optString("message"));
            }
            if(text.isEmpty())text=reply.optString("question",nativeDisplay(reply.opt("reason")));
            if(text.isEmpty())text="The file returned no supported answer in the selected scope.";
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(conversationText(text));
            new AlertDialog.Builder(getContext()).setTitle("answered".equals(state)?"Answer":"Request status")
                .setView(scroll).setPositiveButton("Close",null).show();
        }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
    }
    /** Candidate obligations are the actual independently retained task IDs.
     * Their completion, output and replay are owned by the existing journal.
     * The panel neither fabricates studies nor treats different seeds as proof
     * of perceptual differentiation. */
    private final class CreativeSetPanel{
        final String[] ids;final android.widget.Button[] rows;final android.widget.Button run,pause;
        final AlertDialog dialog;final android.widget.TextView status;
        volatile boolean active=true,running=false,continuing=false;
        CreativeSetPanel(JSONObject set)throws Exception{
            if(!"asterion.conversational-creative/1".equals(set.optString("protocol")))
                throw new IOException("E_CONTEXT: actual creative candidate set");
            JSONArray tasks=set.getJSONArray("tasks");
            if(tasks.length()==0||tasks.length()!=set.getLong("count"))
                throw new IOException("E_INCOMPLETE: complete authorized candidate obligations");
            ids=new String[tasks.length()];rows=new android.widget.Button[tasks.length()];
            java.util.HashSet<String> seen=new java.util.HashSet<>();
            android.widget.LinearLayout content=new android.widget.LinearLayout(getContext());content.setOrientation(1);
            status=conversationText(set.getString("objective")+"\n"+tasks.length()+" retained candidate obligations");content.addView(status);
            run=new android.widget.Button(getContext());run.setText("Run queued studies");run.setAllCaps(false);content.addView(run);
            pause=new android.widget.Button(getContext());pause.setText("Stop after current stage");pause.setAllCaps(false);pause.setEnabled(false);content.addView(pause);
            android.widget.LinearLayout list=new android.widget.LinearLayout(getContext());list.setOrientation(1);
            android.widget.ScrollView scroll=new android.widget.ScrollView(getContext());scroll.addView(list);content.addView(scroll,
                new android.widget.LinearLayout.LayoutParams(-1,0,1));
            for(int index=0;index<tasks.length();index++){
                JSONObject task=tasks.getJSONObject(index).getJSONObject("task");
                ids[index]=task.getString("id");if(!seen.add(ids[index]))throw new IOException("E_IDENTITY: duplicate creative candidate obligation");
                android.widget.Button row=new android.widget.Button(getContext());row.setAllCaps(false);rows[index]=row;list.addView(row);
                row.setText("Study "+(index+1)+" · "+task.getString("status"));final int selected=index;
                row.setOnClickListener(v->worker.execute(()->{try{
                    JSONObject value=taskRequest(ids[selected],"state");post(()->{if(active&&!closed){update(selected,value);showTask(value,false);}});
                }catch(Exception e){post(()->taskError(e));}}));
            }
            dialog=new AlertDialog.Builder(getContext()).setTitle("Creative studies").setView(content).setNegativeButton("Close",null).create();
            dialog.setOnDismissListener(d->{active=false;continuing=false;});
            run.setOnClickListener(v->advance());pause.setOnClickListener(v->{continuing=false;status.setText("Stopping after the current retained stage.");});
        }
        void open(){dialog.show();if(dialog.getWindow()!=null)dialog.getWindow().setLayout(-1,-1);}
        void update(int index,JSONObject value){
            if(!active||closed)return;JSONObject task=value.optJSONObject("task");if(task==null)return;
            rows[index].setText("Study "+(index+1)+" · "+task.optString("status")+" · stage "+task.optLong("stage"));
        }
        void advance(){
            if(!active||closed||running)return;running=true;continuing=true;run.setEnabled(false);pause.setEnabled(true);
            for(android.widget.Button row:rows)row.setEnabled(false);
            worker.execute(()->{try{
                for(int index=0;index<ids.length&&active&&!closed&&continuing;index++){
                    final int selected=index;String id=ids[index];JSONObject value=taskRequest(id,"recover");
                    if("paused".equals(value.getJSONObject("task").optString("status"))&&continuing)value=taskRequest(id,"resume");
                    while(active&&!closed&&continuing&&"queued".equals(value.getJSONObject("task").optString("status"))){
                        JSONObject stage=taskRequest(id,"run");value=taskRequest(id,"state");observeTaskState(value);final JSONObject current=value;
                        post(()->update(selected,current));
                        if(!stage.optBoolean("stageExecuted"))break;
                    }
                    final JSONObject current=value;post(()->update(selected,current));
                }
            }catch(Exception error){post(()->taskError(error));}
            finally{post(()->{running=false;if(!active||closed)return;run.setEnabled(true);pause.setEnabled(false);
                for(android.widget.Button row:rows)row.setEnabled(true);
                status.setText("Inspect each retained study. Differentiation and quality are independently evaluated, not inferred from seeds.");
            });}});
        }
    }
    private android.widget.TextView conversationText(String text){
        android.widget.TextView content=new android.widget.TextView(getContext());content.setText(text);content.setTextIsSelectable(true);
        content.setTextSize(16);int pad=Math.round(20*getResources().getDisplayMetrics().density);content.setPadding(pad,pad,pad,pad);
        content.setContentDescription(text);return content;
    }
    private static String nativeDisplay(Object value){
        if(value==null||JSONObject.NULL.equals(value))return "Unknown";
        if(value instanceof String||value instanceof Number||value instanceof Boolean)return String.valueOf(value);
        if(value instanceof JSONObject){JSONObject object=(JSONObject)value;
            for(String key:new String[]{"title","name","label","text","description"})if(object.has(key))return object.optString(key);
            return object.toString();
        }
        return String.valueOf(value);
    }
    private static String nativeChoiceLabel(JSONObject choice,int index){
        if(choice.has("label"))return choice.optString("label");
        JSONObject intent=choice.optJSONObject("intent");if(intent==null)return "Recorded interpretation "+(index+1);
        JSONObject patch=intent.optJSONObject("patch");if(patch!=null)return patch.optString("interpreted_intent","Recorded change "+(index+1));
        JSONObject query=intent.optJSONObject("query");if(query!=null)return "Read "+query.optString("path",query.optString("id","the recorded target"));
        return "Invoke "+intent.optString("operation","the recorded operation");
    }
    private void showNativeMenu(JSONObject menu){
        if(closed)return;
        try{
            JSONArray options=menu.getJSONArray("options");if(options.length()>2048)throw new IOException("E_LIMIT: representation menu");
            String[] labels=new String[options.length()];for(int i=0;i<labels.length;i++)labels[i]=options.getJSONObject(i).getString("label");
            new AlertDialog.Builder(getContext()).setTitle(menu.getString("title")).setItems(labels,(dialog,index)->{
                try{
                    JSONObject request=options.getJSONObject(index).getJSONObject("request");
                    if("nativeSaveE03Scene".equals(request.optString("method"))&&"prepare".equals(request.optString("operation")))prepareNativeSceneSave(request);
                    else render(request.toString());
                }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
            }).setNegativeButton("Close",null).show();
        }catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
    }
    private void prepareNativeSceneSave(JSONObject request){
        if(closed)return;
        worker.execute(()->{try{
            JSONObject staged=new JSONObject(file.request(request.toString()));
            if(!"staged".equals(staged.optString("status"))||staged.optBoolean("published")||!staged.has("candidateRevision"))
                throw new IOException("No exact unpublished scene revision is ready.");
            post(()->{if(closed)return;new AlertDialog.Builder(getContext()).setTitle("Save editable scene")
                .setMessage(staged.optBoolean("nativeOnly")?
                    "Save the editable scene and its measured material to this Asterion file. No GLB will be created.":
                    "Save this scene and its GLB to the current Asterion file.")
                .setNegativeButton("Cancel",null).setPositiveButton("Save to this file",(dialog,which)->worker.execute(()->{try{
                    JSONObject commit=new JSONObject(request.toString()).put("operation","commit")
                        .put("candidateRevision",staged.getString("candidateRevision")).put("publicationGrant",true);
                    JSONObject saved=new JSONObject(file.request(commit.toString()));
                    String status=saved.optString("status");
                    if(!"committed".equals(status)&&!"awaiting-joint-publication".equals(status))
                        throw new IOException("The scene has not been saved.");
                    post(()->{if(closed)return;
                        boolean pending="awaiting-joint-publication".equals(status);
                        boolean reopen="reopen-required".equals(saved.optString("sessionState"));
                        String message=pending?"Save is pending the required joint publication.":
                            reopen?"Scene saved. Reopen this file to use the new revision.":"Editable scene saved.";
                        Toast.makeText(getContext(),message,Toast.LENGTH_LONG).show();
                        if(!reopen)refresh();
                    });
                }catch(Exception failure){post(()->taskError(failure));}})).show();});
        }catch(Exception failure){post(()->taskError(failure));}});
    }
    private void searchNativeKnowledge(JSONObject prompt){
        if(closed)return;
        EditText search=new EditText(getContext());search.setSingleLine(true);search.setContentDescription("Search this file's native taxonomy");search.setText(prompt.optString("value",""));
        new AlertDialog.Builder(getContext()).setTitle(prompt.optString("title","Find native knowledge")).setView(search)
            .setNegativeButton("Cancel",null).setPositiveButton("Find",(dialog,which)->{
                try{render(new JSONObject().put("method","viewGraph").put("expected",prompt.getString("revision"))
                    .put("object",prompt.getString("object")).put("search",search.getText().toString()).put("offset",0).put("focus",JSONObject.NULL).toString());}
                catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
            }).show();
    }
    /** Scalar contextual editing uses the exact selected revision and native semantic validation. */
    private void editContext(JSONObject selection){
        if(closed)return;
        Object old=selection.opt("value");
        EditText input=new EditText(getContext());
        input.setText(String.valueOf(old));
        input.setContentDescription(selection.optString("label","Edit selected value"));
        if(old instanceof Number)input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
        else if(selection.optBoolean("prose")){input.setSingleLine(false);input.setMinLines(3);input.setMaxLines(12);input.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);}
        AlertDialog dialog=new AlertDialog.Builder(getContext()).setTitle(selection.optString("label","Edit selected value"))
            .setView(input).setNegativeButton("Cancel",null).setPositiveButton("Save",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                String text=input.getText().toString();
                Object value=text;
                if(old instanceof Number)value=Long.parseLong(text.trim());
                else if(old instanceof Boolean){
                    if(!"true".equals(text)&&!"false".equals(text))throw new IllegalArgumentException("Enter true or false");
                    value=Boolean.valueOf(text);
                }
                JSONObject request=new JSONObject().put("method","contextModify").put("expected",selection.getString("revision")).put("value",value);
                dialog.dismiss();render(request.toString());
            }catch(Exception e){input.setError(String.valueOf(e.getMessage()));}
        }));
        dialog.show();
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) { cancelTouch();render(null); }
    @Override protected void onDraw(Canvas canvas) {
        if (bitmap != null) canvas.drawBitmap(bitmap,null,new Rect(0,0,getWidth(),getHeight()),paint);
        int focus=focused>=0?focused:keyboardFocus;
        if(focus>=0){Rect rect=bounds(focus);Paint outline=new Paint(Paint.ANTI_ALIAS_FLAG);
            outline.setColor(0xffbf812e);outline.setStyle(Paint.Style.STROKE);outline.setStrokeWidth(3*getResources().getDisplayMetrics().density);
            canvas.drawRect(rect,outline);}
        if(bitmap!=null&&frameObserver!=null&&reportedFrame!=frameGeneration){
            reportedFrame=frameGeneration;frameObserver.drawn(frameGeneration,frameState,frameTree,frameAudio,getWidth(),getHeight());
        }
    }
    @Override public boolean onTouchEvent(MotionEvent event) {
        final int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_CANCEL){cancelTouch();cancelPendingTap();return true;}
        if(pending||bitmap==null||getWidth()<=0||getHeight()<=0){cancelTouch();return true;}
        if(action==MotionEvent.ACTION_DOWN){
            getParent().requestDisallowInterceptTouchEvent(true);
            touchPointerId=event.getPointerId(0);touchFrame=frameGeneration;
            touchStartX=event.getX();touchStartY=event.getY();
            fromX=nativeX(touchStartX);fromY=nativeY(touchStartY);
        }else if(action==MotionEvent.ACTION_POINTER_DOWN&&event.getPointerCount()==2){
            cancelPendingTap();
            if(touchPointerId<0||touchFrame!=frameGeneration)return true;
            pinchX=(event.getX(0)+event.getX(1))*0.5f;pinchY=(event.getY(0)+event.getY(1))*0.5f;
            pinchStartSpan=(float)Math.hypot(event.getX(0)-event.getX(1),event.getY(0)-event.getY(1));
            pinchSpan=pinchStartSpan;pinching=pinchStartSpan>0&&isMediaAt(pinchX,pinchY);
        }else if(action==MotionEvent.ACTION_MOVE&&pinching&&event.getPointerCount()>=2){
            pinchSpan=(float)Math.hypot(event.getX(0)-event.getX(1),event.getY(0)-event.getY(1));
        }else if(action==MotionEvent.ACTION_POINTER_UP){
            final boolean same=touchFrame==frameGeneration;
            boolean zoom=pinching&&same&&pinchSpan>0&&pinchStartSpan>0;
            cancelTouch();
            if(zoom)sendNativePointer(nativeX(pinchX),nativeY(pinchY),nativeX(pinchX),nativeY(pinchY),
                (double)pinchSpan/pinchStartSpan,false);
        }else if(action==MotionEvent.ACTION_UP){
            final boolean same=touchPointerId==event.getPointerId(0)&&touchFrame==frameGeneration;
            cancelTouch();getParent().requestDisallowInterceptTouchEvent(false);
            if(!same)return true;
            float dx=event.getX()-touchStartX,dy=event.getY()-touchStartY;
            int slop=android.view.ViewConfiguration.get(getContext()).getScaledTouchSlop();
            boolean tap=dx*dx+dy*dy<=slop*slop;
            int x=tap?fromX:nativeX(event.getX()),y=tap?fromY:nativeY(event.getY());
            if(tap)performClick();
            if(tap&&isMediaAt(touchStartX,touchStartY)){
                long now=event.getEventTime();long generation=frameGeneration;
                int timeout=android.view.ViewConfiguration.getDoubleTapTimeout();
                int doubleSlop=android.view.ViewConfiguration.get(getContext()).getScaledDoubleTapSlop();
                if(pendingTap!=null&&previousTapFrame==generation&&now-previousTapTime<=timeout&&
                    Math.hypot(previousTapX-touchStartX,previousTapY-touchStartY)<=doubleSlop){
                    cancelPendingTap();sendNativePointer(x,y,x,y,1.0,true);
                }else{
                    cancelPendingTap();previousTapTime=now;previousTapFrame=generation;
                    previousTapX=touchStartX;previousTapY=touchStartY;
                    pendingTap=()->{pendingTap=null;if(frameGeneration==generation)sendNativePointer(x,y,x,y,null,false);};
                    postDelayed(pendingTap,timeout);
                }
            }else{
                cancelPendingTap();sendNativePointer(x,y,fromX,fromY,null,false);
            }
        }
        return true;
    }
    private JSONArray entries(){JSONArray a=accessibilityTree.optJSONArray("nodes");return a==null?new JSONArray():a;}
    private int nodeCount(){return entries().length();}
    private Rect bounds(int i){
        JSONObject node=entries().optJSONObject(i);JSONArray r=node==null?null:node.optJSONArray("rect");
        if(r==null||bitmap==null)return new Rect();
        float sx=(float)getWidth()/bitmap.getWidth(),sy=(float)getHeight()/bitmap.getHeight();
        return new Rect(Math.round(r.optInt(0)*sx),Math.round(r.optInt(1)*sy),
            Math.round((r.optInt(0)+r.optInt(2))*sx),Math.round((r.optInt(1)+r.optInt(3))*sy));
    }
    private boolean actionable(int i){JSONObject n=entries().optJSONObject(i);return n!=null&&n.optBoolean("actionable");}
    private boolean activateNode(int i){
        if(!actionable(i)||pending||closed)return false;
        try{render(new JSONObject().put("method","accessibilityAction")
            .put("frame",accessibilityTree.getLong("frame")).put("index",i).toString());return true;}
        catch(Exception e){Toast.makeText(getContext(),"Control unavailable",Toast.LENGTH_SHORT).show();return false;}
    }
    private void notifyNode(int i,int eventType){
        if(i<0||i>=nodeCount())return;
        AccessibilityManager manager=(AccessibilityManager)getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        if(manager==null||!manager.isEnabled()||getParent()==null)return;
        AccessibilityEvent e=AccessibilityEvent.obtain(eventType);
        e.setPackageName(getContext().getPackageName());e.setClassName("android.view.View");
        e.setSource(this,i+1);e.getText().add(entries().optJSONObject(i).optString("label"));
        getParent().requestSendAccessibilityEvent(this,e);
    }
    @Override public AccessibilityNodeProvider getAccessibilityNodeProvider(){return nodes;}
    private final class Nodes extends AccessibilityNodeProvider{
        @Override public AccessibilityNodeInfo createAccessibilityNodeInfo(int id){
            if(id==View.NO_ID){
                AccessibilityNodeInfo host=AccessibilityNodeInfo.obtain(PackageView.this);
                onInitializeAccessibilityNodeInfo(host);
                for(int i=0;i<nodeCount();i++)host.addChild(PackageView.this,i+1);
                return host;
            }
            int i=id-1;JSONObject data=entries().optJSONObject(i);if(data==null)return null;
            AccessibilityNodeInfo n=AccessibilityNodeInfo.obtain();
            n.setSource(PackageView.this,id);n.setParent(PackageView.this);
            n.setPackageName(getContext().getPackageName());n.setEnabled(true);n.setVisibleToUser(isShown());
            n.setText(data.optString("label"));n.setFocusable(true);n.setAccessibilityFocused(focused==i);
            String role=data.optString("role");n.setClassName(actionable(i)?"android.widget.Button":role.equals("image")?"android.widget.ImageView":"android.widget.TextView");
            if(android.os.Build.VERSION.SDK_INT>=28&&role.equals("heading"))n.setHeading(true);
            Rect r=bounds(i);n.setBoundsInParent(r);int[] offset=new int[2];getLocationOnScreen(offset);
            r.offset(offset[0],offset[1]);n.setBoundsInScreen(r);
            n.addAction(focused==i?AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS:AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS);
            if(actionable(i)){n.setClickable(true);n.addAction(AccessibilityNodeInfo.ACTION_CLICK);}
            return n;
        }
        @Override public AccessibilityNodeInfo findFocus(int type){
            return focused<0?null:createAccessibilityNodeInfo(focused+1);
        }
        @Override public boolean performAction(int id,int action,Bundle args){
            int i=id-1;if(i<0||i>=nodeCount())return false;
            if(action==AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS){
                if(focused==i)return false;
                int old=focused;focused=i;invalidate();
                if(old>=0)notifyNode(old,AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);
                notifyNode(i,AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED);return true;
            }
            if(action==AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS&&focused==i){
                focused=-1;invalidate();notifyNode(i,AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED);return true;
            }
            if(action==AccessibilityNodeInfo.ACTION_CLICK&&actionable(i))return activateNode(i);
            return false;
        }
    }
    @Override public boolean dispatchHoverEvent(MotionEvent event){
        AccessibilityManager manager=(AccessibilityManager)getContext().getSystemService(Context.ACCESSIBILITY_SERVICE);
        if(manager!=null&&manager.isTouchExplorationEnabled()){
            int next=-1;
            if(event.getActionMasked()!=MotionEvent.ACTION_HOVER_EXIT)
                for(int i=nodeCount()-1;i>=0;i--)if(bounds(i).contains((int)event.getX(),(int)event.getY())){next=i;break;}
            if(next!=hovered){int old=hovered;hovered=next;
                if(old>=0)notifyNode(old,AccessibilityEvent.TYPE_VIEW_HOVER_EXIT);
                if(next>=0)notifyNode(next,AccessibilityEvent.TYPE_VIEW_HOVER_ENTER);}
            return true;
        }
        return super.dispatchHoverEvent(event);
    }
    @Override public boolean onKeyDown(int key,KeyEvent e){
        if(key==KeyEvent.KEYCODE_TAB||key==KeyEvent.KEYCODE_DPAD_DOWN||key==KeyEvent.KEYCODE_DPAD_UP){
            int n=nodeCount(),step=e.isShiftPressed()||key==KeyEvent.KEYCODE_DPAD_UP?-1:1;
            if(n>0)for(int j=0;j<n;j++){
                keyboardFocus=(keyboardFocus+step+n)%n;
                if(actionable(keyboardFocus)){invalidate();notifyNode(keyboardFocus,AccessibilityEvent.TYPE_VIEW_FOCUSED);return true;}
            }
        }
        if((key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_DPAD_CENTER)&&keyboardFocus>=0)return activateNode(keyboardFocus);
        return super.onKeyDown(key,e);
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void close() {closeWithRelease(null);}
    /** A host that owns the file and descriptor scopes releases them only
     * after the view's serialized worker has actually drained. */
    public void closeWithRelease(Runnable release) {
        if(!lifetime.beginClose(release))return;
        closed=true;cancelPendingTap();
        Runnable closeUi=()->{
            try{
                cancelTouch();bitmap=null;frameObserver=null;
                for(AlertDialog child:new java.util.ArrayList<>(childDialogs))child.dismiss();
                ForeignMemory.collect();if(resultPane!=null)resultPane.close();textPane.close();collectionPane.close();researchPane.close();if(portraitReferencePane!=null)portraitReferencePane.close();
                if(acquisitionPane!=null)acquisitionPane.close();if(acquisitionBatch!=null)acquisitionBatch.close();
                if(creatorPane!=null)creatorPane.close();removeCallbacks(advance);
            }finally{
                try{file.cancel();}finally{
                    worker.execute(()->{try{audio.close();}finally{lifetime.release();}});
                    worker.shutdown();
                }
            }
        };
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper())closeUi.run();
        else main.post(closeUi);
    }
}
