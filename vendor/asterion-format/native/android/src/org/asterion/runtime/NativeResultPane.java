package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.MotionEvent;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.ExecutorService;

/** Direct inspection of the retained native handles returned by real
 * production. A preview is disposable; the original object and resource
 * identities remain the only authorities. */
final class NativeResultPane {
    interface Failure { void report(Exception error); }
    private final Context context;
    private final NativePackage file;
    private final ExecutorService worker;
    private final Failure failure;
    private final PackageView.OutputPicker picker;
    private final PackageView.InputPicker inputPicker;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ArrayList<JSONObject> objects=new ArrayList<>(), artifacts=new ArrayList<>();
    private final Set<String> objectKeys=new HashSet<>(), artifactKeys=new HashSet<>();
    private final Map<String,JSONObject> retainedTasks=new HashMap<>(),retainedResults=new HashMap<>();
    private boolean open=true;
    private AlertDialog dialog;
    private final Runnable dismissed;
    private final java.util.function.Consumer<JSONObject> openText;
    private final java.util.function.BiConsumer<JSONObject,JSONObject> startVariation;
    private final java.util.function.Consumer<JSONObject> openCorrection;
    private final java.util.function.Consumer<JSONObject> openAudioForm,openPromotion,observeRetainedAudio;
    private JSONObject currentOutput;
    private static final int MAX_RESTORATION_ALTERNATIVES=6;
    private JSONObject restorationRaw,restorationCandidate;
    private String restorationGrid="local";
    private final Map<String,JSONObject> restorationMembers=new LinkedHashMap<>();
    private int restorationRawIndex=-1,restorationCandidateIndex=-1,restorationAutomaticIndex=-1,restorationPeerAutomaticIndex=-1;
    private TextView restorationStatus;
    private boolean restorationManuallySelected,restorationVerified,restorationReviewPending;
    private JSONObject exactResult(JSONObject handle){
        try{return retainedResults.get(key(handle,"object"));}catch(Exception e){return null;}
    }
    private JSONObject exactCheckpoint(JSONObject handle)throws Exception{
        return retainedTasks.get(key(handle,"object"));
    }
    private final ArrayList<Slot> slots=new ArrayList<>();
    private Slot playing;
    private CheckBox linked;
    private boolean compareVisible=false,exactAnimationPair=false;
    private Button nativeFrames;
    private NativeAnimationTimeline timeline;
    private void refreshNativeFrames(){
        if(nativeFrames==null)return;
        int count=compareVisible?2:1;
        boolean available=slots.size()>=count;
        for(int i=0;available&&i<count;i++){
            Slot slot=slots.get(i);
            available=slot.presentation!=null&&slot.presentation.optJSONObject("retainedAnimation")!=null&&
                !slot.currentHandle.optBoolean("hostView")&&!slot.currentHandle.optBoolean("outputView");
        }
        nativeFrames.setText(compareVisible?"Compare synchronized native frames":"Inspect native frames");
        nativeFrames.setVisibility(available?View.VISIBLE:View.GONE);
    }
    private void openNativeFrames(){
        if(!open)return;
        try{
            NativeAnimationTimeline.Source[] sources=new NativeAnimationTimeline.Source[compareVisible?2:1];
            for(int i=0;i<sources.length;i++){
                Slot slot=slots.get(i);
                if(slot.currentHandle.optBoolean("hostView")||slot.currentHandle.optBoolean("outputView"))
                    throw new IOException("Open the local Animation producer for source frame inspection.");
                slot.pause();
                sources[i]=new NativeAnimationTimeline.Source(slot.presentation);
            }
            if(exactAnimationPair){
                JSONObject receipt=currentOutput.getJSONObject("correction");
                if(!sources[0].object.equals(receipt.opt("source"))||!sources[0].construction.equals(receipt.opt("construction"))||
                   !sources[0].resource.equals(receipt.opt("resource"))||
                   (sources.length==2&&!sources[1].construction.equals(currentOutput.opt("construction"))))
                    throw new IOException("The retained original or corrected construction changed.");
            }
            if(timeline!=null)timeline.close();
            timeline=new NativeAnimationTimeline(context,file,worker,sources);
            timeline.open();
        }catch(Exception error){failure.report(error);}
    }

    NativeResultPane(Context context,NativePackage file,ExecutorService worker,Failure failure,PackageView.OutputPicker picker,PackageView.InputPicker inputPicker,Runnable dismissed,java.util.function.Consumer<JSONObject> openText,
                     java.util.function.BiConsumer<JSONObject,JSONObject> startVariation,java.util.function.Consumer<JSONObject> openCorrection,java.util.function.Consumer<JSONObject> openAudioForm,java.util.function.Consumer<JSONObject> openPromotion,java.util.function.Consumer<JSONObject> observeRetainedAudio){
        this.context=context;this.file=file;this.worker=worker;this.failure=failure;this.picker=picker;this.inputPicker=inputPicker;this.dismissed=dismissed;this.openText=openText;this.startVariation=startVariation;this.openCorrection=openCorrection;this.openAudioForm=openAudioForm;this.openPromotion=openPromotion;this.observeRetainedAudio=observeRetainedAudio;
    }
    private static JSONObject pin(JSONObject h,String method)throws Exception{
        JSONObject q=new JSONObject().put("method",method).put("namespace",h.getString("namespace"))
            .put("revision",h.getString("revision")).put("expected",h.getString("revision"));
        for(String key:new String[]{"outputView","hostView"})if(h.has(key))q.put(key,h.get(key));
        return q;
    }
    private static String key(JSONObject h,String id)throws Exception{
        return h.getString("namespace")+":"+h.getString("revision")+":"+h.getString(id);
    }
    private void collect(JSONObject output)throws Exception{
        JSONArray rows=output.optJSONArray("outputs");
        if(rows!=null)for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);if(row==null)continue;
            if(row.has("production"))collect(row.getJSONObject("production"));
            else if(row.has("object")){
                String id=key(row,"object");if(objectKeys.add(id))objects.add(row);
                retainedResults.putIfAbsent(id,output);
                JSONObject checkpoint=output.optJSONObject("taskCheckpoint");if(checkpoint!=null)retainedTasks.putIfAbsent(id,checkpoint);
            }
        }
        JSONArray extra=output.optJSONArray("objects");
        if(extra!=null)for(int i=0;i<extra.length();i++){
            JSONObject row=extra.getJSONObject(i);if(row.has("object")){
                String id=key(row,"object");if(objectKeys.add(id))objects.add(row);
                retainedResults.putIfAbsent(id,output);
            }
        }
        JSONArray exports=output.optJSONArray("artifacts");
        if(exports!=null)for(int i=0;i<exports.length();i++){
            JSONObject row=exports.getJSONObject(i);if(artifactKeys.add(key(row,"resource")))artifacts.add(row);
        }
    }
    private Button action(String title,Runnable run){Button b=new Button(context);b.setAllCaps(false);b.setText(title);b.setOnClickListener(v->run.run());return b;}
    private static void collectSceneSaveRequests(JSONObject output,Map<String,JSONObject> requests)throws Exception{
        JSONObject offer=output.optJSONObject("nativeSceneSaveOffer");
        if(offer!=null){
            JSONObject request=pin(offer,"nativeSaveE03Scene").put("operation","prepare").put("object",offer.getString("object"));
            requests.putIfAbsent(key(offer,"object"),request);
        }
        for(String list:new String[]{"outputs","objects"}){
            JSONArray rows=output.optJSONArray(list);
            for(int i=0;rows!=null&&i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i),nested=row==null?null:row.optJSONObject("production");
                if(nested!=null)collectSceneSaveRequests(nested,requests);
            }
        }
    }
    /** The restored spatial/planar result carries the exact producer-bound
     * media source. Its synchronized comparison may never pick list ordinals. */
    static int[] animationCorrectionPair(JSONObject previous,JSONObject current,List<JSONObject> selectable)throws Exception{
        if(previous==null||current==null)return null;
        JSONObject correction=current.optJSONObject("correction");
        if(correction==null||correction.optBoolean("canonicalPublication",true))return null;
        String schema=correction.optString("schema");
        boolean retained="asterion.retained-spatial-animation-correction/1".equals(schema)||"asterion.retained-planar-animation-correction/1".equals(schema);
        boolean immediate=schema.isEmpty()&&"owned-exact-native-input-samples-outside-frame-window-and-region".equals(correction.optString("preservation"));
        if(!retained&&!immediate)return null;
        JSONObject edit=retained?correction.optJSONObject("edit"):current.optJSONObject("animationCorrectionEvidence");
        JSONObject source=edit==null?null:edit.optJSONObject("source");
        if(source==null||source.optString("namespace").isEmpty()||source.optString("revision").isEmpty()||correction.optString("source").isEmpty())return null;
        final String expected=source.getString("namespace")+":"+source.getString("revision")+":"+correction.getString("source");
        JSONArray originals=previous.optJSONArray("outputs"),outputs=current.optJSONArray("outputs");
        if(originals==null||outputs==null||outputs.length()!=1)return null;
        int originalCount=0;
        for(int i=0;i<originals.length();i++){
            JSONObject row=originals.optJSONObject(i);
            if(row!=null&&row.has("object")&&expected.equals(key(row,"object")))originalCount++;
        }
        JSONObject corrected=outputs.optJSONObject(0);
        if(originalCount!=1||corrected==null||!corrected.has("object")||!source.getString("namespace").equals(corrected.optString("namespace"))||
           !source.getString("revision").equals(corrected.optString("revision")))return null;
        final String candidate=key(corrected,"object");
        if(expected.equals(candidate))return null;
        int a=-1,b=-1;
        for(int i=0;i<selectable.size();i++){
            String actual=key(selectable.get(i),"object");
            if(expected.equals(actual)){if(a>=0)return null;a=i;}
            if(candidate.equals(actual)){if(b>=0)return null;b=i;}
        }
        return a>=0&&b>=0?new int[]{a,b}:null;
    }
    static boolean matchesAnimationBaseline(JSONObject current,JSONObject previous)throws Exception{
        JSONObject receipt=current.getJSONObject("correction"),expected=receipt.getJSONObject("sourceTask");
        JSONObject actual=previous.getJSONObject("taskCheckpoint");
        JSONObject source=receipt.getJSONObject("edit").getJSONObject("source");
        if(!Boolean.TRUE.equals(actual.opt("recoveredActualBytes"))||!Boolean.FALSE.equals(actual.opt("newExecution"))||
           !Boolean.FALSE.equals(receipt.opt("canonicalPublication"))||!source.getString("object").equals(receipt.opt("construction"))||
           !receipt.getString("construction").equals(previous.opt("construction"))||
           !source.getString("revision").equals(previous.opt("revision"))||!source.getString("namespace").equals(previous.opt("namespace")))
            return false;
        for(String field:new String[]{"task","stage","checkpoint"})if(!expected.get(field).equals(actual.opt(field)))return false;
        JSONArray outputs=previous.getJSONArray("outputs");
        int found=0;
        for(int i=0;i<outputs.length();i++){
            JSONObject row=outputs.getJSONObject(i);
            if(receipt.getString("source").equals(row.opt("object"))&&!row.optBoolean("hostView")&&!row.optBoolean("outputView")&&
               source.getString("namespace").equals(row.opt("namespace"))&&source.getString("revision").equals(row.opt("revision")))found++;
        }
        return found==1;
    }
    private void offerAnimationBaseline(LinearLayout form,JSONObject current)throws Exception{
        JSONObject receipt=current.optJSONObject("correction");
        if(receipt==null||receipt.optBoolean("canonicalPublication",true)||receipt.optJSONObject("sourceTask")==null||
           !Arrays.asList("asterion.retained-planar-animation-correction/1","asterion.retained-spatial-animation-correction/1").contains(receipt.optString("schema")))return;
        JSONObject source=receipt.getJSONObject("edit").getJSONObject("source");
        JSONObject witness=receipt.getJSONObject("sourceTask");
        if(!source.getString("namespace").equals(current.opt("namespace"))||!source.getString("revision").equals(current.opt("revision"))||
           !source.getString("object").equals(receipt.opt("construction"))||current.getJSONArray("outputs").length()!=1)return;
        JSONObject candidate=current.getJSONArray("outputs").getJSONObject(0);
        if(candidate.optBoolean("hostView")||candidate.optBoolean("outputView"))return;
        Button reopen=new Button(context);reopen.setAllCaps(false);reopen.setText("Reopen exact original and compare");
        form.addView(reopen);
        reopen.setOnClickListener(v->{
            if(!open)return;
            reopen.setEnabled(false);if(playing!=null)playing.pause();
            worker.execute(()->{try{
                JSONObject q=pin(source,"derivativeTask").put("operation","result")
                    .put("task",witness.getString("task")).put("stage",witness.getLong("stage"));
                JSONObject previous=new JSONObject(file.request(q.toString()));
                if(!matchesAnimationBaseline(current,previous))
                    throw new IOException("The recovered original differs from the correction checkpoint.");
                JSONObject pair=new JSONObject().put("previousResult",previous).put("currentResult",current);
                ui.post(()->{if(open){close();openCorrection.accept(pair);}});
            }catch(Exception e){ui.post(()->{if(open){reopen.setEnabled(true);failure.report(e);}});}});
        });
    }
    static boolean rasterRestoration(JSONObject correction){
        if(correction==null||correction.optBoolean("canonicalPublication",true))return false;
        String scope=correction.optString("scope"),outside=correction.optString("outsideRegion");
        boolean sparse="native-sparse-image-region-correction".equals(scope)&&"protected-exact-source-samples".equals(outside);
        boolean fixed="raster-samples".equals(scope)&&"protected-decoded-source-samples".equals(outside);
        JSONObject raw=correction.optJSONObject("rawBaseline");
        // Both actual producers protect the retained source. Refuse generic
        // images and metadata shells that do not name that same raw artifact.
        JSONObject grid=correction.optJSONObject("comparisonGrid");
        boolean larger="native-proportional-raster-reconstruction".equals(scope)&&grid!=null&&
            "asterion.retained-raster-evaluation-grid/1".equals(grid.optString("schema"))&&
            grid.optJSONArray("targetExtent")!=null&&grid.optJSONArray("targetExtent").length()==2;
        return (sparse||fixed||larger)&&raw!=null&&"not-authorized".equals(raw.optString("replacement"))&&
            raw.optString("sha256").matches("[0-9a-f]{64}")&&!raw.optString("namespace").isEmpty()&&
            !raw.optString("revision").isEmpty()&&!raw.optString("object").isEmpty()&&
            !raw.optString("construction").isEmpty()&&!raw.optString("resource").isEmpty()&&
            raw.optString("object").equals(correction.optString("source"))&&
            raw.optString("construction").equals(correction.optString("construction"))&&
            raw.optString("resource").equals(correction.optString("resource"));
    }
    private int indexOfExactOutput(JSONObject handle)throws Exception{
        if(handle==null||handle.optBoolean("hostView")||handle.optBoolean("outputView"))return -1;
        String exact=key(handle,"object");
        for(int i=0;i<objects.size();i++)if(exact.equals(key(objects.get(i),"object")))return i;
        return -1;
    }
    private static boolean sameRetainedResult(JSONObject expected,JSONObject actual){
        if(expected==null||actual==null)return false;
        for(String field:new String[]{"namespace","revision","object"}){
            String value=expected.optString(field);
            if(value.isEmpty()||!value.equals(actual.optString(field)))return false;
        }
        return true;
    }
    private static boolean localRestorationMember(JSONObject raw,JSONObject candidate){
        return candidate!=null&&!candidate.optBoolean("hostView")&&!candidate.optBoolean("outputView")&&
            !candidate.optString("object").isEmpty()&&!sameRetainedResult(raw,candidate)&&
            raw.optString("namespace").equals(candidate.optString("namespace"))&&
            raw.optString("revision").equals(candidate.optString("revision"));
    }
    private static boolean exactRestorationArtifact(JSONObject before,JSONObject after){
        if(!sameRetainedResult(before,after))return false;
        for(String field:new String[]{"resource","construction","sha256"}){
            String expected=before.optString(field);
            if(expected.isEmpty()||!expected.equals(after.optString(field)))return false;
        }
        return true;
    }
    private void prepareRestorationPair(JSONObject wrapper,JSONObject previous,JSONObject current)throws Exception{
        if(previous==null)return;
        JSONObject correction=wrapper.optJSONObject("retainedRasterCorrection");
        if(correction==null)correction=current.optJSONObject("correction");
        if(!rasterRestoration(correction))return;
        JSONObject raw=correction.getJSONObject("rawBaseline");
        JSONArray before=previous.optJSONArray("outputs"),after=current.optJSONArray("outputs");
        if(before==null||after==null||after.length()!=1)return;
        boolean present=false;
        for(int i=0;i<before.length();i++)if(sameRetainedResult(raw,before.optJSONObject(i))){present=true;break;}
        JSONObject candidate=after.optJSONObject(0);
        if(!present||!localRestorationMember(raw,candidate))return;
        int originalIndex=indexOfExactOutput(raw),candidateIndex=indexOfExactOutput(candidate);
        if(originalIndex<0||candidateIndex<0)return;

        // Only previously produced candidates carried by this pane's own
        // repeated correction action may join. A signed delivery cannot add
        // handles, and each member is independently reopened by native code.
        if("native-proportional-raster-reconstruction".equals(correction.optString("scope")))
            restorationGrid=correction.getJSONObject("comparisonGrid").getJSONArray("targetExtent").toString();
        JSONObject prior=previous.optJSONObject("retainedRasterCohort");
        if(prior!=null){
            JSONArray rows=prior.optJSONArray("candidates");
            if(!restorationGrid.equals(prior.optString("grid","local"))||!exactRestorationArtifact(raw,prior.optJSONObject("rawBaseline"))||
                rows==null||rows.length()<1||rows.length()>=MAX_RESTORATION_ALTERNATIVES)
                throw new IOException("The retained restoration alternatives do not share this exact original.");
            Map<String,JSONObject> cohort=new LinkedHashMap<>();
            for(int i=0;i<rows.length();i++){
                JSONObject member=rows.optJSONObject(i);
                if(!localRestorationMember(raw,member)||cohort.put(member.getString("object"),member)!=null)
                    throw new IOException("A restoration alternative is not a distinct local retained result.");
            }
            // A deterministic operation may return exactly the same retained
            // object; it is one alternative, not a second vote for itself.
            cohort.put(candidate.getString("object"),candidate);
            collect(new JSONObject().put("outputs",new JSONArray(cohort.values())));
            restorationMembers.putAll(cohort);
        }else restorationMembers.put(candidate.getString("object"),candidate);
        restorationRaw=raw;restorationCandidate=candidate;
        restorationRawIndex=originalIndex;restorationCandidateIndex=candidateIndex;restorationAutomaticIndex=originalIndex;
    }
    private JSONObject restorationComparisonBase(JSONObject handle,JSONObject base,String grid)throws JSONException{
        if(!sameRetainedResult(restorationRaw,handle)||!restorationGrid.equals(grid)||restorationMembers.isEmpty())return base;
        JSONObject original=new JSONObject();
        for(String field:new String[]{"outputs","objects","artifacts","taskCheckpoint"})
            if(base.has(field))original.put(field,base.get(field));
        return original.put("retainedRasterCohort",new JSONObject().put("grid",grid).put("rawBaseline",restorationRaw)
            .put("candidates",new JSONArray(restorationMembers.values())));
    }
    /** The opening host can read only the presently visible comparison
     * identities. This neither grants access nor serves as review evidence. */
    JSONObject retainedRefinementReviewCohort()throws JSONException{
        if(!open||restorationRaw==null||restorationMembers.isEmpty())return null;
        return new JSONObject().put("rawBaseline",new JSONObject(restorationRaw.toString()))
            .put("candidates",new JSONArray(new JSONArray(restorationMembers.values()).toString()));
    }
    /** Consume already signed proof for this visible comparison only. An
     * independent reviewer, never the producer or this pane, issues it. */
    boolean applyAuthorizedRefinement(JSONObject offered)throws Exception{
        if(!open||restorationRaw==null||slots.isEmpty()||restorationReviewPending)return false;
        final boolean cohort=restorationMembers.size()>1;
        final String operation=cohort?"selectIndependentRefinementSet":"selectIndependentRefinement";
        if(!"nativeResultCorrection".equals(offered.optString("method"))||
            !operation.equals(offered.optString("operation"))||!sameRetainedResult(restorationRaw,offered))return false;
        JSONObject request=pin(restorationRaw,"nativeResultCorrection").put("operation",operation)
            .put("object",restorationRaw.getString("object")).put("refinementPolicy",offered.getJSONObject("refinementPolicy"))
            .put("updateViewSelection",false);
        if(cohort){
            JSONArray rows=offered.optJSONArray("refinementCandidates");
            if(rows==null||rows.length()!=restorationMembers.size())return false;
            JSONArray exact=new JSONArray();Set<String> seen=new HashSet<>();
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                if(row==null||row.length()!=2)return false;
                String object=row.optString("candidateObject");
                JSONObject proof=row.optJSONObject("refinementReview");
                if(proof==null||!restorationMembers.containsKey(object)||!seen.add(object))return false;
                exact.put(new JSONObject().put("candidateObject",object).put("refinementReview",proof));
            }
            request.put("refinementCandidates",exact);
        }else{
            if(!restorationCandidate.getString("object").equals(offered.optString("candidateObject")))return false;
            request.put("candidateObject",restorationCandidate.getString("object")).put("refinementReview",offered.getJSONObject("refinementReview"));
        }
        final String wire=request.toString();
        final Slot first=slots.get(0);
        restorationReviewPending=true;
        worker.execute(()->{try{
            JSONObject response=new JSONObject(file.request(wire));
            JSONObject selected=verifiedRefinementMember(response,restorationRaw,restorationMembers,cohort);
            final boolean choseCandidate=!sameRetainedResult(restorationRaw,selected);
            final int selectedIndex=indexOfExactOutput(selected);
            if(selectedIndex<0)throw new IOException("The verified restoration is not in this active comparison.");
            final boolean tied="tied-best-immutable-raw-fallback".equals(response.optString("reason"));
            ui.post(()->{restorationReviewPending=false;if(open){
                restorationVerified=true;
                // A delivered review never steers a manually selected view.
                if(!restorationManuallySelected&&first.selection.getSelectedItemPosition()==restorationAutomaticIndex){
                    restorationAutomaticIndex=selectedIndex;
                    final Slot peer=slots.size()>1?slots.get(1):null;
                    final boolean peerStillAutomatic=peer!=null&&peer.selection.getSelectedItemPosition()==restorationPeerAutomaticIndex;
                    if(peerStillAutomatic)restorationPeerAutomaticIndex=choseCandidate?restorationRawIndex:restorationCandidateIndex;
                    first.selection.setSelection(restorationAutomaticIndex);
                    if(peerStillAutomatic)peer.selection.setSelection(restorationPeerAutomaticIndex);
                }
                restorationStatus.setText(choseCandidate?(cohort?
                    "Independent comparison selected the uniquely best measured restoration. Original retained.":
                    "Independent comparison verified restoration improvement. Original retained."):tied?
                    "Best measured alternatives tied. Original remains the default.":
                    "No restoration met the independent comparison criteria. Original retained.");
            }});
        }catch(Exception unverified){ui.post(()->{
            // A rejected delivery is not evidence that a previously verified
            // result should be replaced. With no valid proof the default is raw.
            restorationReviewPending=false;
            if(open&&!restorationVerified)
                restorationStatus.setText("Independent restoration review could not be verified. Original remains the default.");
        });}});
        return true;
    }
    static JSONObject verifiedRefinementMember(JSONObject response,JSONObject raw,Map<String,JSONObject> expected,boolean cohort)throws Exception{
        final String schema=cohort?"asterion.retained-raster-refinement-set-selection/1":"asterion.retained-raster-refinement-selection/1";
        if(!schema.equals(response.optString("schema"))||response.optBoolean("canonicalPublication",true)||
            !exactRestorationArtifact(raw,response.optJSONObject("rawBaseline"))||
            !"not-authorized".equals(response.getJSONObject("rawBaseline").optString("replacement")))
            throw new IOException("The independent review returned a different retained original.");
        Map<String,JSONObject> nativeMembers=new HashMap<>();
        Set<String> admissible=new HashSet<>();
        if(cohort){
            JSONArray rows=response.optJSONArray("alternatives");
            if(rows==null||rows.length()!=expected.size())
                throw new IOException("The independently ranked alternatives are incomplete.");
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.getJSONObject(i),candidate=row.getJSONObject("candidate");
                String object=candidate.getString("object");
                if(!sameRetainedResult(expected.get(object),candidate)||nativeMembers.put(object,candidate)!=null)
                    throw new IOException("The independent ranking substituted a retained alternative.");
                if(row.getBoolean("individuallyAdmissible"))admissible.add(object);
            }
        }else{
            JSONObject candidate=response.getJSONObject("candidate");
            String object=candidate.getString("object");
            if(!sameRetainedResult(expected.get(object),candidate))
                throw new IOException("The independent review returned a different retained candidate.");
            nativeMembers.put(object,candidate);
            if(response.getBoolean("candidateSelected"))admissible.add(object);
        }
        JSONObject selected=response.getJSONObject("selected");
        String object=selected.getString("object");
        boolean winner=response.getBoolean("candidateSelected");
        final String reason=response.optString("reason");
        final boolean recognized=winner?(cohort?"unique-best-measured-fidelity":"strict-measured-fidelity-improvement").equals(reason):
            ("immutable-raw-fallback".equals(reason)&&admissible.isEmpty())||
            (cohort&&"tied-best-immutable-raw-fallback".equals(reason)&&admissible.size()>=2);
        JSONObject pinned=winner?nativeMembers.get(object):raw;
        if(!recognized||!exactRestorationArtifact(pinned,selected)||!sameRetainedResult(pinned,response.optJSONObject("selection"))||
            (winner&&!admissible.contains(object)))
            throw new IOException("Native review did not select the original or an exact independently admitted alternative.");
        return selected;
    }

    void open(JSONObject output)throws Exception{open(output,null);}
    void open(JSONObject output,java.util.function.Consumer<JSONObject> openSceneSave)throws Exception{
        JSONObject previous=output.optJSONObject("previousResult"),latest=output.optJSONObject("currentResult");
        final JSONObject current=latest==null?output:latest;currentOutput=current;
        if(previous!=null)collect(previous);
        collect(current);
        Map<String,JSONObject> sceneSaves=new LinkedHashMap<>();
        if(openSceneSave!=null)collectSceneSaveRequests(current,sceneSaves);
        if(objects.isEmpty()&&artifacts.isEmpty()&&sceneSaves.isEmpty())throw new IOException("No actual native result is available.");
        LinearLayout form=new LinearLayout(context);form.setOrientation(1);
        ScrollView scroll=new ScrollView(context);scroll.addView(form);
        for(JSONObject request:sceneSaves.values())form.addView(action("Save editable scene",()->openSceneSave.accept(request)));
        final int[] correctedPair=animationCorrectionPair(previous,current,objects);
        exactAnimationPair=correctedPair!=null;
        if(previous==null)offerAnimationBaseline(form,current);
        if(correctedPair==null)prepareRestorationPair(output,previous,current);
        if(restorationRaw!=null){
            restorationStatus=new TextView(context);
            restorationStatus.setText(restorationMembers.size()>1?
                "Original is the default. "+restorationMembers.size()+" retained alternatives await independent comparison.":
                "Original is the default. No verified independent restoration comparison yet.");
            restorationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            form.addView(restorationStatus);
        }
        if(!objects.isEmpty()){
            Slot first=new Slot(correctedPair!=null?"Original animation":restorationRaw!=null?"Selected restoration result":"Result A",
                correctedPair!=null?correctedPair[0]:restorationRawIndex>=0?restorationRawIndex:0);
            if(correctedPair!=null)first.selection.setEnabled(false);
            slots.add(first);form.addView(first.root);
            nativeFrames=action("Inspect native frames",this::openNativeFrames);
            nativeFrames.setVisibility(View.GONE);
            if(objects.size()>1){
                LinearLayout secondary=new LinearLayout(context);secondary.setOrientation(1);
                CheckBox compare=new CheckBox(context);compare.setText(correctedPair==null?"Compare another retained result":"Compare exact corrected animation");form.addView(compare);
                linked=new CheckBox(context);linked.setText("Link player time in milliseconds · one audio result at a time");linked.setVisibility(View.GONE);form.addView(linked);form.addView(secondary);
                compare.setOnCheckedChangeListener((b,checked)->{
                    compareVisible=checked;
                    if(checked){if(secondary.getChildCount()==0){
                        int initial=correctedPair!=null?correctedPair[1]:restorationCandidateIndex>=0?
                            (first.selection.getSelectedItemPosition()!=restorationRawIndex?restorationRawIndex:restorationCandidateIndex):1;
                        if(restorationRawIndex>=0)restorationPeerAutomaticIndex=initial;
                        Slot second=new Slot(correctedPair==null?"Result B":"Corrected animation",initial);
                        if(correctedPair!=null)second.selection.setEnabled(false);
                        slots.add(second);secondary.addView(second.root);}
                        secondary.setVisibility(View.VISIBLE);linked.setVisibility(View.VISIBLE);}
                    else{if(slots.size()>1){slots.get(1).pause();slots.get(1).clearObservation();}secondary.setVisibility(View.GONE);linked.setVisibility(View.GONE);linked.setChecked(false);}
                    refreshNativeFrames();
                });
                linked.setOnCheckedChangeListener((b,checked)->{if(checked&&slots.size()>1)syncPeer(playing==null?first:playing,()->{});});
                if(correctedPair!=null)compare.setChecked(true);
            }
            form.addView(nativeFrames);refreshNativeFrames();
        }
        JSONArray candidates=current.optJSONArray("methodologyCandidates");
        if(candidates!=null&&candidates.length()>0){
            ArrayList<JSONObject> retained=new ArrayList<>();ArrayList<String> names=new ArrayList<>();
            for(int i=0;i<candidates.length();i++){JSONObject handle=candidates.getJSONObject(i);
                retained.add(handle);names.add("Candidate "+(handle.getLong("index")+1)+" · native construction");}
            Spinner choose=new Spinner(context);choose.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,names));
            choose.setContentDescription("Select exact retained Methodology candidate");form.addView(choose);
            form.addView(action("Inspect selected native construction",()->{int index=choose.getSelectedItemPosition();if(index>=0&&index<retained.size())inspectCandidate(retained.get(index),"",0,null);}));
            final Button promote=action("Create independent Character Knowledge",()->{
                int index=choose.getSelectedItemPosition();if(index>=0&&index<retained.size())preparePromotion(retained.get(index));
            });
            promote.setVisibility(View.GONE);form.addView(promote);
            final int[] serial={0};
            choose.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(AdapterView<?> parent){serial[0]++;promote.setVisibility(View.GONE);}
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){
                    final int generation=++serial[0];promote.setVisibility(View.GONE);
                    if(index<0||index>=retained.size())return;
                    JSONObject candidate=retained.get(index);
                    worker.execute(()->{try{
                        JSONObject reply=new JSONObject(file.request(promotionRequest(candidate,"prepare").toString()));
                        if(!"asterion.original-character/1".equals(reply.optString("protocol"))&&reply.optBoolean("available"))throw new IOException("E_INTEGRITY: original Character offer");
                        ui.post(()->{if(open&&serial[0]==generation)promote.setVisibility(reply.optBoolean("available")?View.VISIBLE:View.GONE);});
                    }catch(Exception e){ui.post(()->{if(open&&serial[0]==generation)promote.setVisibility(View.GONE);});}});
                }
            });
        }
        for(JSONObject artifact:artifacts){
            form.addView(action("Export "+artifact.optString("filename",artifact.optString("mime","native artifact")),()->prepareExport(artifact)));
        }
        JSONObject scoped=current.optJSONObject("recognitionCorrection");
        if(scoped!=null){
            TextView report=new TextView(context);report.setText("Scoped Identification reinspection · "+("verified-protected-candidates".equals(scoped.optString("status"))?"verified selected changes; independent acceptance pending":"no candidate met the exact protection check; original retained"));form.addView(report);
            JSONArray verified=scoped.optJSONArray("verified");
            for(int i=0;verified!=null&&i<verified.length();i++){
                JSONObject proof=verified.getJSONObject(i);TextView certificate=new TextView(context);
                certificate.setText("Original: "+proof.optJSONObject("before")+"\nCorrected: "+proof.optJSONObject("after")+"\nProtected evidence: "+proof.optJSONObject("verification"));form.addView(certificate);
            }
            JSONArray rejected=scoped.optJSONArray("rejected");for(int i=0;rejected!=null&&i<rejected.length();i++){JSONObject row=rejected.getJSONObject(i);TextView reason=new TextView(context);reason.setText("Unaccepted reading "+(row.optInt("reading")+1)+": "+row.optString("reason"));form.addView(reason);}
        }
        JSONObject reinspection=current.optJSONObject("reinspection");
        if(reinspection!=null&&"same-native-evidence-reinspection".equals(reinspection.optString("scope"))){
            TextView guidance=new TextView(context);guidance.setText("Reinspect the same captured originals and Knowledge pins. The previous result remains; a new observation is not a protected-field correction or canonical fact.");form.addView(guidance);
            EditText inquiry=new EditText(context);inquiry.setHint("Describe the evidence or ambiguity to reconsider");inquiry.setMinLines(2);form.addView(inquiry);
            Button again=new Button(context);again.setAllCaps(false);again.setText("Reinspect retained evidence");form.addView(again);
            again.setOnClickListener(v->{String instruction=inquiry.getText().toString().trim();if(instruction.isEmpty()){inquiry.setError("Describe the evidence to reconsider");return;}
                again.setEnabled(false);worker.execute(()->{try{
                    JSONObject q=pin(reinspection,"derivativeTask").put("operation","reinspect").put("task",reinspection.getString("task")).put("instruction",instruction);
                    JSONObject submitted=new JSONObject(file.request(q.toString()));
                    if(!"asterion.action-task/1".equals(submitted.optString("protocol"))||submitted.optJSONObject("task")==null)throw new IOException("No actual reinspection task was admitted.");
                    ui.post(()->{if(open){close();startVariation.accept(submitted,current);}});
                }catch(Exception e){ui.post(()->{if(open){again.setEnabled(true);failure.report(e);}});}});
            });
        }
        JSONObject variation=current.optJSONObject("variation");
        if(variation!=null&&"same-native-request-fresh-seed".equals(variation.optString("scope"))){
            Button again=new Button(context);again.setAllCaps(false);again.setText("Generate another variation from the same inputs");form.addView(again);
            again.setOnClickListener(v->{
                if(!open)return;again.setEnabled(false);if(playing!=null)playing.pause();
                worker.execute(()->{try{
                    JSONObject q=pin(variation,"derivativeTask").put("operation","variation").put("task",variation.getString("task"));
                    JSONObject submitted=new JSONObject(file.request(q.toString()));
                    if(!"asterion.action-task/1".equals(submitted.optString("protocol"))||submitted.optJSONObject("task")==null)throw new IOException("No actual variation task was admitted.");
                    ui.post(()->{if(open){close();startVariation.accept(submitted,current);}});
                }catch(Exception e){ui.post(()->{if(open){again.setEnabled(true);failure.report(e);}});}});
            });
        }
        dialog=new AlertDialog.Builder(context).setTitle("Retained native production").setView(scroll).setPositiveButton("Close",null).create();
        dialog.setOnDismissListener(d->close());dialog.show();
    }
    private static JSONObject promotionRequest(JSONObject candidate,String operation)throws Exception{
        JSONObject selection=new JSONObject();
        for(String key:new String[]{"namespace","revision","task","checkpoint","stage","index"})selection.put(key,candidate.get(key));
        return pin(candidate,"nativeOriginalCharacter").put("operation",operation).put("selection",selection);
    }
    private void preparePromotion(JSONObject candidate){
        if(!open)return;if(playing!=null)playing.pause();
        worker.execute(()->{try{
            JSONObject request=promotionRequest(candidate,"prepare");
            JSONObject offer=new JSONObject(file.request(request.toString()));
            if(!offer.optBoolean("available"))throw new IOException(offer.optString("reason","No authorized independent File Creator destination for this exact design."));
            if(!"asterion.original-character/1".equals(offer.optString("protocol")))throw new IOException("E_INTEGRITY: original Character construction offer");
            JSONObject exact=offer.getJSONObject("selection");
            for(String key:new String[]{"namespace","revision","task","checkpoint","stage","index"})if(!String.valueOf(candidate.get(key)).equals(String.valueOf(exact.get(key))))
                throw new IOException("E_STALE: selected original Character design changed");
            ui.post(()->{if(open)showPromotionForm(candidate,offer);});
        }catch(Exception e){ui.post(()->{if(open)failure.report(e);});}});
    }
    private void showPromotionForm(JSONObject candidate,JSONObject offer){
        try{
            JSONArray routes=offer.getJSONArray("routes");if(routes.length()==0)throw new IOException("No authorized independent Character destination.");
            JSONObject inventory=offer.getJSONObject("originalInventory");String root=offer.getString("sourceRoot");JSONArray fragments=inventory.getJSONArray("rows");
            if(!"asterion.original-character-source-inventory/1".equals(inventory.getString("schema"))||!inventory.getBoolean("completeNativeEnvelopeRetained")||inventory.getBoolean("claimsCanonicalTruth")||!root.matches("[a-f0-9]{64}")||fragments.length()==0||fragments.length()>4096)throw new IOException("Invalid authenticated original inventory");
            for(int i=0;i<fragments.length();i++){JSONObject row=fragments.getJSONObject(i);if(!row.getString("sourcePointer").startsWith("/")||!row.getString("digest").matches("[a-f0-9]{64}")||row.getLong("nativeBytes")<0)throw new IOException("Invalid source fragment");row.getBoolean("contextEligible");row.getString("role");}
            LinearLayout content=new LinearLayout(context);content.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Candidate "+(candidate.getLong("index")+1)+" · Preserve the original native construction and its representations. Independent review precedes publication; canonical registration is separate.");content.addView(guidance);
            Spinner route=new Spinner(context);ArrayList<String> labels=new ArrayList<>();
            for(int i=0;i<routes.length();i++)labels.add(routes.getJSONObject(i).getString("title"));
            route.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));route.setContentDescription("Authorized File Creator destination");content.addView(route);
            EditText name=new EditText(context);name.setSingleLine(true);name.setHint("Character name");content.addView(name);
            Runnable setIdentity=()->{JSONObject selected=routes.optJSONObject(route.getSelectedItemPosition());if(selected==null)return;
                name.setText(selected.isNull("identity")?"":selected.optString("identity"));name.setEnabled(!selected.optBoolean("identityFixed"));};
            route.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(AdapterView<?> parent){}
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){setIdentity.run();}
            });setIdentity.run();
            TextView evidence=new TextView(context);evidence.setText("Authenticated original source inventory\n"+root+"\nNot a preservation verdict or canonical identity.");content.addView(evidence);
            LinearLayout fragmentsPane=new LinearLayout(context);fragmentsPane.setOrientation(1);content.addView(fragmentsPane);
            final int[] offset={0};final AlertDialog[] holder={null};
            Runnable renderFragments=new Runnable(){public void run(){fragmentsPane.removeAllViews();try{
                for(int i=offset[0];i<Math.min(offset[0]+16,fragments.length());i++){JSONObject row=fragments.getJSONObject(i);String pointer=row.getString("sourcePointer");Button open=new Button(context);open.setAllCaps(false);open.setText(row.getString("role")+" · "+pointer+"\n"+row.getLong("nativeBytes")+" native bytes · "+(row.getBoolean("contextEligible")?"Context eligible":"Requires operative preservation"));open.setOnClickListener(v->{if(holder[0]!=null)holder[0].dismiss();inspectCandidate(candidate,pointer,0,root);});fragmentsPane.addView(open);}
                TextView page=new TextView(context);page.setText((offset[0]+1)+"–"+Math.min(offset[0]+16,fragments.length())+" / "+fragments.length());fragmentsPane.addView(page);
                if(offset[0]>0){Button back=new Button(context);back.setText("Previous fragments");back.setOnClickListener(v->{offset[0]-=16;run();});fragmentsPane.addView(back);}
                if(offset[0]+16<fragments.length()){Button next=new Button(context);next.setText("Next fragments");next.setOnClickListener(v->{offset[0]+=16;run();});fragmentsPane.addView(next);}
            }catch(Exception e){failure.report(e);}}};renderFragments.run();
            ScrollView scroll=new ScrollView(context);scroll.addView(content);
            AlertDialog form=new AlertDialog.Builder(context).setTitle("Create independent Character Knowledge").setView(scroll)
                .setPositiveButton("Create or reopen job",null).setNegativeButton("Close",null).create();
            holder[0]=form;
            form.setOnShowListener(d->form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String identity=name.getText().toString().trim();JSONObject selected=routes.optJSONObject(route.getSelectedItemPosition());
                if(identity.isEmpty()||selected==null){name.setError("Select a destination and enter a Character name");return;}
                form.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                worker.execute(()->{try{
                    JSONObject q=promotionRequest(candidate,"start").put("route",selected.getString("route")).put("identity",identity);
                    JSONObject result=new JSONObject(file.request(q.toString()));
                    if(!"asterion.native-creator/1".equals(result.optString("protocol"))||result.optJSONObject("promotion")==null)
                        throw new IOException("No actual original Character job was admitted.");
                    ui.post(()->{if(open){form.dismiss();close();openPromotion.accept(result);}});
                }catch(Exception e){ui.post(()->{if(open){if(form.isShowing())form.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);failure.report(e);}});}});
            }));
            form.show();
        }catch(Exception e){failure.report(e);}
    }
    private void inspectCandidate(JSONObject candidate,String pointer,long after,String expectedDigest){
        if(!open)return;if(playing!=null)playing.pause();
        worker.execute(()->{try{
            JSONObject q=pin(candidate,"derivativeTask").put("operation","candidate").put("pointer",pointer).put("after",after).put("limit",16);
            for(String key:new String[]{"task","checkpoint","stage","index"})q.put(key,candidate.get(key));
            JSONObject reply=new JSONObject(file.request(q.toString()));
            JSONObject actual=reply.getJSONObject("selection");
            if(!"asterion.methodology-candidate-inspection/1".equals(reply.optString("protocol"))||!pointer.equals(reply.getString("pointer")))throw new IOException("E_INTEGRITY: exact native candidate page");
            for(String key:new String[]{"namespace","revision","task","checkpoint","stage","index"})if(!String.valueOf(candidate.get(key)).equals(String.valueOf(actual.get(key))))throw new IOException("E_STALE: candidate identity changed");
            String digest=reply.getString("sourceDigest");if(expectedDigest!=null&&!expectedDigest.equals(digest))throw new IOException("E_STALE: retained construction digest changed");
            ui.post(()->{if(!open)return;try{
                LinearLayout content=new LinearLayout(context);content.setOrientation(1);ScrollView scroll=new ScrollView(context);scroll.addView(content);
                TextView caption=new TextView(context);caption.setText((pointer.isEmpty()?"Complete retained native construction":pointer)+"\nIndependent admission pending");content.addView(caption);
                AlertDialog view=new AlertDialog.Builder(context).setTitle("Candidate "+(candidate.getLong("index")+1)).setView(scroll).setNegativeButton("Close",null).create();
                if(!pointer.isEmpty()){int slash=pointer.lastIndexOf('/');String parent=pointer.substring(0,Math.max(0,slash));content.addView(action("Parent",()->{view.dismiss();inspectCandidate(candidate,parent,0,digest);}));}
                if("text".equals(reply.optString("kind"))){TextView text=new TextView(context);text.setText(reply.optString("text"));text.setTextIsSelectable(true);content.addView(text);}
                else{JSONArray rows=reply.optJSONArray("entries");if(rows!=null)for(int i=0;i<rows.length();i++){
                    JSONObject row=rows.getJSONObject(i);String kind=row.getString("kind"),label=row.getString("key"),path=row.getString("pointer");
                    if("object".equals(kind)||"array".equals(kind)||row.optBoolean("truncated"))content.addView(action(label+" · "+kind+(row.has("extent")?" ("+row.optLong("extent")+")":""),()->{view.dismiss();inspectCandidate(candidate,path,0,digest);}));
                    else{TextView text=new TextView(context);text.setText(label+": "+String.valueOf(row.opt("value")));text.setTextIsSelectable(true);content.addView(text);}
                }}
                if(after>0)content.addView(action("First page",()->{view.dismiss();inspectCandidate(candidate,pointer,0,digest);}));
                if(!reply.isNull("after")){long next=reply.getLong("after");if(next<=after)throw new IOException("E_INTEGRITY: candidate page cursor did not advance");content.addView(action("More",()->{view.dismiss();inspectCandidate(candidate,pointer,next,digest);}));}
                view.show();
            }catch(Exception e){failure.report(e);}});
        }catch(Exception e){ui.post(()->{if(open)failure.report(e);});}});
    }
    void close(){
        if(!open)return;
        open=false;
        if(timeline!=null){timeline.close();timeline=null;}
        for(Slot slot:slots){slot.clearObservation();slot.closePixelDialog();slot.pause();slot.clearFrame();}
        if(dialog!=null&&dialog.isShowing())dialog.dismiss();
        dismissed.run();
    }
    // Both representations are sampled on the same elapsed clock, without
    // pretending different-duration results have corresponding phases.
    private void syncPeer(Slot source,Runnable done){
        if(!open||!compareVisible||linked==null||!linked.isChecked()||slots.size()!=2||!source.playable){done.run();return;}
        Slot peer=slots.get(0)==source?slots.get(1):slots.get(0);
        if(peer.presentation==null||!peer.playable||peer.duration<=0||peer==playing||peer.pixelDialog!=null){done.run();return;}
        peer.nextWaveOrigin=null;peer.position=Math.max(0,Math.min(peer.duration-1,source.position));peer.updateClock();
        if(peer.audible){done.run();return;}
        peer.draw(false,done);
    }
    private static String materialFacts(JSONObject surface,long elapsedMillis){
        JSONObject state=surface==null?null:surface.optJSONObject("materialState");
        if(state==null||state.optString("activeLaw").isEmpty())return "";
        StringBuilder text=new StringBuilder("Picked material at ")
            .append(String.format(Locale.ROOT,"%.3f s",elapsedMillis/1000.0))
            .append("\n").append(state.optString("activeLaw").replace('-',' '));
        for(String[] field:new String[][]{{"slot","Material slot"},{"opacityMode","Opacity"},
            {"baseLinearRgba","Linear base RGBA"},{"emissiveLinearRgb","Linear emission RGB"},
            {"roughness","Roughness"},{"metalness","Metalness"},{"dielectricIor","Index of refraction"},
            {"maskCutoff","Mask cutoff"},{"doubleSided","Two-sided surface"}})
            if(!state.isNull(field[0]))text.append("\n").append(field[1]).append(": ").append(state.opt(field[0]));
        for(String[] field:new String[][]{{"baseTexture","Base texture"},{"normalTexture","Normal texture"},
            {"metallicRoughnessTexture","Metallic–roughness texture"},{"occlusionTexture","Occlusion texture"},{"emissiveTexture","Emission texture"}}){
            JSONObject map=state.optJSONObject(field[0]);
            if(map!=null)text.append("\n").append(field[1]).append(": ").append(map.optInt("width"))
                .append(" × ").append(map.optInt("height")).append(" · UV ").append(map.optInt("uvSet"));
        }
        return text.toString();
    }
    private final class Slot{
        static final int W=480,H=320;
        final LinearLayout root=new LinearLayout(context), orbit=new LinearLayout(context), media=new LinearLayout(context);
        final Spinner selection=new Spinner(context), clip=new Spinner(context), modeChoice=new Spinner(context), isolateChoice=new Spinner(context), uvChoice=new Spinner(context), axisChoice=new Spinner(context);
        final SeekBar sectionDepth=new SeekBar(context);
        final LinearLayout sliceControls=new LinearLayout(context);
        final ArrayList<String> modes=new ArrayList<>();
        final ArrayList<JSONObject> components=new ArrayList<>();
        final ArrayList<Integer> uvSets=new ArrayList<>();
        String mode="surface",sectionAxis="y";
        int uvSet=0;
        double sectionPosition=.5;
        JSONArray isolation=new JSONArray();
        boolean configuringMesh=false;
        final ImageView view=new ImageView(context);
        final TextView detail=new TextView(context), clock=new TextView(context), selectedTarget=new TextView(context), pickedMaterial=new TextView(context);
        final SeekBar seek=new SeekBar(context);
        final CheckBox loop=new CheckBox(context);
        final Button play=action("Play",()->toggle());
        final Button pickCoordinates=action("Inspect viewport pixel",()->selectFramePixel());
        final Button read=action("Read actual written work",()->readText());
        final Button consumption=action("Knowledge used for this result",()->inspectConsumption(this.currentHandle,0));
        final Button correct=action("Correct selected image region",()->correctRegion());
        final Button enlarge=action("Enlarge from the retained original",()->enlargeRaster());
        final Button structure=action("Correct native feature",()->correctStructure());
        final Button animationEdit=action("Correct selected frames and region",()->correctAnimation());
        final Button surfaceEdit=action("Correct selected native surface",()->correctSurface());
        final Button componentStudy=action("Component sources and constraints",()->inspectSurfaceComponent());
        final Button spatialEdit=action("Correct selected mechanical intervals",()->correctSpatialAnimation());
        final Button initialReview=action("Inspect observed fields",this::toggleObservation);
        final FrameLayout initialFields=new FrameLayout(context);
        InitialRecognitionObservation.Pin initialPin;
        java.util.concurrent.atomic.AtomicBoolean observationRead;
        final Button recognitionReview=action("Review protected Identification alternatives",()->reviewRecognition());
        JSONObject correction,structural,animationCorrection,surfaceCorrection,spatialCorrection;
        JSONObject audioHandle,phraseRange;
        long mixDuration,waveStart=-1,waveEnd;
        final TextView audioSource=new TextView(context),waveLabel=new TextView(context),binLabel=new TextView(context),binEvidence=new TextView(context);
        final Spinner waveformBin=new Spinner(context);
        int waveformRate;
        String waveformResource;
        AudioTransport.WaveformOrigin nextWaveOrigin;
        final Button seekBin=action("Seek to selected waveform bin",()->seekWaveBin(waveformBin.getSelectedItemPosition()));
        final Button inspectAudio=action("Inspect audio structure",()->audioPage("panels",0));
        final Button mix=action("Listen to complete result",()->restoreMix());
        final Button waveButton=action("Read waveform at current time",()->loadWave());
        final Waveform wave=new Waveform();
        final LinearLayout audioTools=new LinearLayout(context);
        final Runnable next=()->pump();
        double yaw=0,pitch=0,zoom=1,clipStart=0;
        long duration=0,position=0,anchorTime,anchorPosition;
        int generation=0,displayedGeneration=-1,animation=-1;
        AlertDialog pixelDialog;
        boolean mesh,playable,audible,dragging,sectionDragging;
        JSONObject currentHandle,presentation,displayedRequest;
        long displayedTime;
        JSONObject nativeTarget;
        AudioTransport transport;
        Bitmap frame;
        Slot(String title,int index){
            root.setOrientation(1);media.setOrientation(1);
            TextView label=new TextView(context);label.setText(title);root.addView(label);
            ArrayList<String> names=new ArrayList<>();
            for(int i=0;i<objects.size();i++){
                JSONObject object=objects.get(i);
                String identity=object.optString("object");
                if(i==restorationRawIndex)names.add("Exact original · unchanged");
                else if(sameRetainedResult(restorationMembers.get(identity),object))
                    names.add(object.optString("title","Retained restoration · "+identity.substring(Math.max(0,identity.length()-12))));
                else names.add(object.optString("title","Output "+(i+1)));
            }
            selection.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,names));
            selection.setSelection(index);root.addView(selection);
            view.setScaleType(ImageView.ScaleType.FIT_CENTER);view.setContentDescription("Actual retained native object");
            root.addView(view,new LinearLayout.LayoutParams(-1,Math.round(230*context.getResources().getDisplayMetrics().density)));
            pickCoordinates.setVisibility(View.GONE);root.addView(pickCoordinates);
            selectedTarget.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(detail);root.addView(selectedTarget);pickedMaterial.setTextIsSelectable(true);
            pickedMaterial.setVisibility(View.GONE);root.addView(pickedMaterial);read.setVisibility(View.GONE);root.addView(read);
            initialReview.setVisibility(View.GONE);root.addView(initialReview);
            initialFields.setVisibility(View.GONE);root.addView(initialFields);
            consumption.setVisibility(View.GONE);root.addView(consumption);
            correct.setVisibility(View.GONE);correct.setEnabled(false);root.addView(correct);enlarge.setVisibility(View.GONE);root.addView(enlarge);structure.setVisibility(View.GONE);root.addView(structure);animationEdit.setVisibility(View.GONE);root.addView(animationEdit);surfaceEdit.setVisibility(View.GONE);root.addView(surfaceEdit);spatialEdit.setVisibility(View.GONE);root.addView(spatialEdit);recognitionReview.setVisibility(View.GONE);root.addView(recognitionReview);
            componentStudy.setVisibility(View.GONE);root.addView(componentStudy);
            orbit.setOrientation(1);
            LinearLayout rotation=new LinearLayout(context), tilt=new LinearLayout(context), magnify=new LinearLayout(context);
            rotation.addView(action("Rotate left",()->{yaw-=.35;draw();}));rotation.addView(action("Rotate right",()->{yaw+=.35;draw();}));
            tilt.addView(action("Tilt up",()->{pitch=Math.min(1.55,pitch+.22);draw();}));tilt.addView(action("Tilt down",()->{pitch=Math.max(-1.55,pitch-.22);draw();}));
            magnify.addView(action("Zoom +",()->{zoom=Math.min(8,zoom*1.25);draw();}));magnify.addView(action("Zoom −",()->{zoom=Math.max(.1,zoom/1.25);draw();}));
            magnify.addView(action("Reset",()->{yaw=.35;pitch=.15;zoom=1;draw();}));
            orbit.addView(rotation);orbit.addView(tilt);orbit.addView(magnify);
            modeChoice.setContentDescription("Native mesh inspection mode");orbit.addView(modeChoice);
            isolateChoice.setContentDescription("Isolate actual mesh component");orbit.addView(isolateChoice);
            uvChoice.setContentDescription("Authored UV set");orbit.addView(uvChoice);uvChoice.setVisibility(View.GONE);
            sliceControls.setOrientation(1);axisChoice.setContentDescription("Cross-section axis");
            axisChoice.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,Arrays.asList("X","Y","Z")));axisChoice.setSelection(1);
            sectionDepth.setContentDescription(title+" cross-section position");sectionDepth.setFocusable(true);
            sectionDepth.setMax(1000);sectionDepth.setProgress(500);
            sliceControls.addView(axisChoice);sliceControls.addView(sectionDepth);orbit.addView(sliceControls);sliceControls.setVisibility(View.GONE);
            modeChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){
                    if(configuringMesh||index<0||index>=modes.size())return;
                    mode=modes.get(index);updateMeshControls();draw();
                }
                public void onNothingSelected(AdapterView<?> parent){}
            });
            isolateChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){
                    if(configuringMesh||index<0||index>components.size())return;
                    isolation=new JSONArray();if(index>0)isolation.put(components.get(index-1).optJSONObject("id"));draw();
                }
                public void onNothingSelected(AdapterView<?> parent){}
            });
            uvChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){if(!configuringMesh&&index>=0&&index<uvSets.size()){uvSet=uvSets.get(index);draw();}}
                public void onNothingSelected(AdapterView<?> parent){}
            });
            axisChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){if(!configuringMesh&&index>=0&&index<3){sectionAxis=Arrays.asList("x","y","z").get(index);if("cross-section".equals(mode))draw();}}
                public void onNothingSelected(AdapterView<?> parent){}
            });
            sectionDepth.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar bar,int progress,boolean user){
                    if(!user)return;sectionPosition=progress/1000.;
                    // A keyboard or accessibility range action has no touch end.
                    if(!sectionDragging&&"cross-section".equals(mode)){pause();draw();}
                }
                public void onStartTrackingTouch(SeekBar bar){sectionDragging=true;pause();}
                public void onStopTrackingTouch(SeekBar bar){sectionDragging=false;if("cross-section".equals(mode))draw();}
            });
            view.setOnTouchListener((v,event)->{
                if(event.getAction()==android.view.MotionEvent.ACTION_UP){pick(event.getX(),event.getY());return true;}
                return event.getAction()==android.view.MotionEvent.ACTION_DOWN;
            });
            root.addView(orbit);orbit.setVisibility(View.GONE);
            loop.setText("Loop");media.addView(clip);media.addView(play);media.addView(loop);
            seek.setContentDescription(title+" playback position");seek.setFocusable(true);
            seek.setMax(10000);media.addView(seek);media.addView(clock);root.addView(media);media.setVisibility(View.GONE);
            clip.setVisibility(View.GONE);
            audioTools.setOrientation(1);audioTools.addView(audioSource);audioTools.addView(mix);
            audioTools.addView(inspectAudio);audioTools.addView(waveButton);audioTools.addView(waveLabel);
            audioTools.addView(wave,new LinearLayout.LayoutParams(-1,Math.round(140*context.getResources().getDisplayMetrics().density)));
            waveformBin.setId(View.generateViewId());binLabel.setLabelFor(waveformBin.getId());binLabel.setText("Actual PCM sample interval");
            binEvidence.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            audioTools.addView(binLabel);audioTools.addView(waveformBin);audioTools.addView(binEvidence);audioTools.addView(seekBin);
            waveformBin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){describeWaveBin(index);}
                public void onNothingSelected(AdapterView<?> parent){describeWaveBin(-1);}
            });
            resetWave();root.addView(audioTools);audioTools.setVisibility(View.GONE);
            selection.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int position,long id){
                    if(restorationRawIndex>=0&&(
                        !slots.isEmpty()&&slots.get(0)==Slot.this&&position!=restorationAutomaticIndex||
                        slots.size()>1&&slots.get(1)==Slot.this&&position!=restorationPeerAutomaticIndex))
                        restorationManuallySelected=true;
                    load(position);
                }
                public void onNothingSelected(AdapterView<?> parent){}
            });
            seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar bar,int progress,boolean user){
                    if(!user||duration<=0)return;
                    if(!dragging)pauseTimelineSeek();
                    position=Math.min(duration-1,Math.round((double)duration*progress/10000));updateClock();
                    if(!dragging)draw();
                }
                public void onStartTrackingTouch(SeekBar bar){dragging=true;pauseTimelineSeek();}
                public void onStopTrackingTouch(SeekBar bar){dragging=false;updateClock();draw();}
            });
            loop.setOnCheckedChangeListener((b,checked)->{if(playing==this){pause();toggle();}});
            clip.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int index,long id){
                    JSONArray clips=presentation==null?null:presentation.optJSONArray("clips");
                    if(clips==null||index==animation)return;
                    JSONObject chosen=clips.optJSONObject(index);if(chosen==null)return;
                    pause();animation=index;clipStart=chosen.optDouble("start",0);
                    duration=(long)Math.ceil((chosen.optDouble("end",clipStart)-clipStart)*1000);
                    position=0;updateClock();draw();
                }
                public void onNothingSelected(AdapterView<?> parent){}
            });
        }
        void configureMesh(JSONObject info){
            configuringMesh=true;
            try{
                modes.clear();components.clear();uvSets.clear();isolation=new JSONArray();mode="surface";sectionAxis="y";sectionPosition=.5;uvSet=0;
                ArrayList<String> labels=new ArrayList<>(),componentLabels=new ArrayList<>(),uvLabels=new ArrayList<>();
                componentLabels.add("Complete asset");
                JSONArray declared=info.optJSONArray("viewerModes");
                if(declared!=null)for(int i=0;i<declared.length();i++){
                    String value=declared.optString(i);
                    if(!Arrays.asList("surface","material","topology","uv","cross-section").contains(value)||modes.contains(value))continue;
                    modes.add(value);labels.add("surface".equals(value)?"Lit surface":"material".equals(value)?"Inspect surface materials":"topology".equals(value)?"Triangle topology":"uv".equals(value)?"Texture coordinates":"Cross-section");
                }
                JSONArray parts=info.optJSONArray("components");TreeSet<Integer> sets=new TreeSet<>();
                if(parts!=null)for(int i=0;i<parts.length();i++){
                    JSONObject part=parts.optJSONObject(i);if(part==null||part.optJSONObject("id")==null)continue;
                    components.add(part);componentLabels.add(part.optString("label","Component")+" · "+part.optInt("node")+" / "+part.optInt("primitive"));
                    JSONArray authored=part.optJSONArray("uvSets");if(authored!=null)for(int k=0;k<authored.length();k++)if(authored.optInt(k,-1)>=0)sets.add(authored.optInt(k));
                }
                uvSets.addAll(sets);for(int value:uvSets)uvLabels.add("UV "+value);if(!uvSets.isEmpty())uvSet=uvSets.get(0);
                if(!modes.isEmpty())mode=modes.contains("surface")?"surface":modes.get(0);
                modeChoice.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));if(!modes.isEmpty())modeChoice.setSelection(modes.indexOf(mode));
                isolateChoice.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,componentLabels));isolateChoice.setSelection(0);
                uvChoice.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,uvLabels));axisChoice.setSelection(1);sectionDepth.setProgress(500);
                updateMeshControls();
            }finally{configuringMesh=false;}
        }
        void updateMeshControls(){
            sliceControls.setVisibility("cross-section".equals(mode)?View.VISIBLE:View.GONE);
            uvChoice.setVisibility("uv".equals(mode)&&!uvSets.isEmpty()?View.VISIBLE:View.GONE);
        }
        void closePixelDialog(){
            AlertDialog form=pixelDialog;pixelDialog=null;
            if(form!=null)form.dismiss();
        }
        void clearFrame(){view.setImageDrawable(null);displayedRequest=null;displayedGeneration=-1;if(frame!=null){frame.recycle();frame=null;}}
        void pause(){
            ui.removeCallbacks(next);
            if(playing==this){playing=null;play.setText("Play");generation++;}
            AudioTransport old=transport;transport=null;if(old!=null)worker.execute(old::close);
        }
        void pauseTimelineSeek(){
            pause();phraseRange=null;nextWaveOrigin=null;if(presentation!=null)generation++;
            // Scrubbing either side owns the next linked elapsed time. Stop an
            // existing peer clock so it cannot overwrite the user's new frame.
            if(compareVisible&&linked!=null&&linked.isChecked()&&slots.size()==2){
                Slot peer=slots.get(0)==this?slots.get(1):slots.get(0);
                if(peer.playable&&peer.presentation!=null){peer.pause();peer.generation++;}
            }
        }
        void updateClock(){
            if(!dragging)seek.setProgress(duration==0?0:(int)Math.min(10000,Math.round((double)position*10000/duration)));
            clock.setText(String.format(Locale.ROOT,"%.2f / %.2f s",position/1000.,duration/1000.));wave.invalidate();
        }
        void clearObservation(){
            if(observationRead!=null)observationRead.set(false);
            observationRead=null;
            initialFields.removeAllViews();initialFields.setVisibility(View.GONE);
            initialReview.setEnabled(true);initialReview.setText("Inspect observed fields");
        }

        private boolean selectedObservation(InitialRecognitionObservation.Pin pin,JSONObject handle,int version){
            int index=selection.getSelectedItemPosition();
            return open&&generation==version&&pin!=null&&pin==initialPin&&handle==currentHandle&&
                index>=0&&index<objects.size()&&objects.get(index)==handle&&exactResult(handle)==currentOutput&&
                pin.current(currentOutput,handle,presentation);
        }

        private void toggleObservation(){
            if(observationRead!=null){clearObservation();return;}
            final InitialRecognitionObservation.Pin pin=initialPin;
            final JSONObject handle=currentHandle;
            final int version=generation;
            if(!selectedObservation(pin,handle,version))return;
            final java.util.concurrent.atomic.AtomicBoolean ticket=new java.util.concurrent.atomic.AtomicBoolean(true);
            observationRead=ticket;initialReview.setEnabled(false);initialReview.setText("Checking retained output…");
            worker.execute(()->{try{
                InitialRecognitionObservation data=pin.load(request->{
                    if(!ticket.get())throw new IOException("Observation closed");
                    return file.request(request);
                });
                ui.post(()->{
                    if(observationRead!=ticket)return;
                    if(!selectedObservation(pin,handle,version)){clearObservation();return;}
                    initialFields.addView(new InitialRecognitionPanel(context,data));
                    initialFields.setVisibility(View.VISIBLE);
                    initialReview.setText("Hide observed fields");initialReview.setEnabled(true);
                });
            }catch(Exception error){ui.post(()->{
                if(observationRead!=ticket)return;
                clearObservation();
                if(selectedObservation(pin,handle,version))
                    detail.setText("Cannot verify this retained observation. No identity assigned.");
            });}});
        }

        void load(int i){
            if(!open||i<0||i>=objects.size())return;
            if(timeline!=null){timeline.close();timeline=null;}
            clearObservation();initialPin=null;initialReview.setVisibility(View.GONE);
            closePixelDialog();pause();clearFrame();presentation=null;currentHandle=objects.get(i);duration=0;position=0;read.setVisibility(View.GONE);consumption.setVisibility(View.GONE);
            refreshNativeFrames();
            pickCoordinates.setVisibility(View.GONE);
            yaw=.35;pitch=.15;zoom=1;animation=-1;nativeTarget=null;selectedTarget.setText("");pickedMaterial.setVisibility(View.GONE);orbit.setVisibility(View.GONE);media.setVisibility(View.GONE);
            enlarge.setVisibility(View.GONE);
            componentStudy.setVisibility(View.GONE);
            correction=null;structural=null;animationCorrection=null;surfaceCorrection=null;spatialCorrection=null;spatialEdit.setVisibility(View.GONE);recognitionReview.setVisibility(View.GONE);surfaceEdit.setVisibility(View.GONE);animationEdit.setVisibility(View.GONE);structure.setVisibility(View.GONE);correct.setVisibility(View.GONE);correct.setEnabled(false);
            audioHandle=null;nextWaveOrigin=null;phraseRange=null;audioTools.setVisibility(View.GONE);view.setVisibility(View.VISIBLE);resetWave();
            final JSONObject handle=currentHandle;final int g=++generation;detail.setText("Opening retained object…");
            final JSONObject result=exactResult(handle);
            final boolean initial=result==currentOutput&&InitialRecognitionObservation.candidate(result)&&
                result.optJSONArray("outputs")!=null&&result.optJSONArray("outputs").opt(0)==handle;
            worker.execute(()->{try{
                JSONObject info=new JSONObject(file.request(pin(handle,"resultPresentation").put("object",handle.getString("object")).toString()));
                if(!handle.getString("object").equals(info.getString("object"))||!handle.getString("namespace").equals(info.getString("namespace"))||!handle.getString("revision").equals(info.getString("revision")))throw new IOException("E_INTEGRITY: presentation identity changed");
                if(initial){
                    // An unaccepted foreground observation is not a calibrated
                    // alternative or a live correction. Do not prepare either.
                    InitialRecognitionObservation.Pin candidate=new InitialRecognitionObservation.Pin(result,handle,info);
                    ui.post(()->{
                        if(!open||g!=generation||currentHandle!=handle||!candidate.current(exactResult(handle),handle,info))return;
                        initialPin=candidate;presentation=info;mesh=false;playable=false;audible=false;
                        view.setVisibility(View.GONE);clip.setVisibility(View.GONE);
                        detail.setText("Initial observation · Read only\nNo identity or confidence score assigned.");
                        consumption.setVisibility(View.VISIBLE);initialReview.setVisibility(View.VISIBLE);
                        refreshNativeFrames();updateClock();
                    });
                    return;
                }
                JSONObject prepared=null;String correctionError=null;
                if(info.optBoolean("image")&&!handle.optBoolean("hostView")&&!handle.optBoolean("outputView")){
                    try{prepared=new JSONObject(file.request(pin(handle,"nativeResultCorrection").put("operation","prepare").put("object",handle.getString("object")).toString()));}
                    catch(Exception unavailable){correctionError=unavailable.getMessage();}
                }
                JSONObject structuralOffer=null;
                if(!handle.optBoolean("outputView")&&!handle.optBoolean("hostView")&&!info.optBoolean("playable")&&!info.optBoolean("mesh")){
                    try{structuralOffer=new JSONObject(file.request(pin(handle,"nativeStructuralCorrection").put("operation","prepare").put("object",handle.getString("object")).toString()));}
                    catch(Exception unavailable){if(correctionError==null)correctionError=unavailable.getMessage();}
                }
                JSONObject animationOffer=null,nativeSequence=info.optJSONObject("retainedAnimation");
                if(!handle.optBoolean("outputView")&&!handle.optBoolean("hostView")&&!info.optBoolean("mesh")&&
                    (nativeSequence!=null?!nativeSequence.optBoolean("spatial"):"animation".equals(info.optString("medium"))||info.optBoolean("image"))){
                    try{JSONObject q=pin(handle,"nativeRetainedAnimationCorrection").put("operation","prepare").put("object",handle.getString("object"));
                        JSONObject sourceTask=exactCheckpoint(handle);if(sourceTask!=null)q.put("sourceTask",sourceTask);
                        animationOffer=new JSONObject(file.request(q.toString()));}
                    catch(Exception unavailable){if(correctionError==null)correctionError=unavailable.getMessage();}
                }
                JSONObject spatialOffer=null;
                if(!handle.optBoolean("outputView")&&!handle.optBoolean("hostView")&&
                   (nativeSequence!=null?nativeSequence.optBoolean("spatial"):"animation".equals(info.optString("medium")))){
                    try{
                        JSONObject q=pin(handle,"nativeRetainedSpatialAnimationCorrection").put("operation","prepare").put("object",handle.getString("object"));
                        JSONObject sourceTask=exactCheckpoint(handle);if(sourceTask!=null)q.put("sourceTask",sourceTask);
                        spatialOffer=new JSONObject(file.request(q.toString()));
                    }catch(Exception unavailable){if(correctionError==null)correctionError=unavailable.getMessage();}
                }
                JSONObject surfaceOffer=null;
                if(info.optBoolean("mesh")&&!handle.optBoolean("outputView")&&!handle.optBoolean("hostView")){
                    try{surfaceOffer=new JSONObject(file.request(pin(handle,"nativeRetainedSurfaceCorrection").put("operation","prepare").put("object",handle.getString("object")).toString()));}
                    catch(Exception unavailable){if(correctionError==null)correctionError=unavailable.getMessage();}
                }
                final JSONObject available=prepared,structuralAvailable=structuralOffer,animationAvailable=animationOffer,surfaceAvailable=surfaceOffer,spatialAvailable=spatialOffer;final String unavailableCorrection=correctionError;
                ui.post(()->{if(!open||g!=generation)return;
                    correction=available;correct.setVisibility(available!=null&&available.optBoolean("available")?View.VISIBLE:View.GONE);
                    if(!enlargements().isEmpty())enlarge.setVisibility(View.VISIBLE);
                    structural=structuralAvailable;structure.setVisibility(structural!=null&&structural.optBoolean("available")?View.VISIBLE:View.GONE);
                    animationCorrection=animationAvailable;animationEdit.setVisibility(animationAvailable!=null&&animationAvailable.optBoolean("available")?View.VISIBLE:View.GONE);
                    surfaceCorrection=surfaceAvailable;surfaceEdit.setVisibility(surfaceAvailable!=null&&surfaceAvailable.optBoolean("available")?View.VISIBLE:View.GONE);
                    JSONArray parts=surfaceAvailable==null?null:surfaceAvailable.optJSONArray("regions");
                    componentStudy.setVisibility(parts!=null&&parts.length()>0?View.VISIBLE:View.GONE);
                    spatialCorrection=spatialAvailable;spatialEdit.setVisibility(spatialAvailable!=null&&spatialAvailable.optBoolean("available")?View.VISIBLE:View.GONE);
                    recognitionReview.setVisibility(!handle.optBoolean("hostView")&&!handle.optBoolean("outputView")&&("identification".equals(info.optString("medium"))||currentOutput.optJSONObject("reinspection")!=null)?View.VISIBLE:View.GONE);
                    presentation=info;mesh=info.optBoolean("mesh");playable=info.optBoolean("playable");audible="audio".equals(info.optString("medium"));
                    refreshNativeFrames();
                    duration=info.optLong("durationMs",0);animation=info.optInt("animation",-1);clipStart=info.optDouble("startSeconds",0);
                    detail.setText(info.optString("title","Retained result")+" · "+info.optString("medium","native")+(unavailableCorrection==null?"":"\nCorrection unavailable: "+unavailableCorrection));
                    if(audible){audioHandle=handle;mixDuration=duration;audioSource.setText("Complete retained audio");mix.setEnabled(false);audioTools.setVisibility(View.VISIBLE);view.setVisibility(View.GONE);}
                    if(mesh)configureMesh(info);orbit.setVisibility(mesh?View.VISIBLE:View.GONE);media.setVisibility(playable&&duration>0?View.VISIBLE:View.GONE);
                    read.setVisibility(info.optBoolean("text")?View.VISIBLE:View.GONE);consumption.setVisibility(View.VISIBLE);
                    JSONArray clips=info.optJSONArray("clips");
                    if(clips!=null&&clips.length()>1){ArrayList<String> labels=new ArrayList<>();for(int k=0;k<clips.length();k++){JSONObject c=clips.optJSONObject(k);labels.add(c==null?"Clip "+(k+1):c.optString("name","Clip "+(k+1)));}
                        clip.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));clip.setSelection(Math.max(0,animation));clip.setVisibility(View.VISIBLE);
                    }else clip.setVisibility(View.GONE);
                    updateClock();draw();
                });
            }catch(Exception error){ui.post(()->{if(open&&g==generation)detail.setText(String.valueOf(error.getMessage()));});}});
        }
        void inspectConsumption(JSONObject handle,long after){
            if(!open||handle==null||currentHandle!=handle)return;
            pause();consumption.setEnabled(false);
            worker.execute(()->{try{
                JSONObject q=pin(handle,"resultConsumption").put("object",handle.getString("object")).put("after",after).put("limit",12);
                JSONObject reply=new JSONObject(file.request(q.toString()));
                if(!"asterion.result-consumption/1".equals(reply.getString("protocol")))
                    throw new IOException("Unexpected source-use response.");
                for(String field:new String[]{"namespace","revision","object"})
                    if(!handle.getString(field).equals(reply.getString(field)))throw new IOException("Source-use page changed retained result.");
                JSONArray rows=reply.getJSONArray("recordedUses");
                long next=reply.isNull("after")?-1:reply.getLong("after");
                if(rows.length()>12||next>=0&&(next<=after||next!=after+rows.length()))
                    throw new IOException("Invalid source-use pagination.");
                ui.post(()->{consumption.setEnabled(true);if(!open||currentHandle!=handle)return;
                    LinearLayout page=new LinearLayout(context);page.setOrientation(1);ScrollView scroll=new ScrollView(context);scroll.addView(page);
                    AlertDialog inspection=new AlertDialog.Builder(context).setTitle("Knowledge used for this result").setView(scroll).setNegativeButton("Close",null).create();
                    TextView intro=new TextView(context);intro.setText("Actual recorded cross-file use, not a feature-by-feature attribution.");page.addView(intro);
                    if(rows.length()==0){TextView empty=new TextView(context);empty.setText("No cross-file use was recorded for this result.");page.addView(empty);}
                    for(int i=0;i<rows.length();i++){
                        JSONObject row=rows.optJSONObject(i);if(row==null){failure.report(new IOException("Invalid source-use row."));return;}
                        String text=("invoke".equals(row.optString("access"))?"Invoked":"Read");
                        if(!row.isNull("operation"))text+=": "+row.optString("operation");
                        text+="\n"+row.optString("namespace")+" · "+row.optString("revision");
                        if(!row.isNull("object"))text+="\n"+row.optString("object");
                        if(!row.isNull("selector"))text+="\nSelected path: "+row.optString("selector");
                        TextView line=new TextView(context);line.setText(text);line.setTextIsSelectable(true);page.addView(line);
                    }
                    if(after>0)page.addView(action("First sources",()->{inspection.dismiss();inspectConsumption(handle,0);}));
                    if(next>=0)page.addView(action("Next sources",()->{inspection.dismiss();inspectConsumption(handle,next);}));
                    inspection.show();
                });
            }catch(Exception e){ui.post(()->{consumption.setEnabled(true);if(open&&currentHandle==handle)failure.report(e);});}});
        }
        void toggle(){
            if(!open||!playable||duration<=0)return;
            if(playing==this){pause();return;}
            if(playing!=null)playing.pause();
            if(position>=duration-1&&nextWaveOrigin==null)position=0;
            playing=this;play.setText("Pause");anchorTime=SystemClock.elapsedRealtime();anchorPosition=position;
            if(audible){transport=new AudioTransport(file,audioHandle==null?currentHandle:audioHandle,nextWaveOrigin);nextWaveOrigin=null;}
            pump();
        }
        void pump(){
            if(!open||playing!=this)return;
            if(!audible){
                long elapsed=anchorPosition+Math.max(0,SystemClock.elapsedRealtime()-anchorTime);
                boolean end=!loop.isChecked()&&elapsed>=duration;
                position=loop.isChecked()?elapsed%duration:Math.min(duration-1,elapsed);
                updateClock();if(end)pause();draw();return;
            }
            final int g=generation;final AudioTransport audio=transport;final long at=position;final JSONObject range=phraseRange;final boolean repeat=loop.isChecked()||range!=null;
            worker.execute(()->{try{
                int tick=audio.advance((int)Math.min(Integer.MAX_VALUE,at/50),true,repeat,at,range);
                boolean finished=audio.finished();JSONObject witness=audio.waveformPlaybackObservation();
                ui.post(()->{if(!open||playing!=this||g!=generation)return;
                    if(witness!=null)observeRetainedAudio.accept(witness);
                    position=finished?duration-1:Math.min(duration-1,Math.max(0,(long)tick*50));updateClock();
                    if(finished){pause();syncPeer(this,()->{});return;}
                    syncPeer(this,()->{if(open&&playing==this&&g==generation)ui.postDelayed(next,30);});
                });
            }catch(Exception error){ui.post(()->{if(open&&playing==this&&g==generation){pause();failure.report(error);}});}});
        }
        void waveControls(boolean available){
            int visibility=available?View.VISIBLE:View.GONE;
            binLabel.setVisibility(visibility);waveformBin.setVisibility(visibility);binEvidence.setVisibility(visibility);seekBin.setVisibility(visibility);
        }
        void resetWave(){
            wave.ticket++;waveButton.setEnabled(true);waveStart=-1;waveEnd=0;waveformRate=0;waveformResource=null;wave.rows.clear();
            waveformBin.setAdapter(null);binEvidence.setText("");waveControls(false);
            waveLabel.setText("Read a waveform window to inspect actual retained samples.");wave.invalidate();
        }
        void describeWaveBin(int index){
            if(waveformRate<=0||index<0||index>=wave.rows.size()){binEvidence.setText("");seekBin.setEnabled(false);return;}
            JSONObject bin=wave.rows.get(index);JSONArray channels=bin.optJSONArray("channels");
            StringBuilder report=new StringBuilder("Samples ").append(bin.optLong("startFrame")).append(" to ")
                .append(bin.optLong("endFrame")).append(" (end not included), ").append(waveformRate).append(" Hz");
            for(int i=0;i<channels.length();i++){
                JSONObject c=channels.optJSONObject(i);
                report.append(String.format(Locale.ROOT,"\nChannel %d: minimum %.6g, maximum %.6g, RMS %.6g",
                    i+1,c.optDouble("min"),c.optDouble("max"),c.optDouble("rms")));
            }
            binEvidence.setText(report.toString());seekBin.setEnabled(true);
        }
        void seekWaveBin(int index){
            if(!open||!audible||audioHandle==null||duration<=0||waveformRate<=0||index<0||index>=wave.rows.size())return;
            try{
                AudioTransport.WaveformOrigin selected=new AudioTransport.WaveformOrigin(audioHandle,waveformResource,wave.rows.get(index),waveformRate);
                pauseTimelineSeek();nextWaveOrigin=selected;position=Math.max(0,Math.min(duration-1,selected.first*1000/waveformRate));
                updateClock();draw();
            }catch(Exception error){failure.report(error);}
        }
        void restoreMix(){
            if(!audible||currentHandle==null)return;pause();
            audioHandle=currentHandle;duration=mixDuration;position=0;phraseRange=null;nextWaveOrigin=null;mix.setEnabled(false);
            audioSource.setText("Complete retained audio");resetWave();updateClock();
        }
        void loadWave(){
            if(!open||!audible||audioHandle==null||duration<=0)return;
            final JSONObject handle=audioHandle;final long sourceDuration=duration,start=(position/2000)*2000,end=Math.min(duration,start+2000);
            if(end<=start)return;resetWave();waveButton.setEnabled(false);waveLabel.setText("Reading exact PCM sample extrema…");
            final ArrayList<JSONObject> rows=new ArrayList<>();final long token=++wave.ticket;
            worker.execute(()->{try{
                long cursor=0,total=-1,from=-1,to=-1,nextFrame=-1;int rate=0,channels=0;String resource=null;
                do{
                    JSONObject q=pin(handle,"mediaWaveform").put("object",handle.getString("object"))
                        .put("startSeconds",start/1000.).put("bins",192).put("startBin",cursor);
                    // At the last window the native reader supplies the exact final sample, including submillisecond tails.
                    if(end<sourceDuration)q.put("endSeconds",end/1000.);
                    JSONObject page=new JSONObject(file.request(q.toString()));
                    if(!handle.getString("object").equals(page.getString("object"))||!handle.getString("revision").equals(page.getString("revision"))||
                        page.getLong("durationMs")!=sourceDuration)throw new IOException("E_INTEGRITY: waveform source or duration changed");
                    long bins=page.getLong("totalBins");int sampleRate=page.getInt("sampleRate"),channelCount=page.getInt("channels");
                    JSONArray points=page.getJSONArray("bins");JSONObject range=page.getJSONObject("range");
                    long first=range.getLong("startFrame"),last=range.getLong("endFrame");String source=page.getString("resource");
                    if(bins<1||bins>192||sampleRate<8000||sampleRate>384000||channelCount<1||channelCount>8||source.isEmpty()||
                        first!=start/1000*sampleRate||last<=first||last>0xffff_ffffL||
                        (end==sourceDuration?last*1000/sampleRate!=sourceDuration:last!=end/1000*sampleRate)||
                        points.length()==0||points.length()>bins-cursor)
                        throw new IOException("E_INTEGRITY: invalid waveform sample extent");
                    if(total<0){total=bins;rate=sampleRate;channels=channelCount;from=first;to=last;nextFrame=first;resource=source;}
                    else if(total!=bins||rate!=sampleRate||channels!=channelCount||from!=first||to!=last||!resource.equals(source))
                        throw new IOException("E_INTEGRITY: paged waveform representation changed");
                    for(int k=0;k<points.length();k++){
                        JSONObject bin=points.getJSONObject(k);JSONArray measures=bin.getJSONArray("channels");
                        long a=bin.getLong("startFrame"),z=bin.getLong("endFrame");
                        if(bin.getLong("index")!=rows.size()||a!=nextFrame||z<=a||z>to||measures.length()!=channels)
                            throw new IOException("E_INTEGRITY: waveform sample intervals are discontinuous");
                        for(int c=0;c<channels;c++){
                            JSONObject value=measures.getJSONObject(c);double lo=value.getDouble("min"),hi=value.getDouble("max"),rms=value.getDouble("rms");
                            if(!Double.isFinite(lo)||!Double.isFinite(hi)||!Double.isFinite(rms)||lo>hi||rms<0)
                                throw new IOException("E_INTEGRITY: invalid actual PCM statistics");
                        }
                        rows.add(bin);nextFrame=z;
                    }
                    if(page.isNull("nextBin"))break;
                    long next=page.getLong("nextBin");if(next<=cursor||next!=rows.size()||next>=total)throw new IOException("E_INTEGRITY: waveform page cursor");cursor=next;
                }while(rows.size()<192);
                if(rows.size()!=total||nextFrame!=to)throw new IOException("E_INTEGRITY: incomplete waveform window");
                final int confirmedRate=rate;final long first=from,last=to;final String confirmedResource=resource;
                ui.post(()->{if(open&&wave.ticket==token&&audioHandle==handle){
                    wave.rows.addAll(rows);waveformRate=confirmedRate;waveformResource=confirmedResource;waveStart=first*1000/confirmedRate;waveEnd=(last*1000+confirmedRate-1)/confirmedRate;
                    waveLabel.setText(String.format(Locale.ROOT,"Actual PCM extrema · %.2f–%.2f s",first/(double)confirmedRate,last/(double)confirmedRate));
                    ArrayList<String> labels=new ArrayList<>();int active=0;
                    for(int i=0;i<rows.size();i++){
                        JSONObject bin=rows.get(i);long a=bin.optLong("startFrame"),z=bin.optLong("endFrame");
                        labels.add(String.format(Locale.ROOT,"%.3f–%.3f s · bin %d",a/(double)confirmedRate,z/(double)confirmedRate,i+1));
                        if(position*confirmedRate>=a*1000&&position*confirmedRate<z*1000)active=i;
                    }
                    waveformBin.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));
                    waveformBin.setSelection(active);describeWaveBin(active);waveControls(true);wave.invalidate();waveButton.setEnabled(true);
                }});
            }catch(Exception e){ui.post(()->{if(open&&wave.ticket==token&&audioHandle==handle){waveButton.setEnabled(true);waveLabel.setText("Waveform unavailable: "+e.getMessage());}});}});
        }
        final class Waveform extends View{
            final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final ArrayList<JSONObject> rows=new ArrayList<>();long ticket;
            Waveform(){super(context);setContentDescription("Actual multichannel PCM waveform. Select a bin below for its sample values.");}
            @Override protected void onDraw(Canvas canvas){
                super.onDraw(canvas);if(rows.isEmpty()||waveEnd<=waveStart)return;
                JSONArray first=rows.get(0).optJSONArray("channels");if(first==null||first.length()==0)return;
                float h=(float)getHeight()/first.length();canvas.drawColor(Color.rgb(20,30,36));paint.setColor(Color.rgb(138,190,195));paint.setStrokeWidth(1);
                for(int i=0;i<rows.size();i++){JSONArray channels=rows.get(i).optJSONArray("channels");if(channels==null||channels.length()!=first.length())continue;
                    float x=(i+.5f)*getWidth()/rows.size();for(int k=0;k<channels.length();k++){JSONObject v=channels.optJSONObject(k);if(v==null)continue;double a=v.optDouble("min"),b=v.optDouble("max");if(!Double.isFinite(a)||!Double.isFinite(b))continue;
                        float middle=(k+.5f)*h;canvas.drawLine(x,middle-(float)Math.max(-1,Math.min(1,b))*h*.45f,x,middle-(float)Math.max(-1,Math.min(1,a))*h*.45f,paint);}}
                if(position>=waveStart&&position<=waveEnd){paint.setColor(Color.WHITE);float x=(float)(position-waveStart)*getWidth()/(waveEnd-waveStart);canvas.drawLine(x,0,x,getHeight(),paint);}
            }
            @Override public boolean onTouchEvent(android.view.MotionEvent e){
                if(rows.isEmpty()||waveEnd<=waveStart||getWidth()<=0)return false;
                if(e.getAction()==android.view.MotionEvent.ACTION_UP){
                    int index=Math.max(0,Math.min(rows.size()-1,(int)(rows.size()*e.getX()/getWidth())));
                    waveformBin.setSelection(index);seekWaveBin(index);performClick();
                }
                return true;
            }
            @Override public boolean performClick(){super.performClick();return true;}
        }
        void audioPage(String panel,int index){
            if(!open||!audible||currentHandle==null)return;
            pause();final JSONObject handle=currentHandle;final int g=++generation;
            worker.execute(()->{try{
                JSONObject q=pin(handle,"viewScore").put("object",handle.getString("object")).put("operation","inspect").put("panel",panel).put("index",index);
                JSONObject page=new JSONObject(file.request(q.toString()));
                if(!handle.getString("object").equals(page.getString("object"))||!handle.getString("revision").equals(page.getString("revision")))throw new IOException("E_INTEGRITY: musical inspection identity changed");
                ui.post(()->{if(open&&g==generation)showAudioPage(panel,index,page);});
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void showAudioPage(String panel,int index,JSONObject page){
            LinearLayout content=new LinearLayout(context);content.setOrientation(1);ScrollView scroll=new ScrollView(context);scroll.addView(content);
            AlertDialog menu=new AlertDialog.Builder(context).setTitle("Retained audio · "+panel).setView(scroll).setNegativeButton("Close",null).create();
            JSONArray rows=page.optJSONArray("panels");
            if(rows!=null){for(int k=0;k<rows.length();k++){JSONObject entry=rows.optJSONObject(k);if(entry!=null)content.addView(action(entry.optString("label"),()->{menu.dismiss();audioPage(entry.optString("id"),0);}));}}
            else{JSONArray entries=page.optJSONArray("rows");if(entries!=null)for(int k=0;k<entries.length();k++){
                JSONObject row=entries.optJSONObject(k);if(row==null)continue;String caption=row.optString("label");
                if("components".equals(panel)){content.addView(action("Listen: "+caption,()->{menu.dismiss();selectComponent(row);}));if(!currentHandle.optBoolean("outputView")&&!currentHandle.optBoolean("hostView")){content.addView(action("Adjust this component",()->{menu.dismiss();prepareAudioCorrection(row.optString("object"),null);}));
                    content.addView(action("Correct a selected sample region",()->{menu.dismiss();prepareAudioCorrection(row.optString("object"),null,null,true);}));}continue;}
                boolean mapped="seconds".equals(row.optString("clock"));TextView title=new TextView(context);
                title.setText(caption+String.format(Locale.ROOT," · %.3f–%.3f %s",row.optDouble("start"),row.optDouble("end"),mapped?"s":"native ticks"));content.addView(title);
                JSONObject nativeValue=row.optJSONObject("native");if(nativeValue!=null){TextView facts=new TextView(context);StringBuilder summary=new StringBuilder();for(String key:new String[]{"pitch","frequency_hz","language","stress","boundary","motif","literalSpan","voicing"})if(nativeValue.has(key))summary.append(key).append(": ").append(nativeValue.opt(key)).append("  ");facts.setText(summary);content.addView(facts);}
                if("voiceUnits".equals(panel)&&!currentHandle.optBoolean("outputView")&&!currentHandle.optBoolean("hostView"))content.addView(action("Correct selected voiced interval",()->{menu.dismiss();prepareAudioCorrection(currentHandle.optString("object"),row.optLong("index"));}));
                if("voiceUnits".equals(panel)&&!currentHandle.optBoolean("outputView")&&!currentHandle.optBoolean("hostView"))
                    content.addView(action("Correct pronunciation using another retained take",()->{menu.dismiss();prepareAudioCorrection(currentHandle.optString("object"),row.optLong("index"),null,true);}));
                if("score".equals(panel)&&!currentHandle.optBoolean("outputView")&&!currentHandle.optBoolean("hostView")&&nativeValue!=null&&nativeValue.has("id"))
                    content.addView(action("Correct selected score event",()->{menu.dismiss();prepareAudioCorrection(currentHandle.optString("object"),null,row.optLong("index"));}));
                if(mapped){content.addView(action("Seek to this interval",()->{menu.dismiss();restoreMix();position=Math.max(0,Math.min(duration-1,(long)(row.optDouble("start")*1000)));updateClock();}));
                    if(!"score".equals(panel))content.addView(action("Loop exact interval",()->{menu.dismiss();loopInterval(panel,row.optInt("index"));}));}
                else{TextView note=new TextView(context);note.setText("No audio clock correspondence is recorded.");content.addView(note);}
            }
            if(index>0)content.addView(action("Previous page",()->{menu.dismiss();audioPage(panel,Math.max(0,index-16));}));
            if(!page.isNull("next"))content.addView(action("Next page",()->{menu.dismiss();audioPage(panel,page.optInt("next"));}));
            content.addView(action("All inspection panels",()->{menu.dismiss();audioPage("panels",0);}));
            }
            if(content.getChildCount()==0){TextView note=new TextView(context);note.setText("No applicable retained score, phoneme alignment or independent component.");content.addView(note);}
            menu.show();
        }
        void prepareAudioCorrection(String object,Long unit){prepareAudioCorrection(object,unit,null);}
        void prepareAudioCorrection(String object,Long unit,Long event){prepareAudioCorrection(object,unit,event,false);}
        void prepareAudioCorrection(String object,Long unit,Long event,boolean revisionMode){
            if(!open||currentHandle==null)return;pause();final JSONObject handle=currentHandle;final int g=++generation;
            worker.execute(()->{try{
                JSONObject q=pin(handle,"nativeAudioCorrection").put("object",object).put("operation","prepare");if(unit!=null)q.put("unit",unit);if(event!=null)q.put("event",event);if(revisionMode)q.put("revisionMode",true);
                JSONObject reply=new JSONObject(file.request(q.toString()));JSONArray choices=reply.getJSONArray("choices");
                ui.post(()->{if(!open||g!=generation)return;try{
                    if(choices.length()==0){failure.report(new IOException(reply.optString("reason","No applicable correction is enrolled for this exact retained selection.")));return;}
                    String[] names=new String[choices.length()];for(int i=0;i<names.length;i++)names[i]=choices.getJSONObject(i).optString("title","Native audio correction");
                    new AlertDialog.Builder(context).setTitle("Actual selected audio correction").setItems(names,(d,index)->{JSONObject prompt=choices.optJSONObject(index);if(prompt!=null){close();openAudioForm.accept(prompt);}}).setNegativeButton("Close",null).show();
                }catch(Exception e){failure.report(e);}});
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void selectComponent(JSONObject row){
            pause();final JSONObject original=currentHandle;final int g=++generation;final long previous=position;
            worker.execute(()->{try{
                JSONObject handle=new JSONObject(original.toString()).put("object",row.getString("object"));
                JSONObject info=new JSONObject(file.request(pin(handle,"resultPresentation").put("object",handle.getString("object")).toString()));
                if(!handle.getString("object").equals(info.getString("object"))||!handle.getString("revision").equals(info.getString("revision"))||!"audio".equals(info.optString("medium"))||!info.optBoolean("playable"))throw new IOException("E_INTEGRITY: independent playable component is unavailable");
                long length=info.getLong("durationMs");if(length<=0)throw new IOException("E_RANGE: component duration");
                ui.post(()->{if(open&&g==generation){audioHandle=handle;duration=length;position=row.optBoolean("sameTimeOrigin")?Math.min(previous,length-1):0;phraseRange=null;nextWaveOrigin=null;mix.setEnabled(true);audioSource.setText(row.optString("label")+" · independent retained component");resetWave();updateClock();toggle();}});
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void loopInterval(String panel,int index){
            restoreMix();final JSONObject handle=currentHandle;final int g=++generation;
            worker.execute(()->{try{
                JSONObject range=new JSONObject(file.request(pin(handle,"viewScore").put("object",handle.getString("object")).put("operation","inspectionRange").put("panel",panel).put("index",index).toString()));
                if(!handle.getString("object").equals(range.getString("object"))||!handle.getString("revision").equals(range.getString("revision")))throw new IOException("E_INTEGRITY: phrase clock identity changed");
                long start=range.getLong("startFrame"),end=range.getLong("endFrame"),rate=range.getLong("sampleRate");
                if(rate<=0||start<0||end<=start)throw new IOException("E_RANGE: phrase sample interval");
                ui.post(()->{if(open&&g==generation){phraseRange=range;position=start*1000/rate;audioSource.setText("Complete retained audio · exact interval loop");updateClock();toggle();}});
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void selectFramePixel(){
            if(!open||pixelDialog!=null||displayedRequest==null||presentation==null||!(mesh||presentation.optBoolean("image")))return;
            pause();final boolean refreshOnCancel=displayedGeneration!=generation;
            // The modal operates on the bitmap already on screen. Retire queued renders
            // so neither animation ticks nor a pending camera projection can replace it.
            final int parked=++generation;final JSONObject pinnedFrame=displayedRequest;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);
            guidance.setText("Displayed native frame: "+W+" by "+H+" pixels; coordinates start at zero.");
            panel.addView(guidance);
            String[] axes={"Column (X)", "Row (Y)"};int[] limits={W,H};EditText[] fields=new EditText[axes.length];
            for(int i=0;i<fields.length;i++){
                TextView label=new TextView(context);label.setText(axes[i]+" · 0 to "+(limits[i]-1));
                EditText field=new EditText(context);field.setId(View.generateViewId());label.setLabelFor(field.getId());
                field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setSingleLine(true);
                field.setText(Integer.toString(limits[i]/2));fields[i]=field;panel.addView(label);panel.addView(field);
            }
            AlertDialog form=new AlertDialog.Builder(context).setTitle("Inspect a displayed native pixel")
                .setView(panel).setNegativeButton("Cancel",null).setPositiveButton("Inspect",null).create();
            form.setOnDismissListener(d->{
                if(pixelDialog!=form)return;
                pixelDialog=null;
                if(open&&refreshOnCancel&&generation==parked&&displayedRequest==pinnedFrame)draw();
            });
            form.setOnShowListener(d->form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(!open||generation!=parked||displayedRequest!=pinnedFrame){
                    closePixelDialog();
                    if(open)selectedTarget.setText("The displayed frame changed. Open pixel inspection again.");
                    return;
                }
                int[] pixel=new int[fields.length];
                for(int i=0;i<fields.length;i++){
                    try{pixel[i]=Integer.parseInt(fields[i].getText().toString());}
                    catch(NumberFormatException e){pixel[i]=-1;}
                    if(pixel[i]<0||pixel[i]>=limits[i]){
                        fields[i].setError("Enter a whole number from 0 to "+(limits[i]-1)+".");
                        fields[i].requestFocus();return;
                    }
                }
                closePixelDialog();pickDisplayedPixel(pixel[0]+.5,pixel[1]+.5);
            }));
            pixelDialog=form;form.show();
        }
        void pick(float x,float y){
            if(!open||displayedRequest==null||presentation==null||!(mesh||presentation.optBoolean("image")))return;
            float scale=Math.min((float)view.getWidth()/W,(float)view.getHeight()/H);
            if(scale<=0)return;double nx=(x-(view.getWidth()-W*scale)*.5)/scale,ny=(y-(view.getHeight()-H*scale)*.5)/scale;
            pickDisplayedPixel(nx,ny);
        }
        void pickDisplayedPixel(double nx,double ny){
            if(!open||displayedRequest==null||presentation==null||!(mesh||presentation.optBoolean("image"))||
               !Double.isFinite(nx)||!Double.isFinite(ny)||nx<0||nx>=W||ny<0||ny>=H)return;
            pause();position=displayedTime;updateClock();
            final JSONObject exact=displayedRequest;final int g=++generation;final boolean spatial=mesh,timed=playable&&!audible&&!mesh;
            final long at=displayedTime;
            worker.execute(()->{try{
                JSONObject request=new JSONObject(exact.toString()).put("method","resultPick").put("width",W).put("height",H).put("x",nx).put("y",ny);
                if(timed)file.request(pin(exact,"mediaSeek").put("object",exact.getString("object")).put("milliseconds",at).toString());
                JSONObject response=new JSONObject(file.request(request.toString()));
                if(spatial){
                    for(String key:new String[]{"namespace","revision","object"})
                        if(!exact.getString(key).equals(response.getString(key)))throw new IOException("Selected surface changed displayed result.");
                    JSONArray size=response.getJSONArray("viewport"),pixel=response.getJSONArray("pixel");
                    if(size.getInt(0)!=W||size.getInt(1)!=H||pixel.getInt(0)!=(int)Math.floor(nx)||pixel.getInt(1)!=(int)Math.floor(ny))
                        throw new IOException("Selected surface does not belong to the displayed frame.");
                }
                JSONObject target=response.optJSONObject("target"),surface=response.optJSONObject("selection");
                String material=spatial?materialFacts(surface,at):"";
                ui.post(()->{if(!open||g!=generation)return;
                    nativeTarget=target;
                    pickedMaterial.setText(material);pickedMaterial.setVisibility(material.isEmpty()?View.GONE:View.VISIBLE);
                    correct.setEnabled(correction!=null&&correction.optBoolean("available")&&target!=null&&target.optJSONArray("point")!=null);
                    if(target==null){selectedTarget.setText("No native feature at this point.");return;}
                    JSONArray candidates=response.optJSONArray("matches");
                    if(candidates!=null&&candidates.length()>1){
                        // Preserve the actual point and the ambiguity. Do not
                        // invent a choice among overlapping feature bindings.
                        StringBuilder labels=new StringBuilder("Overlapping native features:");
                        for(int k=0;k<candidates.length();k++){JSONObject candidate=candidates.optJSONObject(k);if(candidate!=null)labels.append("\n").append(candidate.optString("feature"));}
                        selectedTarget.setText(labels.toString());
                    }else if(!target.isNull("feature")&&target.has("feature"))selectedTarget.setText("Native feature: "+target.optString("feature"));
                    else if(target.has("triangle"))selectedTarget.setText("Native mesh node "+target.optString("node")+", primitive "+target.optString("primitive")+", triangle "+target.optString("triangle"));
                    else if(target.has("point"))selectedTarget.setText("Native image point "+target.optJSONArray("point"));
                    else selectedTarget.setText("Selected native object "+target.optString("object"));
                    draw();
                });
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void inspectSurfaceComponent(){
            if(!open||surfaceCorrection==null||currentHandle==null)return;
            pause();final int g=generation;final JSONObject offer=surfaceCorrection,handle=currentHandle;
            try{
                JSONArray parts=offer.getJSONArray("regions");String[] names=new String[parts.length()],keys=new String[parts.length()];
                for(int i=0;i<keys.length;i++){
                    JSONObject row=parts.getJSONObject(i);keys[i]=row.getString("component");
                    names[i]=row.optString("label",keys[i])+" · "+keys[i];
                }
                new AlertDialog.Builder(context).setTitle("Inspect component").setItems(names,(dialog,index)->{
                    if(!open||g!=generation||currentHandle!=handle)return;
                    worker.execute(()->{try{
                        JSONObject q=pin(handle,"nativeRetainedSurfaceCorrection").put("operation","inspect-component")
                            .put("object",handle.getString("object")).put("construction",offer.getString("construction"))
                            .put("component",keys[index]);
                        JSONObject page=new JSONObject(file.request(q.toString()));
                        for(String key:new String[]{"namespace","revision","object","construction","component"})
                            if(!q.getString(key).equals(page.getString(key)))throw new IOException("The inspected surface identity changed.");
                        JSONArray facts=page.getJSONArray("facts");if(facts.length()>16)throw new IOException("Unexpected component context length.");
                        StringBuilder text=new StringBuilder();
                        for(int i=0;i<facts.length();i++){
                            if(!(facts.get(i) instanceof String)||facts.getString(i).length()>768)throw new IOException("Invalid component fact.");
                            if(i!=0)text.append("\n\n");text.append(facts.getString(i));
                        }
                        ui.post(()->{if(open&&g==generation&&currentHandle==handle)
                            new AlertDialog.Builder(context).setTitle(names[index]).setMessage(text.toString()).setPositiveButton("Close",null).show();});
                    }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
                }).setNegativeButton("Cancel",null).show();
            }catch(Exception e){failure.report(e);}
        }
        void correctSurface(){
            if(!open||surfaceCorrection==null||!surfaceCorrection.optBoolean("available")||currentHandle==null)return;
            pause();final JSONObject offer=surfaceCorrection,handle=currentHandle,original=exactResult(handle);
            if(original==null){failure.report(new IOException("The exact producing result is unavailable."));return;}
            final JSONArray regions=offer.optJSONArray("regions"),choices=offer.optJSONArray("choices");
            if(regions==null||regions.length()==0||choices==null||choices.length()==0)return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Select actual native components or face labels. The enrolled surface fitter protects shared boundaries, UV seams, rig and unselected native atoms.");panel.addView(guidance);
            final ArrayList<CheckBox> whole=new ArrayList<>();final ArrayList<ArrayList<CheckBox>> faces=new ArrayList<>();
            final ArrayList<LinearLayout> materialPanels=new ArrayList<>();final ArrayList<EditText[]> materialFields=new ArrayList<>();
            final Spinner mode=new Spinner(context);final ArrayList<String> modes=new ArrayList<>(),modeTitles=new ArrayList<>();
            modes.add("geometry");modeTitles.add("Reference-based surface fit");
            JSONArray admittedModes=offer.optJSONArray("requestModes");if(admittedModes!=null)for(int i=0;i<admittedModes.length();i++){
                String key=admittedModes.optString(i);if("material".equals(key)||"refine".equals(key)||"retriangulate".equals(key)){modes.add(key);modeTitles.add("material".equals(key)?"Selected component or face material revision":"refine".equals(key)?"Selected face refinement":"Exact interior-diagonal replacement");}}
            mode.setContentDescription("Scoped surface correction mode");mode.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,modeTitles));panel.addView(mode);
            for(int i=0;i<regions.length();i++){
                JSONObject region=regions.optJSONObject(i);if(region==null)return;
                CheckBox all=new CheckBox(context);all.setText("Whole component: "+region.optString("label")+" · "+region.optLong("triangleCount")+" triangles");panel.addView(all);whole.add(all);
                ArrayList<CheckBox> labels=new ArrayList<>();faces.add(labels);JSONArray rows=region.optJSONArray("faceLabels");
                if(rows!=null)for(int j=0;j<rows.length();j++){JSONObject row=rows.optJSONObject(j);CheckBox part=new CheckBox(context);part.setText("    "+row.optString("label")+" · "+row.optLong("triangleCount")+" faces");panel.addView(part);labels.add(part);}
                LinearLayout materialPanel=new LinearLayout(context);materialPanel.setOrientation(1);panel.addView(materialPanel);materialPanels.add(materialPanel);
                EditText[] fields=new EditText[6];String[] captions={"Red","Green","Blue","Alpha","Metallic","Roughness"};
                TextView hint=new TextView(context);hint.setText("Leave an entire field group empty to preserve it.");materialPanel.addView(hint);
                for(int k=0;k<fields.length;k++){EditText field=new EditText(context);field.setHint(captions[k]+" (0–1)");field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);field.setContentDescription(region.optString("label")+" "+captions[k]);fields[k]=field;materialPanel.addView(field);}
                materialFields.add(fields);materialPanel.setVisibility(View.GONE);
                Runnable materialVisibility=()->{int index=mode.getSelectedItemPosition();boolean material=index>=0&&"material".equals(modes.get(index));boolean any=all.isChecked();for(CheckBox part:labels)any|=part.isChecked();materialPanel.setVisibility(any&&material?View.VISIBLE:View.GONE);};
                all.setOnCheckedChangeListener((b,checked)->{for(CheckBox part:labels)part.setEnabled(!checked);materialVisibility.run();});
                for(CheckBox part:labels)part.setOnCheckedChangeListener((b,checked)->materialVisibility.run());
            }
            Spinner producer=new Spinner(context);ArrayList<String> names=new ArrayList<>();for(int i=0;i<choices.length();i++)names.add(choices.optJSONObject(i).optString("title","Surface fitter"));
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,names));panel.addView(producer);
            Button pick=action("Choose independent reference views",()->{});panel.addView(pick);TextView imported=new TextView(context);panel.addView(imported);
            EditText inserted=new EditText(context);inserted.setHint("Maximum inserted vertices");inserted.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);inserted.setVisibility(View.GONE);panel.addView(inserted);
            LinearLayout edgePanel=new LinearLayout(context);edgePanel.setOrientation(1);edgePanel.setVisibility(View.GONE);panel.addView(edgePanel);
            Spinner edgeComponent=new Spinner(context),edgeChoice=new Spinner(context);edgeComponent.setContentDescription("Actual component for diagonal selection");edgeChoice.setContentDescription("Actual native interior edge");
            ArrayList<String> componentNames=new ArrayList<>();for(int i=0;i<regions.length();i++)componentNames.add(regions.optJSONObject(i).optString("label"));
            edgeComponent.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,componentNames));edgePanel.addView(edgeComponent);
            Button readEdges=action("Read actual interior edges",()->{}),moreEdges=action("Next edge page",()->{});edgePanel.addView(readEdges);edgePanel.addView(moreEdges);edgePanel.addView(edgeChoice);
            TextView edgeNote=new TextView(context),edgeDetail=new TextView(context),selectedEdges=new TextView(context);edgePanel.addView(edgeNote);edgePanel.addView(edgeDetail);edgePanel.addView(selectedEdges);
            final ArrayList<JSONObject> edgeRows=new ArrayList<>(),edgeEdits=new ArrayList<>();
            final int[] edgeGeneration={0},edgeNext={-1};final String[] edgeContext={null};
            final java.util.function.IntFunction<JSONArray> labelsFor=index->{JSONArray labels=new JSONArray(),actual=regions.optJSONObject(index).optJSONArray("faceLabels");for(int k=0;k<faces.get(index).size();k++)if(faces.get(index).get(k).isChecked())labels.put(actual.optJSONObject(k).optString("label"));return labels;};
            Runnable showEdgeEdits=()->{StringBuilder lines=new StringBuilder();for(JSONObject row:edgeEdits)lines.append(row.optString("component")).append(" / ").append(row.optString("faceLabel")).append(" / ").append(row.optJSONArray("edge")).append("\n");selectedEdges.setText(lines.toString());};
            edgePanel.addView(action("Add selected native edge",()->{int index=edgeChoice.getSelectedItemPosition(),ci=edgeComponent.getSelectedItemPosition();if(index<0||index>=edgeRows.size()||ci<0)return;
                JSONObject row=edgeRows.get(index);String component=regions.optJSONObject(ci).optString("component");JSONArray labels=labelsFor.apply(ci);
                if(!component.equals(row.optString("component"))||!(component+labels.toString()).equals(edgeContext[0])){edgeNote.setText("Read actual edge incidence for the current selected labels.");return;}
                for(JSONObject prior:edgeEdits)if(prior.optString("component").equals(component)&&prior.optJSONArray("edge").toString().equals(row.optJSONArray("edge").toString())){edgeNote.setText("This actual edge is already selected.");return;}
                edgeEdits.add(row);showEdgeEdits.run();
            }));
            edgePanel.addView(action("Remove last selected edge",()->{if(!edgeEdits.isEmpty())edgeEdits.remove(edgeEdits.size()-1);showEdgeEdits.run();}));
            EditText instruction=new EditText(context);instruction.setHint("Describe the precise scoped surface correction");instruction.setMinLines(2);panel.addView(instruction);
            ScrollView scroll=new ScrollView(context);scroll.addView(panel);AlertDialog edit=new AlertDialog.Builder(context).setTitle("Protected native surface correction").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Submit correction",null).create();
            final JSONArray[] sources={new JSONArray()};final int[] generation={0};final boolean[] importing={false};
            java.util.function.IntConsumer loadEdges=after->{int ci=edgeComponent.getSelectedItemPosition();if(ci<0||ci>=regions.length())return;
                final String component=regions.optJSONObject(ci).optString("component");final JSONArray labels=labelsFor.apply(ci);
                if(labels.length()==0){edgeNote.setText("Select explicit actual face labels for this component.");return;}
                final String scope=component+labels.toString();if(after!=0&&!scope.equals(edgeContext[0])){edgeNote.setText("Selection changed. Read the first edge page again.");return;}
                int ticket=++edgeGeneration[0];edgeRows.clear();edgeChoice.setAdapter(null);readEdges.setEnabled(false);moreEdges.setEnabled(false);edgeNote.setText("Reading exact native edge incidence…");
                worker.execute(()->{try{
                    JSONObject page=new JSONObject(file.request(pin(handle,"nativeRetainedSurfaceCorrection").put("operation","edges").put("object",handle.getString("object"))
                        .put("component",component).put("faceLabels",labels).put("after",after).put("limit",32).toString()));
                    if(!handle.getString("namespace").equals(page.getString("namespace"))||!handle.getString("revision").equals(page.getString("revision"))||
                        !handle.getString("object").equals(page.getString("object"))||!component.equals(page.getString("component"))||!labels.toString().equals(page.getJSONArray("faceLabels").toString()))throw new IOException("Actual native edge source changed.");
                    JSONArray actual=page.getJSONArray("rows");ArrayList<JSONObject> rows=new ArrayList<>();ArrayList<String> labelsShown=new ArrayList<>();for(int i=0;i<actual.length();i++){JSONObject row=actual.getJSONObject(i);rows.add(row);labelsShown.add(row.optString("faceLabel")+" / vertices "+row.optJSONArray("edge")+" / faces "+row.optJSONArray("faceSlots"));}
                    ui.post(()->{if(open&&edit.isShowing()&&ticket==edgeGeneration[0]){edgeRows.addAll(rows);edgeContext[0]=scope;edgeNext[0]=page.optInt("next",-1);
                        edgeChoice.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labelsShown));readEdges.setEnabled(true);moreEdges.setEnabled(edgeNext[0]>=0);
                        edgeNote.setText(rows.isEmpty()?"No actual interior edge in this page.":"Choose an actual native edge. The producer verifies protected geometry, UV and feature ancestry.");}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()&&ticket==edgeGeneration[0]){readEdges.setEnabled(true);moreEdges.setEnabled(false);edgeNote.setText(String.valueOf(e.getMessage()));}});}});
            };
            readEdges.setOnClickListener(v->loadEdges.accept(0));moreEdges.setEnabled(false);moreEdges.setOnClickListener(v->{if(edgeNext[0]>=0)loadEdges.accept(edgeNext[0]);});
            edgeComponent.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){edgeGeneration[0]++;edgeRows.clear();edgeChoice.setAdapter(null);edgeContext[0]=null;edgeDetail.setText("");readEdges.setEnabled(true);moreEdges.setEnabled(false);}public void onNothingSelected(AdapterView<?> p){}});
            edgeChoice.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){if(pos>=0&&pos<edgeRows.size()){JSONObject row=edgeRows.get(pos);edgeDetail.setText("Actual native endpoints: "+row.optJSONArray("positions")+"\nFace slots: "+row.optJSONArray("faceSlots"));}}public void onNothingSelected(AdapterView<?> p){}});
            mode.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(android.widget.AdapterView<?> p){}
                public void onItemSelected(android.widget.AdapterView<?> p,View v,int position,long id){
                    generation[0]++;sources[0]=new JSONArray();importing[0]=false;producer.setEnabled(true);
                    String selectedMode=modes.get(position);boolean material="material".equals(selectedMode),geometry="geometry".equals(selectedMode);
                    pick.setVisibility(geometry?View.VISIBLE:View.GONE);pick.setEnabled(geometry);inserted.setVisibility("refine".equals(selectedMode)?View.VISIBLE:View.GONE);
                    boolean diagonal="retriangulate".equals(selectedMode);edgePanel.setVisibility(diagonal?View.VISIBLE:View.GONE);
                    for(int i=0;i<whole.size();i++){whole.get(i).setEnabled(!diagonal);if(diagonal)whole.get(i).setChecked(false);boolean any=whole.get(i).isChecked();for(CheckBox part:faces.get(i)){part.setEnabled(!whole.get(i).isChecked());any|=part.isChecked();}materialPanels.get(i).setVisibility(material&&any?View.VISIBLE:View.GONE);}
                    imported.setText(geometry?"Independent original views are required.":material?"Select components or named faces and actual material values.":diagonal?"Choose explicit face labels and actual interior edges.":"Select actual faces and a bounded insertion count.");
                }
            });
            producer.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
                public void onNothingSelected(android.widget.AdapterView<?> p){}
                public void onItemSelected(android.widget.AdapterView<?> p,View v,int position,long id){generation[0]++;sources[0]=new JSONArray();imported.setText("No reference views selected.");}
            });
            pick.setOnClickListener(v->{if(inputPicker==null){failure.report(new IOException("The opening host has not connected the granted original picker."));return;}
                JSONObject choice=choices.optJSONObject(producer.getSelectedItemPosition()),slot=choice==null?null:choice.optJSONObject("sourceSlot");if(slot==null)return;
                JSONArray allowed=slot.optJSONArray("acceptedMimeTypes");if(allowed==null)allowed=slot.optJSONArray("mimeTypes");
                String[] types=new String[allowed==null?0:allowed.length()];for(int i=0;i<types.length;i++)types[i]=allowed.optString(i);
                final int g=++generation[0];inputPicker.choose(types,slot.optBoolean("multiple"),uris->{if(!open||!edit.isShowing()||g!=generation[0])return;importing[0]=true;pick.setEnabled(false);producer.setEnabled(false);imported.setText("Capturing selected originals…");
                    worker.execute(()->{try{JSONArray actual=new JSONArray();long maximum=slot.getLong("maxBytes");
                        if(uris.isEmpty()||slot.has("maximumItems")&&uris.size()>slot.getInt("maximumItems"))throw new IOException("Choose the admitted number of original reference views.");
                        for(Uri uri:uris){String mime=context.getContentResolver().getType(uri);boolean admitted=types.length==0;for(String type:types)if(type.equals(mime)||(type.endsWith("/*")&&mime!=null&&mime.startsWith(type.substring(0,type.length()-1))))admitted=true;
                            if(!admitted)throw new IOException("Original does not match the actual reference slot.");actual.put(new JSONObject(file.importGrantedUri(context,uri,maximum)));}
                        ui.post(()->{if(open&&edit.isShowing()&&g==generation[0]){sources[0]=actual;importing[0]=false;pick.setEnabled(true);producer.setEnabled(true);imported.setText(actual.length()+" retained original reference view(s).");}});
                    }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()&&g==generation[0]){importing[0]=false;pick.setEnabled(mode.getSelectedItemPosition()>=0&&"geometry".equals(modes.get(mode.getSelectedItemPosition())));producer.setEnabled(true);mode.setEnabled(true);imported.setText(String.valueOf(e.getMessage()));}});}});
                });
            });
            edit.setOnDismissListener(d->{generation[0]++;edgeGeneration[0]++;});
            edit.setOnShowListener(d->edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{
                String selectedMode=modes.get(mode.getSelectedItemPosition());boolean geometry="geometry".equals(selectedMode),material="material".equals(selectedMode);
                JSONArray selected=new JSONArray(),edits=new JSONArray();for(int i=0;i<regions.length();i++){JSONArray labels=new JSONArray(),actual=regions.getJSONObject(i).getJSONArray("faceLabels");
                    for(int j=0;j<faces.get(i).size();j++)if(faces.get(i).get(j).isChecked())labels.put(actual.getJSONObject(j).getString("label"));
                    if(whole.get(i).isChecked()||labels.length()>0){
                        String component=regions.getJSONObject(i).getString("component");selected.put(new JSONObject().put("component",component).put("faceLabels",whole.get(i).isChecked()?JSONObject.NULL:labels));
                        if(material){
                            EditText[] fields=materialFields.get(i);JSONObject revision=new JSONObject().put("component",component);JSONArray rgba=new JSONArray();boolean hasColor=false;
                            for(int k=0;k<4;k++)if(!fields[k].getText().toString().trim().isEmpty())hasColor=true;
                            if(hasColor){for(int k=0;k<4;k++){double value=Double.parseDouble(fields[k].getText().toString().trim());if(!Double.isFinite(value)||value<0||value>1)throw new IOException("Enter all four RGBA values in the unit interval.");rgba.put(value);}revision.put("baseColor",rgba);}
                            for(int k=4;k<6;k++){String raw=fields[k].getText().toString().trim();if(!raw.isEmpty()){double value=Double.parseDouble(raw);if(!Double.isFinite(value)||value<0||value>1)throw new IOException("Material values must be between zero and one.");revision.put(k==4?"metallic":"roughness",value);}}
                            if(revision.length()==1)throw new IOException("Enter a material change for every selected complete component.");edits.put(revision);
                        }
                    }}
                String requested=instruction.getText().toString().trim();if(importing[0]||selected.length()==0||geometry&&sources[0].length()==0||requested.isEmpty()){imported.setText("Choose actual regions and the requested change. A fit also requires independent original views.");return;}
                JSONObject choice=choices.getJSONObject(producer.getSelectedItemPosition());
                JSONObject q=pin(handle,"nativeRetainedSurfaceCorrection").put("operation","invoke").put("object",handle.getString("object")).put("productionObject",choice.getString("object")).put("action",choice.getString("action")).put("regions",selected).put("sources",geometry?sources[0]:new JSONArray()).put("instruction",requested).put("mode",selectedMode);
                if(material)q.put("materialEdits",edits);
                if("retriangulate".equals(selectedMode)){
                    if(edgeEdits.isEmpty())throw new IOException("Select actual native interior edges.");
                    JSONArray flips=new JSONArray();java.util.HashSet<String> required=new java.util.HashSet<>();
                    for(int i=0;i<selected.length();i++){JSONObject region=selected.getJSONObject(i);JSONArray labels=region.optJSONArray("faceLabels");if(labels==null||labels.length()==0)throw new IOException("Select explicit actual face labels.");for(int k=0;k<labels.length();k++)required.add(new JSONArray().put(region.getString("component")).put(labels.getString(k)).toString());}
                    java.util.HashSet<String> used=new java.util.HashSet<>();for(JSONObject row:edgeEdits){String key=new JSONArray().put(row.getString("component")).put(row.getString("faceLabel")).toString();if(!required.contains(key))throw new IOException("A selected edge no longer belongs to the actual selected region.");used.add(key);flips.put(new JSONObject().put("component",row.getString("component")).put("edge",row.getJSONArray("edge")));}
                    if(!used.equals(required))throw new IOException("Choose at least one actual edge in each selected face label.");q.put("edgeFlips",flips);
                }
                if("refine".equals(selectedMode)){long maximum=Long.parseLong(inserted.getText().toString().trim());if(maximum<=0)throw new IOException("Enter a positive inserted-vertex limit.");q.put("maximumInsertedVertices",maximum);}
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);pick.setEnabled(false);producer.setEnabled(false);mode.setEnabled(false);edit.setCancelable(false);
                worker.execute(()->{try{JSONObject result=new JSONObject(file.request(q.toString()));if(result.optJSONObject("correction")==null||!handle.getString("object").equals(result.getJSONObject("correction").optString("source")))throw new IOException("No actual scoped native surface correction returned.");if(!selectedMode.equals(result.getJSONObject("correction").optString("mode"))||result.optJSONObject("surfaceCorrectionEvidence")==null)throw new IOException("The actual enrolled producer did not verify this correction mode.");
                    JSONObject comparison=new JSONObject().put("previousResult",original).put("currentResult",result);ui.post(()->{edit.dismiss();if(open){close();openCorrection.accept(comparison);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.setCancelable(true);edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);pick.setEnabled(geometry);producer.setEnabled(true);mode.setEnabled(true);imported.setText(String.valueOf(e.getMessage()));}});}});
            }catch(Exception e){failure.report(e);}}));edit.show();
        }
        void reviewRecognition(){
            if(!open||currentHandle==null)return;pause();
            final JSONObject handle=currentHandle;
            final ArrayList<JSONObject> alternatives=new ArrayList<>();final ArrayList<String> alternativeNames=new ArrayList<>();
            for(JSONObject row:objects){if(!row.optBoolean("hostView")&&!row.optBoolean("outputView")&&handle.optString("namespace").equals(row.optString("namespace"))&&handle.optString("revision").equals(row.optString("revision"))){
                alternatives.add(row);alternativeNames.add(row.optString("title","Retained output")+" · "+row.optString("object"));
            }}
            if(alternatives.isEmpty())return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Compare actual retained interpretations. The native operation rejects changed source evidence and all unrelated semantic fields. It performs no new inference and writes no canonical facts.");panel.addView(guidance);
            Spinner baseline=new Spinner(context),candidate=new Spinner(context),otherReading=new Spinner(context),subject=new Spinner(context),kind=new Spinner(context),family=new Spinner(context);
            java.util.function.BiConsumer<String,Spinner> add=(label,node)->{TextView title=new TextView(context);title.setText(label);panel.addView(title);node.setContentDescription(label);panel.addView(node);};
            add.accept("Original interpretation",baseline);add.accept("Observed subject region",subject);add.accept("Correction scope",kind);add.accept("Observation family",family);add.accept("Actual alternative output",candidate);add.accept("Alternative interpretation",otherReading);
            kind.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,new String[]{"Identity hypothesis","One observation family","One region's semantic observation"}));
            candidate.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,alternativeNames));
            for(int i=0;i<alternatives.size();i++)if(!handle.optString("object").equals(alternatives.get(i).optString("object"))){candidate.setSelection(i);break;}
            TextView note=new TextView(context),evidence=new TextView(context);panel.addView(note);panel.addView(evidence);
            Button readFirst=action("Read first subject page",()->{}),readMore=action("Read next subject page",()->{}),compare=action("Verify actual protected fields",()->{}),inspect=action("Inspect exact verified alternative",()->{});
            panel.addView(readFirst);panel.addView(readMore);panel.addView(compare);panel.addView(inspect);inspect.setEnabled(false);readMore.setEnabled(false);
            final String retainedKey;
            try{retainedKey=key(handle,"object");}catch(Exception e){failure.report(e);return;}
            final JSONObject sourceTask=retainedTasks.get(retainedKey),sourceResult=retainedResults.get(retainedKey);
            EditText instruction=new EditText(context);instruction.setHint("Describe the selected observation to reconsider");instruction.setMinLines(2);
            Button reinspect=action("Start scoped reinspection",()->{});
            if(sourceTask!=null&&sourceResult!=null){
                TextView explain=new TextView(context);explain.setText("Reinspect this completed task and its pinned evidence. Only a candidate passing every protected comparison is marked verified.");
                panel.addView(explain);panel.addView(instruction);panel.addView(reinspect);
            }
            ImageView alternativeImage=new ImageView(context);alternativeImage.setScaleType(ImageView.ScaleType.FIT_CENTER);alternativeImage.setContentDescription("Actual verified retained alternative");panel.addView(alternativeImage,new LinearLayout.LayoutParams(-1,Math.round(230*context.getResources().getDisplayMetrics().density)));
            ScrollView scroll=new ScrollView(context);scroll.addView(panel);
            AlertDialog review=new AlertDialog.Builder(context).setTitle("Protected Identification alternative review").setView(scroll).setPositiveButton("Close",null).create();
            final JSONObject[] proof={null};final Bitmap[] bitmap={null};final int[] originalGeneration={0},candidateGeneration={0},compareGeneration={0},next={-1},baseCount={0};
            final ArrayList<JSONObject> subjects=new ArrayList<>();final ArrayList<String> families=new ArrayList<>();
            final boolean[] populating={false};
            Runnable invalidate=()->{proof[0]=null;compareGeneration[0]++;inspect.setEnabled(false);evidence.setText("");alternativeImage.setImageDrawable(null);if(bitmap[0]!=null){bitmap[0].recycle();bitmap[0]=null;}};
            Runnable showFamilies=()->{invalidate.run();families.clear();int index=subject.getSelectedItemPosition();
                if(index>=0&&index<subjects.size()){JSONArray rows=subjects.get(index).optJSONArray("families");for(int i=0;rows!=null&&i<rows.length();i++)families.add(rows.optString(i));}
                family.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,families));family.setEnabled(kind.getSelectedItemPosition()==1);
            };
            java.util.function.IntConsumer loadBase=after->{
                final int reading=Math.max(0,baseline.getSelectedItemPosition()),g=++originalGeneration[0];invalidate.run();readFirst.setEnabled(false);readMore.setEnabled(false);note.setText("Reading exact native subject scope…");
                worker.execute(()->{try{
                    JSONObject page=new JSONObject(file.request(pin(handle,"nativeRecognitionCorrection").put("operation","prepare").put("object",handle.getString("object")).put("reading",reading).put("after",after).put("limit",24).toString()));
                    if(!handle.getString("object").equals(page.getString("object"))||!handle.getString("namespace").equals(page.getString("namespace"))||!handle.getString("revision").equals(page.getString("revision"))||reading!=page.getInt("reading"))throw new IOException("Actual retained scope changed.");
                    JSONArray rows=page.getJSONArray("subjects");ArrayList<JSONObject> loaded=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();for(int i=0;i<rows.length();i++){JSONObject row=rows.getJSONObject(i);loaded.add(row);labels.add("Region "+(row.optInt("region")+1)+" · "+row.getString("subject"));}
                    int total=page.getInt("readingCount");ArrayList<String> readings=new ArrayList<>();for(int i=0;i<total;i++)readings.add("Interpretation "+(i+1));
                    ui.post(()->{if(open&&review.isShowing()&&g==originalGeneration[0]){
                        populating[0]=true;if(baseCount[0]!=total){baseCount[0]=total;baseline.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,readings));baseline.setSelection(reading);}
                        subjects.clear();subjects.addAll(loaded);subject.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));populating[0]=false;
                        next[0]=page.optInt("next",-1);readFirst.setEnabled(true);readMore.setEnabled(next[0]>=0);showFamilies.run();note.setText("Original native subject page loaded.");
                    }});
                }catch(Exception e){ui.post(()->{if(open&&review.isShowing()&&g==originalGeneration[0]){readFirst.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            };
            Runnable loadCandidate=()->{
                int index=candidate.getSelectedItemPosition();if(index<0||index>=alternatives.size())return;
                final JSONObject selected=alternatives.get(index);final int g=++candidateGeneration[0];invalidate.run();otherReading.setAdapter(null);
                worker.execute(()->{try{
                    JSONObject page=new JSONObject(file.request(pin(selected,"nativeRecognitionCorrection").put("operation","prepare").put("object",selected.getString("object")).put("reading",0).put("after",0).put("limit",1).toString()));
                    if(!selected.getString("namespace").equals(page.getString("namespace"))||!selected.getString("revision").equals(page.getString("revision"))||!selected.getString("object").equals(page.getString("object")))throw new IOException("Alternative authority changed.");
                    int total=page.getInt("readingCount");ArrayList<String> readings=new ArrayList<>();for(int i=0;i<total;i++)readings.add("Interpretation "+(i+1));
                    ui.post(()->{if(open&&review.isShowing()&&g==candidateGeneration[0]){otherReading.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,readings));
                        if(total>1&&selected.optString("object").equals(handle.optString("object"))&&baseline.getSelectedItemPosition()==0)otherReading.setSelection(1);}});
                }catch(Exception e){ui.post(()->{if(open&&review.isShowing()&&g==candidateGeneration[0])note.setText(String.valueOf(e.getMessage()));});}});
            };
            baseline.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> parent,View item,int pos,long id){if(!populating[0]&&baseCount[0]>0)loadBase.accept(0);}public void onNothingSelected(AdapterView<?> p){}});
            candidate.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){loadCandidate.run();}public void onNothingSelected(AdapterView<?> p){}});
            for(Spinner node:new Spinner[]{subject,kind})node.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){if(!populating[0])showFamilies.run();}public void onNothingSelected(AdapterView<?> p){}});
            for(Spinner node:new Spinner[]{family,otherReading})node.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> p,View v,int pos,long id){invalidate.run();}public void onNothingSelected(AdapterView<?> p){}});
            readFirst.setOnClickListener(v->loadBase.accept(0));readMore.setOnClickListener(v->{if(next[0]>=0)loadBase.accept(next[0]);});
            compare.setOnClickListener(v->{
                int si=subject.getSelectedItemPosition(),ci=candidate.getSelectedItemPosition(),ki=kind.getSelectedItemPosition(),fi=family.getSelectedItemPosition(),old=baseline.getSelectedItemPosition(),newReading=otherReading.getSelectedItemPosition();
                if(si<0||si>=subjects.size()||ci<0||ci>=alternatives.size()||ki<0||ki>2||old<0||newReading<0||ki==1&&(fi<0||fi>=families.size())){note.setText("Select actual retained observations and another interpretation.");return;}
                JSONObject observed=subjects.get(si),target=alternatives.get(ci);String scope=new String[]{"hypothesis","attribute","region"}[ki],selectedFamily=ki==1?families.get(fi):null;
                if(ki==0&&!observed.optBoolean("hasDecision")){note.setText("No actual identity decision for this observed region.");return;}
                invalidate.run();final int g=++compareGeneration[0];compare.setEnabled(false);note.setText("Verifying actual source evidence and protected fields…");
                worker.execute(()->{try{
                    JSONObject q=pin(handle,"nativeRecognitionCorrection").put("operation","compare").put("object",handle.getString("object")).put("reading",old).put("alternativeObject",target.getString("object")).put("alternativeReading",newReading).put("subject",observed.getString("subject")).put("kind",scope);if(selectedFamily!=null)q.put("family",selectedFamily);
                    JSONObject result=new JSONObject(file.request(q.toString())),w=result.getJSONObject("verification");
                    if(!"asterion.retained-recognition-correction/1".equals(result.getString("schema"))||!handle.getString("object").equals(result.getString("object"))||!target.getString("object").equals(result.getString("alternativeObject"))||!observed.getString("subject").equals(result.getString("subject"))||
                        !"exact".equals(w.getString("sourceEvidence"))||!"exact".equals(w.getString("unselectedSemanticFields"))||w.getBoolean("canonicalPublication")||w.getLong("actualSemanticChanges")<=0)throw new IOException("No actual protected comparison certificate.");
                    ui.post(()->{if(open&&review.isShowing()){compare.setEnabled(true);if(g==compareGeneration[0]){proof[0]=result;inspect.setEnabled(true);note.setText("Compatible retained alternative · independent acceptance pending");evidence.setText("Actual original\n"+result.optJSONObject("before")+"\nActual alternative\n"+result.optJSONObject("after")+"\nProtected evidence\n"+w);}}});
                }catch(Exception e){ui.post(()->{if(open&&review.isShowing()){compare.setEnabled(true);if(g==compareGeneration[0])note.setText(String.valueOf(e.getMessage()));}});}});
            });
            reinspect.setOnClickListener(v->{
                int si=subject.getSelectedItemPosition(),ki=kind.getSelectedItemPosition(),fi=family.getSelectedItemPosition(),old=baseline.getSelectedItemPosition();
                String requested=instruction.getText().toString().trim();
                if(sourceTask==null||sourceResult==null||si<0||si>=subjects.size()||ki<0||ki>2||old<0||requested.isEmpty()||ki==1&&(fi<0||fi>=families.size())){note.setText("Select the actual subject and requested correction.");return;}
                JSONObject observed=subjects.get(si);if(ki==0&&!observed.optBoolean("hasDecision")){note.setText("No actual identity decision for the selected subject.");return;}
                String scopeKind=new String[]{"hypothesis","attribute","region"}[ki],selectedFamily=ki==1?families.get(fi):null;
                reinspect.setEnabled(false);compare.setEnabled(false);
                worker.execute(()->{try{
                    JSONObject scope=new JSONObject().put("object",handle.getString("object")).put("reading",old).put("subject",observed.getString("subject")).put("kind",scopeKind).put("sourceTask",sourceTask);
                    if(selectedFamily!=null)scope.put("family",selectedFamily);
                    JSONObject q=pin(handle,"derivativeTask").put("operation","reinspect").put("task",sourceTask.getString("task")).put("instruction",requested).put("scope",scope);
                    JSONObject submitted=new JSONObject(file.request(q.toString()));
                    if(!"asterion.action-task/1".equals(submitted.optString("protocol"))||submitted.optJSONObject("task")==null)throw new IOException("No actual scoped reinspection task was admitted.");
                    ui.post(()->{if(open){review.dismiss();close();startVariation.accept(submitted,sourceResult);}});
                }catch(Exception e){ui.post(()->{if(open&&review.isShowing()){reinspect.setEnabled(true);compare.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            });
            inspect.setOnClickListener(v->{final JSONObject actual=proof[0];if(actual==null)return;final int g=compareGeneration[0];inspect.setEnabled(false);
                worker.execute(()->{try{
                    JSONObject selected=actual.getJSONObject("selection"),q=pin(selected,"derivativeSelect").put("object",selected.getString("object")).put("nativePath",selected.getString("nativePath"));
                    file.request(q.toString());int[] pixels=file.objectFrame(q.toString(),W,H);Bitmap image=Bitmap.createBitmap(pixels,W,H,Bitmap.Config.ARGB_8888);
                    ui.post(()->{if(open&&review.isShowing()&&proof[0]==actual&&g==compareGeneration[0]){alternativeImage.setImageBitmap(image);if(bitmap[0]!=null)bitmap[0].recycle();bitmap[0]=image;inspect.setEnabled(true);}else image.recycle();});
                }catch(Exception e){ui.post(()->{if(open&&review.isShowing()&&g==compareGeneration[0]){inspect.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            });
            review.setOnDismissListener(d->{originalGeneration[0]++;candidateGeneration[0]++;invalidate.run();});review.setOnShowListener(d->{loadBase.accept(0);loadCandidate.run();});review.show();
        }
        void correctSpatialAnimation(){
            if(!open||spatialCorrection==null||!spatialCorrection.optBoolean("available")||currentHandle==null)return;
            pause();final JSONObject offer=spatialCorrection,handle=currentHandle,original=exactResult(handle);
            if(original==null){failure.report(new IOException("The exact producing result is unavailable."));return;}
            final int count=offer.optInt("intervalCount");final JSONArray choices=offer.optJSONArray("choices");
            if(count<=0||choices==null||choices.length()==0)return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Choose actual mechanical intervals, not video frame numbers. The producer preserves the original scene, camera, Motion source revisions, unselected intervals and exact cut states.");panel.addView(guidance);
            TextView scopeText=new TextView(context);scopeText.setText(count+" actual mechanical intervals · "+offer.optInt("frameCount")+" rendered frames");panel.addView(scopeText);
            EditText first=new EditText(context),last=new EditText(context);
            for(EditText field:new EditText[]{first,last}){field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setText("1");}
            first.setContentDescription("First mechanical interval, one based");last.setContentDescription("Last mechanical interval, inclusive");
            TextView fLabel=new TextView(context);fLabel.setText("First mechanical interval");panel.addView(fLabel);panel.addView(first);
            TextView lLabel=new TextView(context);lLabel.setText("Last mechanical interval (inclusive)");panel.addView(lLabel);panel.addView(last);
            TextView clock=new TextView(context);panel.addView(clock);
            Button observe=action("Read selected native interval clocks",()->{});panel.addView(observe);
            Spinner producer=new Spinner(context);ArrayList<String> labels=new ArrayList<>();
            for(int i=0;i<choices.length();i++)labels.add(choices.optJSONObject(i).optString("title","Spatial Animation"));
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));panel.addView(producer);
            EditText instruction=new EditText(context);instruction.setHint("Describe the change within the selected mechanical intervals");instruction.setMinLines(2);panel.addView(instruction);
            TextView note=new TextView(context);panel.addView(note);
            ScrollView scroll=new ScrollView(context);scroll.addView(panel);
            AlertDialog edit=new AlertDialog.Builder(context).setTitle("Protected spatial trajectory correction").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Correct",null).create();
            final int[] version={0},observed={-1,-1};
            final Runnable inspect=()->{
                final int a,z;
                try{a=Integer.parseInt(first.getText().toString())-1;z=Integer.parseInt(last.getText().toString());if(a<0||a>=z||z>count)throw new NumberFormatException();}
                catch(NumberFormatException e){note.setText("Choose an actual bounded mechanical interval.");return;}
                final int ticket=++version[0];observed[0]=-1;observe.setEnabled(false);clock.setText("Reading exact native clock boundaries…");
                worker.execute(()->{try{
                    JSONObject left=new JSONObject(file.request(pin(handle,"nativeRetainedSpatialAnimationCorrection").put("operation","intervals").put("object",handle.getString("object")).put("after",a).put("limit",1).toString()));
                    JSONObject right=a==z-1?left:new JSONObject(file.request(pin(handle,"nativeRetainedSpatialAnimationCorrection").put("operation","intervals").put("object",handle.getString("object")).put("after",z-1).put("limit",1).toString()));
                    for(JSONObject page:new JSONObject[]{left,right})if(!offer.getString("namespace").equals(page.getString("namespace"))||!offer.getString("revision").equals(page.getString("revision"))||!offer.getString("object").equals(page.getString("object"))||page.getInt("intervalCount")!=count)throw new IOException("Mechanical clock source changed.");
                    JSONObject begin=left.getJSONArray("rows").getJSONObject(0),end=right.getJSONArray("rows").getJSONObject(0);
                    if(begin.getInt("index")!=a||end.getInt("index")!=z-1)throw new IOException("Actual mechanical interval differs.");
                    String text="First interval: "+begin.getJSONObject("clock")+"\nLast interval: "+end.getJSONObject("clock");
                    ui.post(()->{if(open&&edit.isShowing()&&ticket==version[0]){observed[0]=a;observed[1]=z;clock.setText(text);observe.setEnabled(true);note.setText("");}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()&&ticket==version[0]){observe.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            };
            observe.setOnClickListener(v->inspect.run());edit.setOnDismissListener(d->version[0]++);
            edit.setOnShowListener(d->{inspect.run();edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                final int a,z;
                try{a=Integer.parseInt(first.getText().toString())-1;z=Integer.parseInt(last.getText().toString());if(a<0||a>=z||z>count)throw new NumberFormatException();}
                catch(NumberFormatException e){note.setText("Choose an actual mechanical interval.");return;}
                String requested=instruction.getText().toString().trim();
                if(observed[0]!=a||observed[1]!=z||requested.isEmpty()){note.setText("Read these exact interval clocks and describe the intended change.");return;}
                JSONObject choice=choices.optJSONObject(producer.getSelectedItemPosition());if(choice==null)return;
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);observe.setEnabled(false);edit.setCancelable(false);
                worker.execute(()->{try{
                    JSONObject q=pin(handle,"nativeRetainedSpatialAnimationCorrection").put("operation","invoke").put("object",handle.getString("object"))
                        .put("productionObject",choice.getString("object")).put("action",choice.getString("action")).put("firstStep",a).put("lastStepExclusive",z).put("instruction",requested);
                    if(original.optJSONObject("taskCheckpoint")!=null)q.put("sourceTask",original.getJSONObject("taskCheckpoint"));
                    JSONObject result=new JSONObject(file.request(q.toString()));
                    if(result.optJSONObject("correction")==null||!handle.getString("object").equals(result.getJSONObject("correction").optString("source")))throw new IOException("No actual scoped trajectory correction admitted.");
                    boolean durable="asterion.action-task/1".equals(result.optString("protocol"));
                    if("task".equals(choice.optString("execution"))!=durable||durable&&result.optJSONObject("task")==null||!durable&&result.optJSONObject("spatialCorrectionEvidence")==null)throw new IOException("Actual correction execution or verification differs.");
                    JSONObject comparison=new JSONObject().put("previousResult",original).put("currentResult",result);
                    ui.post(()->{edit.dismiss();if(open){close();if(durable)startVariation.accept(result,original);else openCorrection.accept(comparison);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.setCancelable(true);edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);observe.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            });});edit.show();
        }
        void correctAnimation(){
            if(!open||animationCorrection==null||!animationCorrection.optBoolean("available")||currentHandle==null)return;
            pause();final JSONObject offer=animationCorrection,handle=currentHandle,original=exactResult(handle);
            if(original==null){failure.report(new IOException("The exact producing result is unavailable."));return;}
            final int width=offer.optInt("width"),height=offer.optInt("height"),frames=offer.optInt("frameCount");
            JSONArray choices=offer.optJSONArray("choices");if(width<=0||height<=0||frames<=0||choices==null||choices.length()==0)return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText(offer.optBoolean("motionBound")?"Inspect an actual frame and select its region and frame interval. The owned Motion solver checks original laws, exact unaffected samples and cut states.":"Inspect an actual native frame, tap two corners to select its region, and choose the affected frame interval. Earlier protected pixels remain protected.");panel.addView(guidance);
            java.util.function.BiFunction<String,Integer,EditText> number=(label,value)->{TextView t=new TextView(context);t.setText(label);panel.addView(t);EditText e=new EditText(context);e.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);e.setText(String.valueOf(value));e.setContentDescription(label);panel.addView(e);return e;};
            EditText frameIndex=number.apply("Preview frame (1-based)",1);
            Button inspect=action("Inspect exact frame",()->{});panel.addView(inspect);
            ImageView image=new ImageView(context);image.setScaleType(ImageView.ScaleType.FIT_CENTER);image.setContentDescription("Actual retained native frame for region selection");
            panel.addView(image,new LinearLayout.LayoutParams(-1,Math.round(220*context.getResources().getDisplayMetrics().density)));
            TextView note=new TextView(context);panel.addView(note);
            EditText first=number.apply("First affected frame",1),last=number.apply("Last affected frame (inclusive)",1);
            EditText[] boundaries={number.apply("Left pixel boundary",0),number.apply("Top pixel boundary",0),number.apply("Right boundary (exclusive)",width),number.apply("Bottom boundary (exclusive)",height)};
            final LinearLayout targetPanel=new LinearLayout(context);targetPanel.setOrientation(1);panel.addView(targetPanel);
            final JSONArray kinematicTargets=new JSONArray();
            Spinner producer=new Spinner(context);ArrayList<String> labels=new ArrayList<>();for(int i=0;i<choices.length();i++)labels.add(choices.optJSONObject(i).optString("title","Animation producer"));
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));panel.addView(producer);
            EditText instruction=new EditText(context);instruction.setHint("Precise change to the selected frames and region");instruction.setMinLines(2);panel.addView(instruction);
            ScrollView scroll=new ScrollView(context);scroll.addView(panel);
            final AlertDialog edit=new AlertDialog.Builder(context).setTitle("Protected animation correction").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Correct",null).create();
            final Bitmap[] bitmap={null};final int[] ticket={0},corner={-1,-1};
            final boolean[] loaded={false},selected={false};
            final boolean[] updating={false};
            final int[] pointGeneration={0};
            if(offer.optBoolean("kinematicSupported")){
                TextView heading=new TextView(context);heading.setText(offer.optBoolean("targetsRequired")?"Required native Motion point targets":"Optional native Motion point targets");targetPanel.addView(heading);
                TextView targetNote=new TextView(context);targetNote.setText("Choose a non-anchor point from an actual solved sample strictly inside the frame cuts.");targetPanel.addView(targetNote);
                Spinner point=new Spinner(context);targetPanel.addView(point);
                final ArrayList<JSONObject> actualPoints=new ArrayList<>();final int[] pointFrame={-1},nextPage={0};
                final EditText[] values=new EditText[5];String[] valueLabels={"Target x (px)","Target y (px)","Target velocity x (px/s)","Target velocity y (px/s)","Positive soft weight"};
                for(int i=0;i<values.length;i++){
                    TextView label=new TextView(context);label.setText(valueLabels[i]);targetPanel.addView(label);
                    EditText value=new EditText(context);value.setInputType(android.text.InputType.TYPE_CLASS_NUMBER|android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL|android.text.InputType.TYPE_NUMBER_FLAG_SIGNED);
                    value.setContentDescription(valueLabels[i]);targetPanel.addView(value);values[i]=value;
                }
                point.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                    public void onItemSelected(AdapterView<?> parent,View view,int index,long id){
                        if(index<0||index>=actualPoints.size())return;
                        JSONObject row=actualPoints.get(index);
                        try{JSONArray position=row.getJSONArray("position"),velocity=row.getJSONArray("velocity");
                            for(int k=0;k<2;k++){values[k].setText(position.getString(k));values[k+2].setText(velocity.getString(k));}
                            values[4].setText("");JSONObject actuator=row.optJSONObject("actuator");
                            targetNote.setText("Actual "+row.getString("region")+" point "+row.getInt("point")+" at frame "+(row.getInt("frame")+1)+". "+(actuator==null?"Native solver enforces authored numeric bounds.":"Enrolled actuator: "+actuator.optDouble("maximumForce")+" "+actuator.optString("forceUnit")+"; tolerances "+actuator.optDouble("positionTolerance")+" px / "+actuator.optDouble("velocityTolerance")+" px/s."));
                        }catch(Exception e){targetNote.setText(String.valueOf(e.getMessage()));}
                    }
                    public void onNothingSelected(AdapterView<?> parent){}
                });
                Button readPoints=action("Read actual points for preview frame",()->{}),morePoints=action("Next actual point page",()->{});
                targetPanel.addView(readPoints);targetPanel.addView(morePoints);
                java.util.function.IntConsumer loadPoints=after->{
                    final int frameNumber;
                    try{frameNumber=Integer.parseInt(frameIndex.getText().toString())-1;if(frameNumber<0||frameNumber>=frames)throw new NumberFormatException();}
                    catch(NumberFormatException e){targetNote.setText("Choose an actual frame.");return;}
                    if(after!=0&&pointFrame[0]!=frameNumber){targetNote.setText("Frame changed; read first point page again.");return;}
                    final int g=++pointGeneration[0];actualPoints.clear();point.setAdapter(null);readPoints.setEnabled(false);morePoints.setEnabled(false);targetNote.setText("Reading actual solved Motion points…");
                    worker.execute(()->{try{
                        JSONObject page=new JSONObject(file.request(pin(handle,"nativeRetainedAnimationCorrection").put("operation","points").put("object",handle.getString("object")).put("frame",frameNumber).put("after",after).put("limit",32).toString()));
                        if(!handle.getString("namespace").equals(page.getString("namespace"))||!handle.getString("revision").equals(page.getString("revision"))||!handle.getString("object").equals(page.getString("object"))||page.getInt("frame")!=frameNumber)throw new IOException("Actual point authority changed.");
                        JSONArray points=page.getJSONArray("points");ArrayList<JSONObject> rows=new ArrayList<>();ArrayList<String> names=new ArrayList<>();
                        for(int i=0;i<points.length();i++){JSONObject row=points.getJSONObject(i);if(!row.optBoolean("anchor")&&row.optBoolean("selectable",true)){rows.add(row);names.add(row.getString("region")+" / point "+row.getInt("point"));}}
                        ui.post(()->{if(open&&edit.isShowing()&&g==pointGeneration[0]){actualPoints.addAll(rows);pointFrame[0]=frameNumber;nextPage[0]=page.optInt("next",-1);
                            point.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,names));readPoints.setEnabled(true);morePoints.setEnabled(nextPage[0]>=0);
                            if(rows.isEmpty())targetNote.setText("No selectable soft point in this page. Authored anchors remain protected.");}});
                    }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()&&g==pointGeneration[0]){readPoints.setEnabled(true);morePoints.setEnabled(false);targetNote.setText(String.valueOf(e.getMessage()));}});}});
                };
                readPoints.setOnClickListener(v->loadPoints.accept(0));morePoints.setOnClickListener(v->{if(nextPage[0]>=0)loadPoints.accept(nextPage[0]);});
                TextView targetSummary=new TextView(context);targetPanel.addView(targetSummary);
                Runnable describeTargets=()->{StringBuilder lines=new StringBuilder();for(int i=0;i<kinematicTargets.length();i++){JSONObject row=kinematicTargets.optJSONObject(i);lines.append(row.optString("region")).append(" / point ").append(row.optInt("point")).append(" / frame ").append(row.optInt("frame")+1).append(" → ").append(row.optJSONArray("position")).append("\n");}targetSummary.setText(lines.toString());};
                targetPanel.addView(action("Add actual point target",()->{
                    try{
                        int index=point.getSelectedItemPosition(),f=Integer.parseInt(frameIndex.getText().toString())-1,a=Integer.parseInt(first.getText().toString())-1,z=Integer.parseInt(last.getText().toString());
                        if(index<0||index>=actualPoints.size()||pointFrame[0]!=f||f<=a||f>=z||kinematicTargets.length()>=64)throw new IOException("Inspect a non-anchor point strictly inside the selected frame cuts.");
                        JSONObject row=actualPoints.get(index);double[] n=new double[5];for(int i=0;i<n.length;i++){n[i]=Double.parseDouble(values[i].getText().toString());if(!Double.isFinite(n[i]))throw new IOException("Use finite native coordinates and weight.");}
                        if(n[4]<=0)throw new IOException("Enter a positive soft target weight.");
                        for(int i=0;i<kinematicTargets.length();i++){JSONObject old=kinematicTargets.getJSONObject(i);if(old.getInt("frame")==f&&old.getInt("point")==row.getInt("point")&&old.getString("region").equals(row.getString("region")))throw new IOException("This native point and frame already has a target.");}
                        kinematicTargets.put(new JSONObject().put("region",row.getString("region")).put("point",row.getInt("point")).put("frame",f).put("position",new JSONArray().put(n[0]).put(n[1])).put("velocity",new JSONArray().put(n[2]).put(n[3])).put("weight",n[4]));
                        describeTargets.run();
                    }catch(Exception e){targetNote.setText(String.valueOf(e.getMessage()));}
                }));
                targetPanel.addView(action("Remove last target",()->{if(kinematicTargets.length()>0)kinematicTargets.remove(kinematicTargets.length()-1);describeTargets.run();}));
                morePoints.setEnabled(false);
            }
            for(EditText boundary:boundaries)boundary.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                public void onTextChanged(CharSequence s,int start,int before,int count){if(!updating[0])selected[0]=true;}
                public void afterTextChanged(android.text.Editable e){}
            });
            image.setOnTouchListener((v,event)->{if(!loaded[0]||bitmap[0]==null||event.getAction()!=MotionEvent.ACTION_UP)return true;
                double scale=Math.min((double)image.getWidth()/bitmap[0].getWidth(),(double)image.getHeight()/bitmap[0].getHeight());if(scale<=0)return true;
                double px=(event.getX()-(image.getWidth()-bitmap[0].getWidth()*scale)/2)/(bitmap[0].getWidth()*scale),py=(event.getY()-(image.getHeight()-bitmap[0].getHeight()*scale)/2)/(bitmap[0].getHeight()*scale);
                if(px<0||px>=1||py<0||py>=1)return true;
                int x=(int)Math.floor(px*width),y=(int)Math.floor(py*height);
                if(corner[0]<0){corner[0]=x;corner[1]=y;note.setText("First corner: "+x+", "+y+". Tap the opposite corner.");}
                else{int[] r={Math.min(x,corner[0]),Math.min(y,corner[1]),Math.max(x,corner[0])+1,Math.max(y,corner[1])+1};updating[0]=true;for(int i=0;i<4;i++)boundaries[i].setText(String.valueOf(r[i]));updating[0]=false;corner[0]=-1;selected[0]=true;note.setText("Selected native rectangle: "+Arrays.toString(r));}return true;
            });
            Runnable preview=()->{
                final int index;try{index=Integer.parseInt(frameIndex.getText().toString())-1;if(index<0||index>=frames)throw new NumberFormatException();}
                catch(NumberFormatException e){frameIndex.setError("Choose an actual frame");return;}
                final int g=++ticket[0];loaded[0]=false;corner[0]=-1;inspect.setEnabled(false);note.setText("Reading exact native frame…");
                worker.execute(()->{try{
                    JSONObject p=new JSONObject(file.request(pin(handle,"nativeRetainedAnimationCorrection").put("operation","preview").put("object",handle.getString("object")).put("frame",index).put("maxEdge",192).toString()));
                    JSONArray extent=p.getJSONArray("sourceExtent"),pixels=p.getJSONArray("argb");int w=p.getInt("width"),h=p.getInt("height");
                    if(!handle.getString("namespace").equals(p.getString("namespace"))||!handle.getString("revision").equals(p.getString("revision"))||!handle.getString("object").equals(p.getString("object"))||p.getInt("frame")!=index||extent.getInt(0)!=width||extent.getInt(1)!=height||w<=0||h<=0||w>256||h>256||pixels.length()!=w*h)throw new IOException("Native frame identity or extent changed.");
                    int[] data=new int[w*h];for(int i=0;i<data.length;i++)data[i]=(int)pixels.getLong(i);Bitmap next=Bitmap.createBitmap(data,w,h,Bitmap.Config.ARGB_8888);
                    ui.post(()->{if(open&&edit.isShowing()&&g==ticket[0]){image.setImageBitmap(next);if(bitmap[0]!=null)bitmap[0].recycle();bitmap[0]=next;loaded[0]=true;inspect.setEnabled(true);note.setText("Native sample preview: frame "+(index+1)+" of "+frames+". Select two corners.");}else next.recycle();});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()&&g==ticket[0]){inspect.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            };
            inspect.setOnClickListener(v->preview.run());
            edit.setOnDismissListener(d->{ticket[0]++;pointGeneration[0]++;image.setImageDrawable(null);if(bitmap[0]!=null)bitmap[0].recycle();});
            edit.setOnShowListener(d->{preview.run();edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                final int a,z;final JSONArray rect=new JSONArray();
                try{a=Integer.parseInt(first.getText().toString())-1;z=Integer.parseInt(last.getText().toString());int[] r=new int[4];for(int i=0;i<4;i++)r[i]=Integer.parseInt(boundaries[i].getText().toString());
                    if(a<0||a>=z||z>frames||r[0]<0||r[1]<0||r[0]>=r[2]||r[1]>=r[3]||r[2]>width||r[3]>height)throw new NumberFormatException();for(int x:r)rect.put(x);
                }catch(NumberFormatException e){note.setText("Choose an exact bounded frame interval and region.");return;}
                if(offer.optBoolean("targetsRequired")&&kinematicTargets.length()==0){note.setText("Select at least one actual eligible Motion target in this interval.");return;}
                for(int i=0;i<kinematicTargets.length();i++){int f=kinematicTargets.optJSONObject(i).optInt("frame",-1);if(f<=a||f>=z){note.setText("All native point targets must remain strictly inside the frame cuts.");return;}}
                String requested=instruction.getText().toString().trim();if(!loaded[0]||!selected[0]||requested.isEmpty()){note.setText("Inspect a frame, select a region and describe the precise change.");return;}
                JSONObject choice=choices.optJSONObject(producer.getSelectedItemPosition());if(choice==null)return;
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);inspect.setEnabled(false);edit.setCancelable(false);
                worker.execute(()->{try{
                    JSONObject q=pin(handle,"nativeRetainedAnimationCorrection").put("operation","invoke").put("object",handle.getString("object")).put("productionObject",choice.getString("object")).put("action",choice.getString("action")).put("firstFrame",a).put("lastFrameExclusive",z).put("rect",rect).put("instruction",requested).put("kinematicTargets",kinematicTargets);
                    if(original.optJSONObject("taskCheckpoint")!=null)q.put("sourceTask",original.getJSONObject("taskCheckpoint"));
                    JSONObject result=new JSONObject(file.request(q.toString()));boolean durable="asterion.action-task/1".equals(result.optString("protocol"));
                    if(result.optJSONObject("correction")==null||!handle.getString("object").equals(result.getJSONObject("correction").optString("source"))||
                        durable!="task".equals(choice.optString("execution"))||durable&&result.optJSONObject("task")==null||!durable&&result.optJSONObject("animationCorrectionEvidence")==null)throw new IOException("No actual scoped Animation correction execution or owned verification returned.");
                    JSONObject comparison=new JSONObject().put("previousResult",original).put("currentResult",result);ui.post(()->{edit.dismiss();if(open){close();if(durable)startVariation.accept(result,original);else openCorrection.accept(comparison);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.setCancelable(true);edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);edit.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);inspect.setEnabled(true);note.setText(String.valueOf(e.getMessage()));}});}});
            });});edit.show();
        }
        void correctStructure(){
            if(!open||structural==null||!structural.optBoolean("available")||currentHandle==null)return;
            pause();final JSONObject offer=structural,handle=currentHandle,original=exactResult(handle);
            if(original==null){failure.report(new IOException("The exact producing result is unavailable."));return;}
            final JSONArray features=offer.optJSONArray("features"),actions=offer.optJSONArray("actions");
            if(features==null||features.length()==0||actions==null||actions.length()==0)return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Choose an actual compatible retained alternative for one native feature. All other construction state remains protected.");panel.addView(guidance);
            Spinner feature=new Spinner(context),alternate=new Spinner(context),producer=new Spinner(context);
            ArrayList<String> names=new ArrayList<>(),producers=new ArrayList<>();
            int chosenFeature=0;for(int i=0;i<features.length();i++){
                JSONObject row=features.optJSONObject(i);names.add(row.optString("label")+" · "+row.optString("feature"));
                if(nativeTarget!=null&&row.optString("feature").equals(nativeTarget.optString("feature")))chosenFeature=i;
            }
            for(int i=0;i<actions.length();i++)producers.add(actions.optJSONObject(i).optString("title","Native drawing producer"));
            feature.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,names));
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,producers));
            ImageView alternativeImage=new ImageView(context);alternativeImage.setScaleType(ImageView.ScaleType.FIT_CENTER);alternativeImage.setContentDescription("Actual retained alternative");
            TextView note=new TextView(context);
            final int[] previewGeneration={0};final Bitmap[] previewBitmap={null};
            Runnable refresh=()->{
                JSONObject row=features.optJSONObject(feature.getSelectedItemPosition());if(row==null)return;
                JSONArray alternatives=row.optJSONArray("alternatives");ArrayList<String> labels=new ArrayList<>();
                for(int i=0;alternatives!=null&&i<alternatives.length();i++){JSONObject a=alternatives.optJSONObject(i);labels.add(a.optString("title",a.optString("object"))+" · "+a.optInt("changedParameterCount")+" native changes");}
                alternate.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));
            };
            feature.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int position,long id){refresh.run();}
                public void onNothingSelected(AdapterView<?> parent){}
            });
            alternate.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int position,long id){
                    JSONObject row=features.optJSONObject(feature.getSelectedItemPosition());if(row==null)return;
                    JSONObject choice=row.optJSONArray("alternatives").optJSONObject(position);if(choice==null)return;
                    note.setText(choice.optInt("changedParameterCount")+" exclusively bound native changes");final int g=++previewGeneration[0];
                    worker.execute(()->{try{
                        JSONObject q=pin(handle,"derivativeSelect").put("object",choice.getString("object"));
                        int[] pixels=file.objectFrame(q.toString(),W,H);
                        Bitmap bitmap=Bitmap.createBitmap(pixels,W,H,Bitmap.Config.ARGB_8888);
                        ui.post(()->{if(open&&g==previewGeneration[0]){alternativeImage.setImageBitmap(bitmap);if(previewBitmap[0]!=null)previewBitmap[0].recycle();previewBitmap[0]=bitmap;note.setText(choice.optInt("changedParameterCount")+" exclusively bound native changes · "+choice.optString("title",choice.optString("object")));}else bitmap.recycle();});
                    }catch(Exception e){ui.post(()->{if(open&&g==previewGeneration[0])failure.report(e);});}});
                }
                public void onNothingSelected(AdapterView<?> parent){}
            });
            panel.addView(feature);panel.addView(alternate);panel.addView(producer);panel.addView(alternativeImage,new LinearLayout.LayoutParams(-1,Math.round(160*context.getResources().getDisplayMetrics().density)));panel.addView(note);
            feature.setSelection(chosenFeature);refresh.run();
            AlertDialog edit=new AlertDialog.Builder(context).setTitle("Protected structural correction").setView(panel).setNegativeButton("Cancel",null).setPositiveButton("Correct",null).create();
            edit.setOnDismissListener(d->{previewGeneration[0]++;alternativeImage.setImageDrawable(null);if(previewBitmap[0]!=null)previewBitmap[0].recycle();});
            edit.setOnShowListener(d->edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                JSONObject row=features.optJSONObject(feature.getSelectedItemPosition());if(row==null)return;
                JSONObject choice=row.optJSONArray("alternatives").optJSONObject(alternate.getSelectedItemPosition()),action=actions.optJSONObject(producer.getSelectedItemPosition());if(choice==null||action==null)return;
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                worker.execute(()->{try{
                    JSONObject q=pin(handle,"nativeStructuralCorrection").put("operation","invoke").put("object",handle.getString("object")).put("feature",row.getString("feature")).put("alternate",choice.getString("object")).put("productionObject",action.getString("object")).put("action",action.getString("action"));
                    JSONObject result=new JSONObject(file.request(q.toString()));
                    if(!"asterion.action-task/1".equals(result.optString("protocol"))||result.optJSONObject("task")==null||result.optJSONObject("correction")==null)throw new IOException("No actual durable structural correction admitted.");
                    ui.post(()->{edit.dismiss();if(open){close();startVariation.accept(result,original);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);failure.report(e);}});}});
            }));edit.show();
        }
        ArrayList<JSONObject> enlargements(){
            ArrayList<JSONObject> rows=new ArrayList<>();
            JSONArray choices=correction==null?null:correction.optJSONArray("choices");
            if(choices!=null)for(int i=0;i<choices.length();i++){
                JSONObject row=choices.optJSONObject(i);
                if(row!=null&&row.optJSONArray("enlargementTarget")!=null)rows.add(row);
            }
            return rows;
        }
        void enlargeRaster(){
            ArrayList<JSONObject> choices=enlargements();if(!open||choices.isEmpty())return;
            final JSONObject handle=currentHandle,offer=correction;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Reconstruct the whole image. New detail is inferred. The original stays available and remains the default until independent review.");panel.addView(guidance);
            Spinner producer=new Spinner(context);ArrayList<String> labels=new ArrayList<>();
            for(JSONObject row:choices){
                JSONArray target=row.optJSONArray("enlargementTarget");
                labels.add(row.optString("title")+" · "+target.optLong(0)+" × "+target.optLong(1));
            }
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));panel.addView(producer);
            EditText instruction=new EditText(context);instruction.setText("Reconstruct detail while preserving the original composition and identity.");panel.addView(instruction);
            AlertDialog edit=new AlertDialog.Builder(context).setTitle("Enlarge original").setView(panel).setNegativeButton("Cancel",null).setPositiveButton("Enlarge",null).create();
            edit.setOnShowListener(d->edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String requested=instruction.getText().toString().trim();
                if(requested.isEmpty()){instruction.setError("Specify the requested reconstruction");return;}
                if(!open||currentHandle!=handle||correction!=offer){edit.dismiss();return;}
                JSONObject choice=choices.get(producer.getSelectedItemPosition());
                JSONArray target=choice.optJSONArray("enlargementTarget");String grid=target.toString();
                if(grid.equals(restorationGrid)&&sameRetainedResult(restorationRaw,handle)&&restorationMembers.size()>=MAX_RESTORATION_ALTERNATIVES){
                    instruction.setError("Compare the six retained alternatives before creating more.");return;
                }
                final JSONObject retained=exactResult(handle),base;
                try{base=restorationComparisonBase(handle,retained==null?currentOutput:retained,grid);}
                catch(JSONException invalid){failure.report(invalid);return;}
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                worker.execute(()->{try{
                    JSONObject request=pin(handle,"nativeResultCorrection").put("operation","invoke").put("object",handle.getString("object"))
                        .put("productionObject",choice.getString("object")).put("action",choice.getString("action"))
                        .put("enlargeTo",target).put("instruction",requested);
                    JSONObject result=new JSONObject(file.request(request.toString())),receipt=result.getJSONObject("correction");
                    if(!"asterion.action-task/1".equals(result.optString("protocol"))||result.optJSONObject("task")==null||
                        !rasterRestoration(receipt)||!"native-proportional-raster-reconstruction".equals(receipt.optString("scope"))||
                        !exactRestorationArtifact(offer.getJSONObject("rawBaseline"),receipt.getJSONObject("rawBaseline"))||
                        !grid.equals(receipt.getJSONObject("comparisonGrid").getJSONArray("targetExtent").toString()))
                        throw new IOException("The reconstruction did not bind the exact original and enlarged extent.");
                    ui.post(()->{edit.dismiss();if(open){close();startVariation.accept(result,base);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);failure.report(e);}});}});
            }));edit.show();
        }
        void correctRegion(){
            if(!open||correction==null||!correction.optBoolean("available")||nativeTarget==null||nativeTarget.optJSONArray("point")==null)return;
            pause();
            final JSONObject descriptor=correction,handle=currentHandle;
            if("local".equals(restorationGrid)&&sameRetainedResult(restorationRaw,handle)&&restorationMembers.size()>=MAX_RESTORATION_ALTERNATIVES){
                failure.report(new IOException("This comparison already contains six retained alternatives. Compare these before opening a fresh comparison from the original."));
                return;
            }
            final JSONObject retainedBase=exactResult(handle),comparisonBase;
            try{comparisonBase=restorationComparisonBase(handle,retainedBase==null?currentOutput:retainedBase,"local");}
            catch(JSONException invalid){failure.report(invalid);return;}
            final JSONArray point=nativeTarget.optJSONArray("point");
            JSONArray choices=descriptor.optJSONArray("choices");if(choices==null||choices.length()==0)return;
            LinearLayout panel=new LinearLayout(context);panel.setOrientation(1);
            TextView guidance=new TextView(context);guidance.setText("Choose the correction radius. The enrolled visual intelligence can modify only selected native image samples; the original result remains unchanged.");panel.addView(guidance);
            Spinner producer=new Spinner(context);ArrayList<String> labels=new ArrayList<>();
            for(int i=0;i<choices.length();i++)labels.add(choices.optJSONObject(i).optString("title","Image producer"));
            producer.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));panel.addView(producer);
            TextView amount=new TextView(context);panel.addView(amount);SeekBar radius=new SeekBar(context);radius.setMax(99);radius.setProgress(9);panel.addView(radius);
            final double extent=Math.min(descriptor.optLong("width"),descriptor.optLong("height"));
            Runnable update=()->amount.setText("Radius: "+(radius.getProgress()+1)+"% of the shorter image edge");
            radius.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar bar,int progress,boolean user){update.run();}
                public void onStartTrackingTouch(SeekBar bar){}
                public void onStopTrackingTouch(SeekBar bar){}
            });update.run();
            final CheckBox preserveTransparency=new CheckBox(context);
            preserveTransparency.setText("Keep original transparency");preserveTransparency.setChecked(true);panel.addView(preserveTransparency);
            final EditText acquiredFeature=new EditText(context);
            acquiredFeature.setSingleLine(true);acquiredFeature.setHint("Narrow to a named feature (optional)");panel.addView(acquiredFeature);
            final LinearLayout gradeBox=new LinearLayout(context);gradeBox.setOrientation(1);panel.addView(gradeBox);
            final String[] gradeNames={"paintPercent","gain","contrast","saturation"};
            final String[] gradeLabels={"Generated paint (%)","Gain","Contrast","Saturation"};
            final int[] gradeMinimum={1,-100,-100,-100},gradeDefaults={100,0,0,0};
            final SeekBar[] sliders=new SeekBar[gradeNames.length];
            for(int i=0;i<sliders.length;i++){
                final int k=i;
                TextView caption=new TextView(context);gradeBox.addView(caption);
                SeekBar slider=new SeekBar(context);sliders[k]=slider;gradeBox.addView(slider);
                slider.setMax(100-gradeMinimum[k]);slider.setProgress(gradeDefaults[k]-gradeMinimum[k]);
                Runnable describe=()->{String value=gradeLabels[k]+": "+(slider.getProgress()+gradeMinimum[k]);
                    caption.setText(value);slider.setContentDescription(value);};
                slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                    public void onProgressChanged(SeekBar bar,int progress,boolean user){describe.run();}
                    public void onStartTrackingTouch(SeekBar bar){}
                    public void onStopTrackingTouch(SeekBar bar){}
                });describe.run();
            }
            Button resetGrade=new Button(context);resetGrade.setText("Reset paint adjustments");
            resetGrade.setOnClickListener(v->{for(int i=0;i<sliders.length;i++)sliders[i].setProgress(gradeDefaults[i]-gradeMinimum[i]);});
            gradeBox.addView(resetGrade);
            java.util.function.IntConsumer showTransparency=position->{
                JSONObject choice=choices.optJSONObject(position);
                preserveTransparency.setVisibility(choice!=null&&choice.optBoolean("supportsPreserveSourceAlpha")?View.VISIBLE:View.GONE);
                acquiredFeature.setVisibility(choice!=null&&choice.optBoolean("supportsAcquiredFeature")?View.VISIBLE:View.GONE);
                gradeBox.setVisibility(choice!=null&&choice.optBoolean("supportsLocalGrade")?View.VISIBLE:View.GONE);
            };
            producer.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
                public void onItemSelected(AdapterView<?> parent,View item,int position,long id){showTransparency.accept(position);}
                public void onNothingSelected(AdapterView<?> parent){showTransparency.accept(-1);}
            });
            showTransparency.accept(producer.getSelectedItemPosition());
            EditText instruction=new EditText(context);instruction.setHint("Precise change to the selected region");instruction.setMinLines(2);panel.addView(instruction);
            ScrollView scroll=new ScrollView(context);scroll.addView(panel);
            AlertDialog edit=new AlertDialog.Builder(context).setTitle("Localized correction").setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Correct",null).create();
            edit.setOnShowListener(d->edit.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String requested=instruction.getText().toString().trim();if(requested.isEmpty()){instruction.setError("Specify the precise change");return;}
                JSONObject choice=choices.optJSONObject(producer.getSelectedItemPosition());
                if(choice==null)return;
                final String feature=choice.optBoolean("supportsAcquiredFeature")?acquiredFeature.getText().toString().trim():"";
                if(feature.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>128){acquiredFeature.setError("Use a shorter feature name");return;}
                final boolean keepTransparency=preserveTransparency.isChecked();
                final int[] settings=gradeDefaults.clone();
                if(choice.optBoolean("supportsLocalGrade"))for(int i=0;i<settings.length;i++)settings[i]=sliders[i].getProgress()+gradeMinimum[i];
                final double pixels=Math.max(1.,extent*(radius.getProgress()+1)/100.);
                edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
                worker.execute(()->{try{
                    JSONObject request=pin(handle,"nativeResultCorrection").put("operation","invoke").put("object",handle.getString("object"))
                        .put("productionObject",choice.getString("object")).put("action",choice.getString("action"))
                        .put("point",point).put("radius",pixels).put("instruction",requested);
                    if(choice.optBoolean("supportsPreserveSourceAlpha"))request.put("preserveSourceAlpha",keepTransparency);
                    if(!feature.isEmpty())request.put("acquiredFeature",feature);
                    if(!Arrays.equals(settings,gradeDefaults)){
                        JSONObject grade=new JSONObject().put("schema","asterion.local-raster-grade/1");
                        for(int i=0;i<settings.length;i++)grade.put(gradeNames[i],settings[i]);
                        request.put("localGrade",grade);
                    }
                    JSONObject result=new JSONObject(file.request(request.toString()));
                    JSONObject receipt=result.optJSONObject("correction");
                    if(receipt==null||!feature.isEmpty()&&(!"acquired-feature".equals(receipt.optString("localization"))
                        ||!feature.equals(receipt.optString("acquiredFeature"))))
                        throw new IOException("The native operation did not confirm the requested correction scope.");
                    if(request.has("localGrade")!=receipt.has("localGrade"))throw new IOException("Unexpected paint adjustment scope.");
                    if(request.has("localGrade")){
                        JSONObject control=receipt.getJSONObject("localGrade");
                        if(!"asterion.local-raster-grade/1".equals(control.getString("schema"))||control.length()!=5)
                            throw new IOException("Invalid paint adjustment receipt.");
                        for(int i=0;i<settings.length;i++)if(control.getInt(gradeNames[i])!=settings[i])
                            throw new IOException("The native correction changed the selected paint adjustments.");
                    }
                    JSONObject comparison=new JSONObject().put("previousResult",comparisonBase).put("currentResult",result);
                    boolean durable="asterion.action-task/1".equals(result.optString("protocol"))&&result.optJSONObject("task")!=null;
                    if("task".equals(choice.optString("execution"))&&!durable)throw new IOException("No actual durable correction task was admitted.");
                    ui.post(()->{edit.dismiss();if(open){close();if(durable)startVariation.accept(result,comparisonBase);else openCorrection.accept(comparison);}});
                }catch(Exception e){ui.post(()->{if(open&&edit.isShowing()){edit.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);failure.report(e);}});}});
            }));edit.show();
        }
        void readText(){
            if(!open||presentation==null||!presentation.optBoolean("text")||currentHandle==null)return;
            pause();final JSONObject handle=currentHandle;final int g=++generation;
            worker.execute(()->{try{
                JSONObject q=pin(handle,"nativeText").put("operation","read").put("object",handle.getString("object")).put("open",true).put("maximumCharacters",8192);
                JSONObject text=new JSONObject(file.request(q.toString()));
                if(!"asterion.native-text/1".equals(text.optString("protocol"))||!handle.getString("object").equals(text.getString("object"))||
                    !handle.getString("namespace").equals(text.getString("namespace"))||!handle.getString("revision").equals(text.getString("revision")))throw new IOException("E_INTEGRITY: written result identity");
                for(String key:new String[]{"outputView","hostView"})if(handle.has(key))text.put(key,handle.get(key));
                ui.post(()->{if(open&&g==generation){close();openText.accept(text);}});
            }catch(Exception e){ui.post(()->{if(open&&g==generation)failure.report(e);});}});
        }
        void draw(){draw(true,()->{});}
        void draw(boolean primary,Runnable completed){
            if(!open||currentHandle==null||presentation==null||pixelDialog!=null){completed.run();return;}
            if(audible){wave.invalidate();if(primary)syncPeer(this,completed);else completed.run();return;}
            final JSONObject handle=currentHandle;final int g=++generation;final double y=yaw,p=pitch,z=zoom,start=clipStart;
            final int anim=animation;final long at=position;final boolean timed=playable&&!audible&&!mesh, isMesh=mesh;
            final JSONObject target=nativeTarget;final JSONArray selectedParts=isolation;final String displayMode=mode,axis=sectionAxis;
            final double depth=sectionPosition;final int texture=uvSet;final boolean looping=loop.isChecked();
            worker.execute(()->{try{
                JSONObject q=pin(handle,"derivativeSelect").put("object",handle.getString("object")).put("yaw",y).put("pitch",p).put("zoom",z);
                q.put("animation",isMesh&&anim>=0?anim:JSONObject.NULL);
                if(isMesh){
                    q.put("mode",displayMode).put("isolation",selectedParts).put("uvSet",texture).put("sectionAxis",axis).put("sectionPosition",depth)
                     .put("time",anim>=0?start+at/1000.:0.).put("loopAnimation",looping);
                    q.put("feature",target!=null&&!target.isNull("feature")&&target.has("feature")?target.get("feature"):JSONObject.NULL);
                }
                if(timed)file.request(pin(handle,"mediaSeek").put("object",handle.getString("object")).put("milliseconds",at).toString());
                int[] pixels=file.objectFrame(q.toString(),W,H);
                Bitmap bitmap=Bitmap.createBitmap(pixels,W,H,Bitmap.Config.ARGB_8888);
                ui.post(()->{
                    if(open&&g==generation){
                        clearFrame();frame=bitmap;displayedRequest=q;displayedGeneration=g;displayedTime=at;view.setImageBitmap(bitmap);
                        pickCoordinates.setVisibility(isMesh||presentation.optBoolean("image")?View.VISIBLE:View.GONE);
                        Runnable finish=()->{if(primary&&open&&g==generation&&playing==this&&!audible)ui.postDelayed(next,30);completed.run();};
                        if(primary)syncPeer(this,finish);else finish.run();
                    }else{bitmap.recycle();completed.run();}
                });
            }catch(Exception error){ui.post(()->{if(open&&g==generation){pause();detail.setText(String.valueOf(error.getMessage()));}completed.run();});}});
        }
    }
    private void prepareExport(JSONObject handle){
        worker.execute(()->{try{
            JSONObject q=pin(handle,"nativeExport").put("object",handle.getString("resource")).put("format","retained-artifact");
            JSONObject admitted=new JSONObject(file.request(q.toString()));
            for(String field:new String[]{"resource","namespace","revision","sha256","mime"})if(!handle.getString(field).equals(admitted.getString(field)))throw new IOException("E_INTEGRITY: retained export "+field+" differs");
            if(handle.getLong("size")!=admitted.getLong("size"))throw new IOException("E_INTEGRITY: retained export extent differs");
            ui.post(()->{
                if(!open)return;
                final boolean[] accepted={false};
                picker.choose(admitted.optString("mime","application/octet-stream"),admitted.optString("filename","native-output"),uri->ui.post(()->{
                    // A provider callback after this result pane was retired
                    // cannot start a new export. Already accepted exports can
                    // settle independently of selecting another representation.
                    if(!open||uri==null||accepted[0])return;
                    accepted[0]=true;
                    worker.execute(()->copyExport(handle,admitted,uri));
                }));
            });
        }catch(Exception error){ui.post(()->{if(open)failure.report(error);});}});
    }
    private void copyExport(JSONObject handle,JSONObject admitted,Uri uri){
        boolean opened=false;
        try{
            if(uri==null||!"content".equals(uri.getScheme()))throw new IOException("E_PERMISSION: a granted output destination is required");
            long size=admitted.getLong("size");String expected=admitted.getString("sha256"),resource=admitted.getString("resource");
            if(size<0||!expected.matches("[0-9a-f]{64}"))throw new IOException("E_INTEGRITY: exact export size and digest required");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(OutputStream out=context.getContentResolver().openOutputStream(uri,"wt")){
                if(out==null)throw new IOException("Destination unavailable");
                opened=true;
                for(long start=0;start<size;){
                    long end=start+Math.min(32768,size-start);
                    JSONObject packet=new JSONObject(file.request(pin(handle,"nativeResourceRead").put("id",resource)
                        .put("retention","export").put("start",start).put("end",end).toString()));
                    if(!resource.equals(packet.getString("resource"))||!expected.equals(packet.getString("sha256"))||
                        !handle.getString("namespace").equals(packet.getString("namespace"))||!handle.getString("revision").equals(packet.getString("revision"))||
                        packet.getLong("start")!=start||packet.getLong("end")!=end)throw new IOException("E_INTEGRITY: exact export window changed");
                    JSONArray bytes=packet.getJSONArray("bytes");if(bytes.length()!=end-start)throw new IOException("E_INTEGRITY: export window extent");
                    byte[] data=new byte[bytes.length()];for(int i=0;i<data.length;i++){int b=bytes.getInt(i);if(b<0||b>255)throw new IOException("E_INTEGRITY: export octet");data[i]=(byte)b;}
                    digest.update(data);out.write(data);start=end;
                }
            }
            if(!expected.equals(hex(digest.digest())))throw new IOException("E_INTEGRITY: retained export digest");
            try(InputStream in=context.getContentResolver().openInputStream(uri)){
                verifyExportDestination(in,size,expected);
            }
            ui.post(()->Toast.makeText(context,"Exported verified native artifact",Toast.LENGTH_SHORT).show());
        }catch(Exception error){
            final Exception reported=opened?new IOException("Export could not be verified. The chosen destination may contain incomplete or different bytes.",error):error;
            ui.post(()->failure.report(reported));
        }
    }

    /** Read no more than the independently pinned extent and a single EOF
     * probe. A nonprogressing provider must not trap the serialized UI worker. */
    static void verifyExportDestination(InputStream in,long size,String expected)throws IOException{
        if(in==null)throw new IOException("Cannot verify destination");
        if(size<0||expected==null||!expected.matches("[0-9a-f]{64}"))throw new IOException("E_INTEGRITY: exact export size and digest required");
        final MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}
        catch(java.security.NoSuchAlgorithmException error){throw new IOException("Cannot verify destination digest",error);}
        byte[] block=new byte[32768];long remaining=size;
        while(remaining>0){
            if(Thread.currentThread().isInterrupted())throw new IOException("E_CANCELLED: destination verification interrupted");
            int requested=(int)Math.min(remaining,block.length),actual=in.read(block,0,requested);
            if(actual==0)throw new IOException("E_UNAVAILABLE: export destination made no verification progress");
            if(actual<0||actual>requested)throw new IOException("E_INTEGRITY: destination extent");
            digest.update(block,0,actual);remaining-=actual;
        }
        if(Thread.currentThread().isInterrupted())throw new IOException("E_CANCELLED: destination verification interrupted");
        if(in.read()!=-1)throw new IOException("E_INTEGRITY: destination extent");
        if(!expected.equals(hex(digest.digest())))throw new IOException("E_INTEGRITY: destination bytes differ");
    }
    private static String hex(byte[] bytes){StringBuilder s=new StringBuilder();for(byte b:bytes)s.append(String.format(Locale.ROOT,"%02x",b&255));return s.toString();}
}
