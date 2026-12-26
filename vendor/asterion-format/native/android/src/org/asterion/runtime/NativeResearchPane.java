package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.widget.*;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import java.util.function.BiConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Owner-facing research inside the existing native document workspace.
 * Decisions are bound to the displayed proposal and exact durable sequence.
 * No generated thumbnail, search label or UI inference verifies an identity. */
final class NativeResearchPane implements AutoCloseable {
    private final View view;
    private final NativePackage file;
    private final ExecutorService worker;
    private final Consumer<Exception> failure;
    private final ResearchRunPointers pointers;
    private BiConsumer<JSONObject,Boolean> openApprovedCollection;
    private NativeResearchPopulationPane population;
    private final ArrayList<AlertDialog> reviewDialogs=new ArrayList<>();
    private AlertDialog dialog,launch;
    private LinearLayout body;
    private JSONObject state,scope;
    private int candidateIndex,portraitIndex;
    private volatile int displayGeneration;
    private volatile boolean closed;
    private boolean busy;
    private Bitmap displayed;
    private ImageView image;
    private String viewedHash,viewedReceipt;
    private Button includeChoice,supportChoice;
    private boolean previewPending;
    NativeResearchPane(View view,NativePackage file,ExecutorService worker,Consumer<Exception> failure){
        this.view=view;this.file=file;this.worker=worker;this.failure=failure;
        pointers=new ResearchRunPointers(view.getContext());
    }
    void bindApprovedCollection(BiConsumer<JSONObject,Boolean> next){openApprovedCollection=next;}
    private Context context(){return view.getContext();}
    private LinearLayout column(){LinearLayout layout=new LinearLayout(context());layout.setOrientation(1);return layout;}
    private TextView text(LinearLayout layout,String value){TextView t=new TextView(context());t.setText(value);t.setTextIsSelectable(true);layout.addView(t);return t;}
    private Button button(LinearLayout layout,String label,Runnable action){Button b=new Button(context());b.setAllCaps(false);b.setText(label);b.setOnClickListener(v->action.run());layout.addView(b);return b;}
    private EditText field(LinearLayout layout,String hint){EditText e=new EditText(context());e.setSingleLine(true);e.setHint(hint);layout.addView(e);return e;}
    private static JSONArray rows(JSONObject value,String name){JSONArray a=value==null?null:value.optJSONArray(name);return a==null?new JSONArray():a;}
    private static JSONObject obj(JSONObject value,String name){JSONObject o=value==null?null:value.optJSONObject(name);return o==null?new JSONObject():o;}
    private static JSONObject copy(JSONObject value)throws Exception{return new JSONObject(value.toString());}
    private void error(Exception e){if(!closed)failure.accept(e);}
    private JSONObject request(JSONObject request)throws Exception{
        if(scope==null||!file.hasResearchWorkspace())throw new IOException("E_AUTHORITY: exact research opening capability required");
        request.put("namespace",scope.getString("namespace")).put("consumerRevision",scope.getString("revision"));
        JSONObject result=new JSONObject(file.request(request.put("method","nativeResearch").toString()));
        if(!matchesReport(result,scope)||!request.getString("run").equals(result.optString("run"))||
            result.optLong("sequence",-1)<request.optLong("expectedSequence",-1))
            throw new IOException("E_INTEGRITY: exact native research result");
        return result;
    }
    private JSONObject capability()throws Exception{
        JSONObject actual=new JSONObject(file.request("{\"method\":\"capabilities\"}")).getJSONObject("research");
        if(!file.hasResearchWorkspace()||!"asterion.research-view/1".equals(actual.optString("protocol"))||!actual.optBoolean("available"))
            throw new IOException("E_AUTHORITY: actual E09 research and host opening grant required");
        return actual;
    }
    private boolean sameScope(JSONObject actual,JSONObject expected){
        return expected!=null&&"asterion.research-view/1".equals(expected.optString("protocol"))&&expected.optBoolean("available")
            &&actual.optString("namespace").equals(expected.optString("namespace"))&&actual.optString("revision").equals(expected.optString("revision"));
    }
    static boolean matchesReport(JSONObject actual,JSONObject grant){
        return actual!=null&&grant!=null&&"asterion.native-research/1".equals(actual.optString("protocol"))&&
            "asterion.research-view/1".equals(grant.optString("protocol"))&&grant.optBoolean("available")&&
            ResearchRunPointers.validRun(actual.optString("run"))&&actual.optLong("sequence",-1)>=0&&
            !grant.optString("namespace").isEmpty()&&!grant.optString("revision").isEmpty()&&
            grant.optString("namespace").equals(actual.optString("producer"))&&
            grant.optString("revision").equals(actual.optString("producerRevision"));
    }
    private String pointerScope()throws Exception{
        return ResearchRunPointers.scope(scope.getString("namespace"),scope.getString("revision"));
    }
    static boolean pendingOriginalRecovery(JSONObject report){
        return rows(report,"sourceRecovery").length()!=0;
    }
    private boolean reviewAllowed(){
        return scope!=null&&scope.optBoolean("ownerSubmission")&&state!=null&&"review".equals(state.optString("phase"))&&
            !state.optBoolean("recoveryRequiresReplan")&&!pendingOriginalRecovery(state);
    }
    void open(){open(null);}
    void reopen(String run){
        if(closed||busy)return;
        if(!ResearchRunPointers.validRun(run)){error(new IOException("E_IDENTITY: exact retained research run required"));return;}
        busy=true;
        worker.execute(()->{try{
            JSONObject actual=capability();
            view.post(()->{busy=false;if(closed)return;scope=actual;start(null,null,null,run);});
        }catch(Exception e){view.post(()->{busy=false;error(e);});}});
    }
    void open(JSONObject requested){
        if(closed||busy)return;busy=true;
        worker.execute(()->{try{
            JSONObject actual=capability();
            if(requested!=null&&!sameScope(actual,requested))throw new IOException("E_STALE: contextual research receiver changed");
            view.post(()->{busy=false;if(closed)return;scope=actual;launchForm();});
        }catch(Exception e){view.post(()->{busy=false;error(e);});}});
    }
    private void launchForm(){
        if(population!=null){population.close();population=null;}
        retireChoices();if(launch!=null)launch.dismiss();if(dialog!=null)dialog.dismiss();
        LinearLayout form=column();EditText ref=field(form,"Series title or exact SE identifier"),locale=field(form,"Research language/locale");
        locale.setText(java.util.Locale.getDefault().toLanguageTag());EditText resume=field(form,"Existing research run ID (to reopen)");
        text(form,"Research suggestions do not establish canonical or operational Knowledge. Owner review and admission remain separately authorized.");
        ScrollView scroll=new ScrollView(context());scroll.addView(form);
        AlertDialog chooser=new AlertDialog.Builder(context()).setTitle("Series and Character research").setView(scroll)
            .setPositiveButton("Add series",null).setNeutralButton("Update Characters",null).setNegativeButton("Reopen run",null).create();
        launch=chooser;chooser.setOnDismissListener(d->{if(launch==chooser)launch=null;});
        if(scope.optBoolean("populationResearch")&&scope.optLong("maximumPopulationSeries")>0)
            button(form,"Research Characters across Series",()->{
                if(closed||busy||launch!=chooser||!chooser.isShowing())return;
                chooser.dismiss();
                population=new NativeResearchPopulationPane(view,file,worker,scope,pointers,this::error,this::show);
                population.open(locale.getText().toString().trim());
            });
        try {
            List<String> recent=pointers.recent(pointerScope());
            if(!recent.isEmpty()){
                button(form,"Resume most recent research",()->{
                    if(closed||busy||launch!=chooser||!chooser.isShowing())return;
                    chooser.dismiss();start(null,null,null,recent.get(0));
                });
                if(recent.size()>1)button(form,"Other recent runs",()->{
                    if(closed||busy||launch!=chooser||!chooser.isShowing())return;
                    String[] labels=new String[recent.size()-1];
                    for(int i=1;i<recent.size();i++){
                        String id=recent.get(i);labels[i-1]="Run "+id.substring(Math.max(0,id.length()-12));
                    }
                    track(new AlertDialog.Builder(context()).setTitle("Resume a recent research run").setItems(labels,(d,i)->{
                        if(closed||busy||launch!=chooser||!chooser.isShowing())return;
                        chooser.dismiss();start(null,null,null,recent.get(i+1));
                    }).setNegativeButton("Cancel",null).create());
                });
            }
        } catch(Exception error){error(error);}
        chooser.setOnShowListener(d->{
            chooser.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                String reference=ref.getText().toString().trim(),language=locale.getText().toString().trim();
                if(reference.isEmpty()||language.isEmpty()){ref.setError("Actual reference and evidence language are required");return;}
                chooser.dismiss();start("add-series",reference,language,null);
            });
            chooser.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{
                String reference=ref.getText().toString().trim(),language=locale.getText().toString().trim();
                if(reference.isEmpty()||language.isEmpty()){ref.setError("Exact existing SE and evidence language are required");return;}
                chooser.dismiss();start("update-characters",reference,language,null);
            });
            chooser.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->{
                String retained=resume.getText().toString().trim();
                if(retained.isEmpty()){resume.setError("Enter the actual retained research run ID");return;}
                chooser.dismiss();start(null,null,null,retained);
            });
        });chooser.show();
    }
    private void start(String mode,String reference,String locale,String retained){
        if(busy||closed)return;
        final String run=retained==null?"research-"+UUID.randomUUID():retained;
        if(!ResearchRunPointers.validRun(run)){error(new IOException("E_IDENTITY: enter an exact retained research run ID"));return;}
        busy=true;
        worker.execute(()->{try{
            final String key=pointerScope();
            JSONObject q=new JSONObject().put("run",run).put("operation",retained==null?"start":"inspect");
            if(retained==null){
                // Save the pointer first: a process exit after native durable
                // publication but before its response must not strand the run.
                pointers.remember(key,run);
                q.put("mode",mode).put("reference",reference).put("locale",locale);
                if("update-characters".equals(mode))q.put("series",reference);
            }
            JSONObject actual=request(q);
            Exception navigationWarning=null;
            if(retained!=null)try{pointers.remember(key,run);}catch(IOException error){navigationWarning=error;}
            final Exception warning=navigationWarning;
            view.post(()->{busy=false;show(actual);if(warning!=null)error(warning);});
        }catch(Exception e){view.post(()->{busy=false;error(e);if(!closed)launchForm();});}});
    }
    void show(JSONObject actual){
        if(closed)return;
        if(!"asterion.native-research/1".equals(actual.optString("protocol"))||actual.optString("run").isEmpty()||actual.optLong("sequence",-1)<0){error(new IOException("E_INTEGRITY: exact native research report required"));return;}
        if(scope==null){if(busy)return;busy=true;worker.execute(()->{try{JSONObject grant=capability();view.post(()->{busy=false;if(closed)return;scope=grant;show(actual);});}catch(Exception e){view.post(()->{busy=false;error(e);});}});return;}
        if(!matchesReport(actual,scope)){error(new IOException("E_STALE: research report belongs to another producer revision"));return;}
        retireChoices();if(launch!=null)launch.dismiss();if(dialog!=null)dialog.dismiss();state=actual;candidateIndex=0;portraitIndex=0;
        ScrollView scroll=new ScrollView(context());body=column();scroll.addView(body);
        dialog=new AlertDialog.Builder(context()).setTitle("Native research and owner selection").setView(scroll).setNegativeButton("Close",null).create();
        final AlertDialog current=dialog;
        current.setOnDismissListener(d->{if(dialog==current){displayGeneration++;retireChoices();clearImage();dialog=null;body=null;}});current.show();render();
    }
    private void clearImage(){viewedHash=null;viewedReceipt=null;includeChoice=null;supportChoice=null;previewPending=false;if(image!=null)image.setImageDrawable(null);image=null;if(displayed!=null){displayed=null;ForeignMemory.collect();}}
    // A native checkpoint may already have advanced before the host transport
    // or its response failed. Read back once; never replay a mutating request.
    private JSONObject readBack(JSONObject checkpoint,int generation,boolean freezeProposal,Exception failure){
        if(closed||generation!=displayGeneration)return checkpoint;
        try{
            JSONObject restored=request(new JSONObject().put("operation","inspect").put("run",checkpoint.getString("run"))
                .put("expectedSequence",checkpoint.getLong("sequence")));
            if(!freezeProposal||checkpoint.optString("proposalDigest").equals(restored.optString("proposalDigest")))return restored;
        }catch(Exception readError){if(failure!=readError)failure.addSuppressed(readError);}
        return checkpoint;
    }
    private void send(String operation,JSONObject fields){
        if(closed||busy||state==null)return;
        if(("select".equals(operation)||"placement".equals(operation)||"submit".equals(operation))&&!reviewAllowed()){error(new IOException("E_AUTHORITY: owner review is not currently authorized"));return;}
        if("admit".equals(operation)&&(scope==null||!scope.optBoolean("canonicalAdmission"))){error(new IOException("E_AUTHORITY: canonical admission is not currently authorized"));return;}
        final JSONObject q;
        try{q=fields==null?new JSONObject():copy(fields);q.put("operation",operation).put("run",state.getString("run"))
            .put("expectedSequence",state.getLong("sequence")).put("proposalDigest",state.opt("proposalDigest"));}
        catch(Exception e){error(e);return;}
        final AlertDialog current=dialog;final JSONObject checkpoint=state;
        busy=true;render();final int generation=displayGeneration;
        worker.execute(()->{try{
            JSONObject actual=request(q);
            view.post(()->{busy=false;if(closed||dialog!=current||!current.isShowing()||generation!=displayGeneration)return;state=actual;render();});
        }catch(Exception e){
            final JSONObject observed="inspect".equals(operation)?checkpoint:readBack(checkpoint,generation,false,e);
            view.post(()->{busy=false;if(closed||dialog!=current||!current.isShowing()||generation!=displayGeneration)return;
                state=observed;render();error(e);});
        }});
    }
    private static boolean canContinueAdmission(JSONObject result){
        String phase=result.optString("phase");
        return "submitted".equals(phase)||"approved".equals(phase)||"admitting".equals(phase);
    }
    private static boolean blockedAdmission(JSONObject result){
        JSONObject admission=obj(result,"admission");
        if(!admission.isNull("blocked"))return true;
        JSONObject pending=obj(admission,"pending");
        if(pending.optJSONObject("externalRequest")==null)return false;
        // The native/host adapter already used its one authorized attempt.
        // Leave unavailable or externally pending work durably resumable.
        JSONObject body=obj(obj(pending,"externalReceipt"),"body");
        JSONObject receipt=body.optJSONObject("receipt");
        return receipt==null||"pending".equals(receipt.optString("state"));
    }
    private void continueApprovedAdmission(){
        if(closed||busy||dialog==null||state==null||scope==null||!scope.optBoolean("canonicalAdmission")||
            !canContinueAdmission(state)||!matchesReport(state,scope))return;
        final JSONObject checkpoint=state;final AlertDialog active=dialog;
        final String run=checkpoint.optString("run"),proposal=checkpoint.optString("proposalDigest");
        if(!proposal.matches("[0-9a-f]{64}")){error(new IOException("E_INTEGRITY: exact reviewed proposal pin required"));return;}
        // render() retires the prior owner choices and advances the generation.
        // Fence the worker to the newly rendered busy view, not the retired one.
        busy=true;render();final int generation=displayGeneration;
        worker.execute(()->{
            JSONObject latest=checkpoint;Exception failure=null;
            long deadline=android.os.SystemClock.elapsedRealtime()+8000;
            try{
                for(int step=0;step<8&&android.os.SystemClock.elapsedRealtime()<deadline&&!closed&&generation==displayGeneration;step++){
                    long sequence=latest.getLong("sequence");
                    JSONObject accepted=request(new JSONObject().put("operation","admit").put("run",run)
                        .put("expectedSequence",sequence).put("proposalDigest",proposal));
                    if(!proposal.equals(accepted.optString("proposalDigest"))||accepted.getLong("sequence")<=sequence)
                        throw new IOException("E_CONFLICT: the exact signed admission checkpoint changed");
                    latest=accepted;
                    if(!canContinueAdmission(latest)||blockedAdmission(latest))break;
                }
            }catch(Exception e){failure=e;latest=readBack(latest,generation,true,e);}
            final JSONObject observed=latest;final Exception stopped=failure;
            view.post(()->{busy=false;if(closed||dialog!=active||!active.isShowing()||generation!=displayGeneration)return;
                state=observed;render();if(stopped!=null)error(stopped);});
        });
    }
    private Button action(String title,Runnable run){Button b=button(body,title,run);b.setEnabled(!busy);return b;}
    private void track(AlertDialog child){
        reviewDialogs.add(child);child.setOnDismissListener(d->reviewDialogs.remove(child));child.show();
    }
    private void retireChoices(){
        for(AlertDialog child:new ArrayList<>(reviewDialogs))child.dismiss();
        reviewDialogs.clear();
    }
    static boolean sameCheckpoint(JSONObject before,JSONObject after,int opened,int displayed){
        return before!=null&&after!=null&&opened==displayed&&before.optLong("sequence",-1)>=0&&
            before.optLong("sequence",-1)==after.optLong("sequence",-2)&&
            before.optString("run").equals(after.optString("run"))&&
            before.optString("proposalDigest").equals(after.optString("proposalDigest"));
    }
    private boolean currentChoice(AlertDialog previous,JSONObject checkpoint,int generation){
        return !closed&&!busy&&previous!=null&&dialog==previous&&previous.isShowing()&&
            sameCheckpoint(checkpoint,state,generation,displayGeneration);
    }
    private void conflict(){error(new IOException("E_CONFLICT: inspect the current native checkpoint again"));}
    private void confirm(String title,String message,Runnable run){
        final AlertDialog previous=dialog;final JSONObject checkpoint=state;final int generation=displayGeneration;
        track(new AlertDialog.Builder(context()).setTitle(title).setMessage(message).setPositiveButton("Confirm",(d,w)->{
            if(currentChoice(previous,checkpoint,generation))run.run();else conflict();
        }).setNegativeButton("Cancel",null).create());
    }
    private void render(){
        displayGeneration++;retireChoices();clearImage();if(body==null)return;body.removeAllViews();
        String phase=state.optString("phase");text(body,"Run "+state.optString("run")+" · "+phase+" · "+state.optLong("sequence"));
        text(body,obj(state,"objective").optString("reference"));
        text(body,"Research and selection do not themselves establish operational Knowledge.");
        if(state.optBoolean("boundedFrontierExhausted"))text(body,"Bounded investigation frontier exhausted; this is not proof of complete research.");
        if(!state.isNull("boundedStop"))text(body,String.valueOf(state.opt("boundedStop")));
        if("awaiting-host".equals(phase))text(body,"Authenticated discovery/acquisition receipt is pending.");
        if(state.optBoolean("identityGroupingReviewRequired"))text(body,"This older proposal requires a fresh identity review. Prior choices and originals are retained without moving them to a different Character.");
        else if(state.optBoolean("recoveryRequiresReplan"))text(body,"Original source recovery requires replanning before owner review.");
        if(state.optBoolean("constructionQueueRenewalRequired"))text(body,"Construction queue source authority must be renewed.");
        if(rows(state,"sourceRecovery").length()>0)text(body,"Retained original source recovery: "+rows(state,"sourceRecovery"));
        if(rows(state,"withdrawnSelections").length()>0)text(body,"Withdrawn selections: "+rows(state,"withdrawnSelections"));
        if(!state.isNull("admission")){
            JSONObject admission=obj(state,"admission");text(body,"Canonical outcome: local write "+state.optBoolean("canonicalWrite")+" · external write "+state.optBoolean("externalCanonicalWrite"));
            if(!admission.isNull("blocked"))text(body,"Canonical admission blocked: "+admission.opt("blocked"));
            JSONObject series=obj(admission,"series");if(series.has("canonicalId"))text(body,series.optString("canonicalId")+" · "+series.optString("canonicalName"));
            text(body,obj(admission,"characters").length()+" actual Character admission records; operational construction remains separate.");
        }
        if(busy){text(body,"Working on the next bounded native stage.");button(body,"Interrupt stage",file::cancel);return;}
        if("review".equals(phase)&&pendingOriginalRecovery(state)){
            text(body,"Restore the retained originals before reviewing portraits or changing the roster.");
            action("Restore original source evidence",()->send("advance",null));
            action("Refresh",()->send("inspect",null));
            return;
        }
        if("review".equals(phase)){
            JSONObject proposal=obj(state,"proposal");JSONArray candidates=rows(proposal,"candidates");
            if(candidates.length()>0){
                candidateIndex=Math.min(candidateIndex,candidates.length()-1);
                JSONObject candidate=candidates.optJSONObject(candidateIndex);JSONArray portraits=rows(candidate,"portraits");
                portraitIndex=Math.min(portraitIndex,Math.max(0,portraits.length()-1));
                JSONObject portrait=portraits.optJSONObject(portraitIndex);
                text(body,"Character "+(candidateIndex+1)+" of "+candidates.length());
                if(portrait!=null){
                    image=new ImageView(context());image.setAdjustViewBounds(true);image.setMaxHeight(640);body.addView(image,new LinearLayout.LayoutParams(-1,-2));
                    TextView visual=text(body,"Reading actual retained original…");
                    previewPending=true;preview(portrait,image,visual,displayGeneration);
                    text(body,"Original "+(portraitIndex+1)+" of "+portraits.length()+" · "+(portrait.optBoolean("identityVerified")?"native identity witness":"identity unverified"));
                    if(file.hasResearchCalibration())action("Prepare independent calibration case",()->calibrationCases(candidate,portrait));
                    if(portraits.length()>1){
                        action("Previous original",()->{portraitIndex=(portraitIndex+portraits.length()-1)%portraits.length();render();});
                        action("Next original",()->{portraitIndex=(portraitIndex+1)%portraits.length();render();});
                    }
                }else text(body,"No original portrait available. Visual identity is unresolved.");
                text(body,candidate.optString("name")+" · "+candidate.optString("classification","unresolved"));
                text(body,"Affiliations: "+candidate.opt("affiliations")+"\nContinuity: "+candidate.opt("continuity")+"\nIdentity: "+candidate.opt("identityConfidence"));
                text(body,"Owner decision: "+obj(state,"decisions").optString(candidate.optString("key"),"undecided"));
                if(candidate.optBoolean("previouslyExcluded"))text(body,"Previously excluded by the owner; current selection remains explicit.");
                // The exact original must finish loading (or fail
                // explicitly) before an inclusion choice becomes available.
                if(reviewAllowed()){
                    includeChoice=action("Include — choose identity",()->chooseIdentity(candidate,portrait));
                    includeChoice.setEnabled(!busy&&!previewPending);
                    JSONObject chosen=obj(obj(state,"identityChoices"),candidate.optString("key"));
                    if("include".equals(obj(state,"decisions").optString(candidate.optString("key")))){
                        JSONArray supporting=rows(chosen,"supportingPortraits");
                        text(body,"Reviewed construction references: "+(chosen.has("portraitInspection")?1:0)+" primary · "+supporting.length()+" additional");
                        if(portrait!=null){
                            String receipt=portrait.optString("receipt"),hash=obj(portrait,"source").optString("sha256");
                            boolean remove=hasSupportingReceipt(supporting,receipt);
                            boolean primary=hash.equals(chosen.optString("portraitSha256"));
                            if(!primary){
                                supportChoice=action(remove?"Remove this supporting original":"Add this original to Character evidence",
                                    ()->changeSupportingPortrait(candidate,portrait,chosen,remove));
                                supportChoice.setEnabled(!busy&&(remove||(!previewPending&&compatiblePortrait(candidate,portrait,chosen))));
                            }
                        }
                    }
                    action("Exclude",()->confirm("Exclude Character",candidate.optString("name"),()->select(candidate,"exclude",null)));
                    action("Undecided",()->select(candidate,"undecided",null));
                }
                action("Inspect source assertions and conflicts",()->inspectCandidateEvidence(candidate));
                action("Previous Character",()->{candidateIndex=(candidateIndex+candidates.length()-1)%candidates.length();portraitIndex=0;render();});
                action("Next Character",()->{candidateIndex=(candidateIndex+1)%candidates.length();portraitIndex=0;render();});
                action("Jump to roster page",()->chooseRosterPage(candidates,candidateIndex/8));
            }
            JSONArray stale=rows(state,"staleSelections");
            if(stale.length()>0){
                text(body,"Changed roster evidence requires renewed selection: "+stale.length());
                if(reviewAllowed())action("Withdraw a prior changed selection",()->{
                    ArrayList<String> keys=new ArrayList<>();for(int i=0;i<stale.length();i++)keys.add(stale.optString(i));
                    choose("Withdraw previous decision",keys,index->{try{select(new JSONObject().put("key",keys.get(index)),"undecided",null);}catch(Exception e){error(e);}});
                });
            }
            text(body,"Series placement: "+state.opt("placementDecision"));
            int seriesAssertions=rows(proposal,"sourceAssertions").length();
            int seriesUnresolved=rows(proposal,"unresolved").length();
            if(seriesAssertions>0||seriesUnresolved>0||rows(obj(proposal,"placement"),"relations").length()>0){
                text(body,"Series evidence: "+seriesAssertions+" attributed · "+seriesUnresolved+" unresolved");
                action("Inspect series evidence and conflicting titles",()->inspectSeriesEvidence(proposal));
            }
            if(reviewAllowed())action("Choose canonical series placement",this::placement);
            action("Continue investigation",()->send("continueResearch",null));
            if(reviewAllowed()){Button submit=action("Submit reviewed roster",()->confirm("Submit owner selection","Freeze only the reviewed decisions and placement. Undecided identities are not included.",()->send("submit",null)));submit.setEnabled(!state.isNull("placementDecision")&&rows(state,"staleSelections").length()==0);}
            if(state.optBoolean("identityGroupingReviewRequired"))action("Replan and review separate identities",()->send("advance",null));
            else if(state.optBoolean("recoveryRequiresReplan"))action("Restore original source evidence",()->send("advance",null));
        }else if("admitted".equals(phase)||"complete".equals(phase)){
            text(body,"Admission: "+state.opt("admission"));
            JSONObject completed=state.optJSONObject("observedOperativeCollection");
            if(completed!=null&&completed.optBoolean("approvedSubsetCompleteAtObservation"))
                text(body,"Approved native collection verified at K07 revision "+completed.optString("sweepRevision")+
                    " ("+completed.optLong("identities")+" Characters). This is a retained observation, not whole-population acceptance.");
            boolean hasQueue=rows(obj(obj(obj(state,"admission"),"constructionQueue"),"body"),"identities").length()>0;
            if(state.optBoolean("constructionQueueRenewalRequired")||("admitted".equals(phase)&&hasQueue))
                action("Restore or renew approved original grants",()->send("advance",null));
            if(!pendingOriginalRecovery(state)&&!state.optBoolean("constructionQueueRenewalRequired")&&"admitted".equals(phase)&&openApprovedCollection!=null&&hasQueue){
                action("Prepare approved Character collection",()->confirm("Prepare approved collection",
                    "Open only this finalized roster using the separate current construction and canonical collection grants. This does not start construction or publication.",
                    ()->prepareApprovedCollection(false)));
                action("Run approved Character collection",()->confirm("Run approved collection",
                    "Use the current grants to construct, independently review, and publish only the Characters in this already approved submission. Work starts in the foreground.",
                    ()->prepareApprovedCollection(true)));
            }
        }else if(canContinueAdmission(state)){
            text(body,"Signed owner selection retained. Canonical admission is a separate authorized operation.");
            if(scope!=null&&scope.optBoolean("canonicalAdmission"))action("Continue canonical admission",()->confirm("Continue canonical admission",
                "Apply only this already signed roster using the separate current K07 grants. The workflow stops if an original or host receipt is missing.",
                this::continueApprovedAdmission));
            action("Restore research evidence",()->send("advance",null));
        }else if(!"cancelled".equals(phase)){
            action("Advance research",()->send("advance",null));
            if("investigating".equals(phase)&&state.optJSONObject("proposal")!=null&&!state.optBoolean("recoveryRequiresReplan")&&!pendingOriginalRecovery(state))action("Review current proposal",()->send("review",null));
            if(!"submitted".equals(phase))action("Cancel research",()->confirm("Cancel research","Keep the durable history; cancel this unsubmitted investigation.",()->send("cancel",null)));
        }
        action("Refresh",()->send("inspect",null));
    }
    private void prepareApprovedCollection(boolean runNow){
        if(closed||busy||dialog==null||scope==null||state==null||!"admitted".equals(state.optString("phase"))||openApprovedCollection==null)return;
        final JSONObject checkpoint=state;final AlertDialog active=dialog;
        final String research=checkpoint.optString("run"),revision=scope.optString("revision"),namespace=scope.optString("namespace");
        if(!ResearchRunPointers.validRun(research)||!matchesReport(checkpoint,scope))return;
        busy=true;render();
        worker.execute(()->{
            try{
                String submission=checkpoint.getJSONObject("admission").getJSONObject("constructionQueue").getJSONObject("body").getString("submission");
                JSONObject identity=new JSONObject().put("namespace",namespace).put("revision",revision).put("researchRun",research);
                String collection="approved-"+NexusCorpusClient.sha256(identity).substring(0,40);
                JSONObject actual=NativeCollection.request(file,revision,collection,"start",new JSONObject().put("researchRun",research)
                    .put("expectedResearchSubmission",submission));
                if(!namespace.equals(actual.optString("producer"))||!revision.equals(actual.optString("producerRevision"))||
                    !collection.equals(actual.optString("run"))||!research.equals(actual.optString("approvedResearchRun")))
                    throw new IOException("E_INTEGRITY: prepared collection does not match the reviewed research run");
                view.post(()->{busy=false;if(closed||dialog!=active||!active.isShowing()||state!=checkpoint)return;
                    active.dismiss();openApprovedCollection.accept(actual,runNow);});
            }catch(Exception e){view.post(()->{busy=false;if(closed||dialog!=active||!active.isShowing())return;error(e);render();});}
        });
    }
    private static String evidenceEndpoint(JSONObject row,String side){
        String label=row.optString(side+"Label","");if(!label.isEmpty())return label;
        JSONObject endpoint=obj(row,side);
        switch(endpoint.optString("kind")){
            case "local-source-mention":return obj(endpoint,"anchor").optString("literal","Unresolved mention");
            case "exact-literal":case "pinned-typed-value":return endpoint.optString("value","Unresolved value");
            case "pinned-correspondence":case "proposed-correspondence":return endpoint.optString("id","Unresolved identity");
            default:return "Unresolved value";
        }
    }
    private static String evidenceRole(JSONObject row){
        String role=row.optString("role","Evidence");
        switch(role){
            case "roster":return "Series membership";
            case "alias":return "Alias";
            case "classification":return "Classification";
            case "portraitAttribution":return "Original attribution";
            case "identity":return "Identity";
            case "transformation":return "Transformation";
            case "affiliation":return "Affiliation";
            case "continuity":return "Continuity";
            case "biography":return "Biography";
            case "personality":return "Personality";
            case "species":return "Species or ancestry";
            case "occupation":return "Occupation";
            case "ability":return "Ability";
            case "relationship":return "Character relationship";
            default:return role;
        }
    }
    private void inspectSeriesEvidence(JSONObject proposal){
        JSONObject placement=obj(proposal,"placement");
        JSONArray[] groups={rows(proposal,"sourceAssertions"),rows(placement,"relations"),rows(proposal,"unresolved")};
        String[] titles={"Attributed series assertions","Investigated series relationships","Unresolved series assertions (not applied)"};
        ArrayList<String> labels=new ArrayList<>();ArrayList<Integer> available=new ArrayList<>();
        for(int i=0;i<groups.length;i++){
            if(groups[i].length()==0)continue;
            available.add(i);labels.add(titles[i]+" ("+groups[i].length()+")");
        }
        choose("Series evidence",labels,index->{
            int group=available.get(index);inspectEvidencePage(titles[group],groups[group],0);
        });
    }
    private void inspectCandidateEvidence(JSONObject candidate){
        String[] keys={"identityFacts","evidence","unresolved","unboundIdentityEvidence","portraitAttributions","portraitAttributionConflicts"};
        String[] titles={"Character biography and identity facts","Attributed assertions","Conflicting assertions","Unbound identity claims (not applied)","Original attributions","Conflicting original attributions"};
        ArrayList<String> labels=new ArrayList<>();ArrayList<Integer> available=new ArrayList<>();
        for(int i=0;i<keys.length;i++){
            int count=rows(candidate,keys[i]).length();if(count==0)continue;
            labels.add(titles[i]+" ("+count+")");available.add(i);
        }
        if(available.isEmpty()){
            track(new AlertDialog.Builder(context()).setTitle("Retained evidence").setMessage("No attributed evidence is retained for this proposal.")
                .setPositiveButton("Close",null).create());return;
        }
        choose(candidate.optString("name")+" · evidence",labels,index->{int group=available.get(index);
            inspectEvidencePage(titles[group],rows(candidate,keys[group]),0);});
    }
    private void inspectEvidencePage(String title,JSONArray evidence,int first){
        final int size=12, count=evidence.length();
        ArrayList<String> labels=new ArrayList<>();ArrayList<Integer> selected=new ArrayList<>();
        if(first>0){labels.add("Previous page");selected.add(-1);}
        for(int i=first;i<Math.min(first+size,count);i++){
            JSONObject row=evidence.optJSONObject(i);if(row==null)continue;
            labels.add(evidenceRole(row)+": "+evidenceEndpoint(row,"subject")+" → "+evidenceEndpoint(row,"object"));selected.add(i);
        }
        if(first+size<count){labels.add("Next page");selected.add(-2);}
        choose(title+" · "+(first+1)+"–"+Math.min(first+size,count)+" of "+count,labels,index->{
            int item=selected.get(index);
            if(item==-1){inspectEvidencePage(title,evidence,Math.max(0,first-size));return;}
            if(item==-2){inspectEvidencePage(title,evidence,first+size);return;}
            JSONObject row=evidence.optJSONObject(item);if(row==null)return;
            LinearLayout details=column();
            text(details,evidenceRole(row));text(details,evidenceEndpoint(row,"subject")+" → "+evidenceEndpoint(row,"object"));
            text(details,"Evidence state: "+("unresolved-title-only".equals(row.optString("seriesBinding"))?
                (row.optBoolean("contested")?"Title-only and conflicting, not applied":"Title-only series claim, not applied"):
                "unresolved-name-only".equals(row.optString("identityBinding"))?
                (row.optBoolean("contested")?"Unbound and conflicting, not applied":"Unbound identity, not applied"):
                row.optBoolean("contested")?"Conflicting":"Attributed source assertion"));
            JSONObject assertion=obj(row,"sourceAssertion");
            text(details,"Source assertion: "+assertion.optString("commitment","Unspecified")+" · "+assertion.optString("polarity","Unspecified"));
            String hash=row.optString("sourceSha256","");if(!hash.isEmpty())text(details,"Exact source SHA-256\n"+hash);
            JSONObject anchor=obj(row,"anchor");
            if(anchor.has("startScalar")&&anchor.has("endScalar"))text(details,"Original assertion span: "+anchor.optLong("startScalar")+"–"+anchor.optLong("endScalar"));
            for(String side:new String[]{"subject","object"}){
                JSONObject endpoint=obj(row,side);
                if("pinned-correspondence".equals(endpoint.optString("kind"))){
                    text(details,side+" exact identity: "+endpoint.optString("namespace")+" · "+endpoint.optString("id"));
                }else if("local-source-mention".equals(endpoint.optString("kind"))){
                    JSONObject mention=obj(endpoint,"anchor");
                    if(mention.has("startScalar"))text(details,side+" original mention: "+mention.optLong("startScalar")+
                        (mention.has("endScalar")?"–"+mention.optLong("endScalar"):""));
                }
            }
            String reference=row.optString("exactReference","");if(!reference.isEmpty())text(details,"Exact original reference\n"+reference);
            String lineage=obj(row,"lineage").optString("status","");if(!lineage.isEmpty())text(details,"Independent lineage: "+lineage);
            ScrollView scroll=new ScrollView(context());scroll.addView(details);
            track(new AlertDialog.Builder(context()).setTitle("Source evidence").setView(scroll)
                .setPositiveButton("Back to evidence",(d,w)->inspectEvidencePage(title,evidence,first)).setNegativeButton("Close",null).create());
        });
    }
    private void chooseRosterPage(JSONArray candidates,int page){
        int pages=(candidates.length()+7)/8;ArrayList<String> labels=new ArrayList<>();
        for(int p=0;p<pages;p++)labels.add("Characters "+(p*8+1)+"–"+Math.min(candidates.length(),(p+1)*8));
        choose("Roster pages",labels,p->{
            ArrayList<String> entries=new ArrayList<>();int start=p*8;
            for(int i=start;i<Math.min(candidates.length(),start+8);i++){JSONObject row=candidates.optJSONObject(i);if(row==null){entries.add("Unavailable record");continue;}entries.add(row.optString("name")+" · "+row.optString("classification","unresolved")+" · "+obj(state,"decisions").optString(row.optString("key"),"undecided"));}
            choose("Select Character to inspect",entries,index->{candidateIndex=start+index;portraitIndex=0;render();});
        });
    }
    private void choose(String title,ArrayList<String> labels,Consumer<Integer> selection){
        if(labels.isEmpty()){error(new IOException("No actual supported alternatives"));return;}
        final AlertDialog previous=dialog;final JSONObject checkpoint=state;final int generation=displayGeneration;
        track(new AlertDialog.Builder(context()).setTitle(title).setItems(labels.toArray(new String[0]),(d,w)->{
            if(currentChoice(previous,checkpoint,generation))selection.accept(w);else conflict();
        }).setNegativeButton("Cancel",null).create());
    }
    private void select(JSONObject candidate,String decision,JSONObject choice){
        try{JSONObject q=new JSONObject().put("decision",decision).put("keys",new JSONArray().put(candidate.getString("key")));
            if(choice!=null)q.put("identityChoices",new JSONObject().put(candidate.getString("key"),choice));send("select",q);
        }catch(Exception e){error(e);}
    }
    private void calibrationCases(JSONObject candidate,JSONObject portrait){
        if(closed||busy||state==null||!file.hasResearchCalibration()||portrait==null)return;
        final JSONObject selected;
        try{selected=new JSONObject().put("run",state.getString("run")).put("expectedSequence",state.getLong("sequence"))
            .put("candidate",candidate.getString("key")).put("originalSha256",portrait.getJSONObject("source").getString("sha256"));}
        catch(Exception e){error(e);return;}
        final AlertDialog current=dialog;
        busy=true;render();
        worker.execute(()->{try{
            JSONObject cases=file.researchCalibrationCases(selected);
            JSONArray entries=cases.getJSONArray("cases");
            view.post(()->{
                busy=false;if(closed||dialog!=current||!current.isShowing())return;render();
                if(entries.length()==0){new AlertDialog.Builder(context()).setTitle("No retained calibration comparison")
                    .setMessage("An actual cross-original measured comparison with retained grounded regions is required. No label or prediction has been invented.")
                    .setPositiveButton("Close",null).show();return;}
                ArrayList<String> labels=new ArrayList<>();
                for(int i=0;i<entries.length();i++){
                    JSONObject row=entries.optJSONObject(i),pair=obj(row,"sourcePair");
                    String left=obj(pair,"left").optString("sha256"),right=obj(pair,"right").optString("sha256");
                    labels.add("Pair "+(i+1)+" · "+left.substring(0,Math.min(12,left.length()))+" / "+right.substring(0,Math.min(12,right.length())));
                }
                choose("Select exact measured original pair",labels,index->{
                    JSONObject row=entries.optJSONObject(index);if(row==null)return;
                    confirm("Separate calibration authorization","Transfer this retained unadjudicated comparison and prepare the independent original-pair review without supplying scores or a label. The trusted host must separately authorize both originals.",
                        ()->transferCalibration(selected,row));
                });
            });
        }catch(Exception e){view.post(()->{busy=false;if(closed||dialog!=current||!current.isShowing())return;error(e);render();});}});
    }
    private void transferCalibration(JSONObject selection,JSONObject row){
        if(closed||busy||state==null||dialog==null||!dialog.isShowing())return;
        final JSONObject selected;
        try{
            if(!state.getString("run").equals(selection.getString("run"))||state.getLong("sequence")!=selection.getLong("expectedSequence"))
                throw new IOException("E_CONFLICT: inspect the current original comparison again");
            selected=copy(selection).put("comparison",row.getString("comparison"));
        }catch(Exception e){error(e);return;}
        final AlertDialog current=dialog;
        busy=true;render();
        worker.execute(()->{try{
            file.transferResearchCalibration(selected);
            JSONObject actual=request(new JSONObject().put("run",selected.getString("run")).put("operation","inspect"));
            view.post(()->{busy=false;if(closed||dialog!=current||!current.isShowing())return;state=actual;render();
                new AlertDialog.Builder(context()).setTitle("Independent review required")
                    .setMessage("The measured prediction and score-free review material were transferred to their separate authorized sinks. Calibration is not accepted and no canonical identity was changed.")
                    .setPositiveButton("Close",null).show();});
        }catch(Exception e){
            JSONObject recovered=null;
            try{recovered=request(new JSONObject().put("run",selected.getString("run")).put("operation","inspect"));}catch(Exception ignored){}
            final JSONObject actual=recovered;
            view.post(()->{busy=false;if(closed||dialog!=current||!current.isShowing())return;if(actual!=null)state=actual;error(e);render();});
        }});
    }

    static boolean portraitMatchInScope(JSONObject objective,JSONObject entry){
        if(entry==null||!"active".equals(entry.optString("lifecycle")))return false;
        if(!"update-characters".equals(objective.optString("mode")))return true;
        String series=objective.optString("seriesScope");
        if(series.isEmpty())return false;
        if(series.equals(entry.optString("series_code")))return true;
        JSONArray links=rows(entry,"relationships");
        for(int i=0;i<links.length();i++){
            JSONObject target=obj(links.optJSONObject(i),"target");
            if("SE".equals(target.optString("canonicalNamespace"))&&series.equals(target.optString("canonicalId")))return true;
        }
        return false;
    }
    private boolean exactBootstrap(JSONObject candidate,JSONObject witness,JSONObject identity){
        JSONObject objective=obj(state,"objective"),anchor=obj(witness,"canonicalBootstrap");
        JSONArray alternatives=rows(obj(candidate,"canonicalMatches"),"entries");
        JSONObject entry=null;
        for(int i=0;i<alternatives.length();i++){
            JSONObject scoped=alternatives.optJSONObject(i);
            if(!portraitMatchInScope(objective,scoped))continue;
            if(entry!=null)return false;
            entry=scoped;
        }
        return entry!=null&&"update-characters".equals(objective.optString("mode"))&&
            "active".equals(entry.optString("lifecycle"))&&"unassociated".equals(entry.optString("associationStatus"))&&entry.isNull("character")&&
            anchor.optString("series").equals(objective.optString("seriesScope"))&&
            anchor.optString("canonicalId").equals(identity.optString("canonicalId"))&&
            anchor.optString("canonicalId").equals(entry.optString("canonicalId"))&&
            anchor.optString("entryDigest").equals(entry.optString("entryDigest"))&&
            anchor.optString("object").equals(entry.optString("object"));
    }
    private boolean compatiblePortrait(JSONObject candidate,JSONObject portrait,JSONObject choice){
        if(portrait==null)return false;
        JSONObject source=obj(portrait,"source");
        return source.optString("sha256").equals(viewedHash)&&portrait.optString("receipt").equals(viewedReceipt)&&
            matchesPortraitIdentity(candidate,portrait,choice);
    }
    private boolean matchesPortraitIdentity(JSONObject candidate,JSONObject portrait,JSONObject choice){
        if(portrait==null)return false;
        JSONObject witness=obj(portrait,"nativeIdentityWitness");
        boolean provisional="provisional-independent-reference".equals(witness.optString("verificationKind"))&&
            candidate.optString("key").equals(witness.optString("provisionalCandidate"))&&!witness.optBoolean("canonicalCharacterUsed",true)&&witness.isNull("identity");
        boolean existing="existing".equals(choice.optString("mode"));
        return portrait.optBoolean("identityVerified")&&witness.optBoolean("identityVerified")&&
            (existing?("independent-canonical-Character".equals(witness.optString("verificationKind"))&&
                choice.optString("canonicalId").equals(witness.optString("identity")))||(provisional&&exactBootstrap(candidate,witness,choice)):
                "new".equals(choice.optString("mode"))&&provisional&&witness.isNull("canonicalBootstrap"));
    }
    private static boolean hasSupportingReceipt(JSONArray supporting,String receipt){
        for(int i=0;i<supporting.length();i++){
            JSONObject row=supporting.optJSONObject(i);
            if(row!=null&&receipt.equals(row.optString("portraitReceipt")))return true;
        }
        return false;
    }
    private JSONObject portraitSelection(JSONObject portrait)throws Exception{
        JSONObject source=portrait.getJSONObject("source");
        return new JSONObject().put("portraitSha256",source.getString("sha256")).put("portraitReceipt",portrait.get("receipt"))
            .put("portraitInspection",new JSONObject().put("state","owner-attested-original-preview")
                .put("sha256",source.getString("sha256")).put("receipt",portrait.get("receipt")).put("resource",source.getJSONObject("resource")));
    }
    private void changeSupportingPortrait(JSONObject candidate,JSONObject portrait,JSONObject retained,boolean remove){
        try{
            JSONObject choice=copy(retained),source=portrait.getJSONObject("source");
            String receipt=portrait.getString("receipt"),hash=source.getString("sha256");
            JSONArray previous=rows(choice,"supportingPortraits"),next=new JSONArray();
            for(int i=0;i<previous.length();i++){
                JSONObject row=previous.getJSONObject(i);
                if(receipt.equals(row.optString("portraitReceipt"))){if(remove)continue;else return;}
                if(!remove&&hash.equals(row.optString("portraitSha256")))throw new IOException("This original's bytes are already in the reviewed evidence set.");
                next.put(row);
            }
            if(!remove){
                if(!compatiblePortrait(candidate,portrait,choice)||hash.equals(choice.optString("portraitSha256")))
                    throw new IOException("Inspect a distinct original independently verified for this exact Character first.");
                next.put(portraitSelection(portrait));
            }
            choice.put("supportingPortraits",next);
            select(candidate,"include",choice);
        }catch(Exception e){error(e);}
    }
    private void preserveReviewedReferences(JSONObject candidate,JSONObject choice)throws Exception{
        String key=candidate.getString("key");
        if(!"include".equals(obj(state,"decisions").optString(key)))return;
        JSONArray stale=rows(state,"staleSelections");
        for(int i=0;i<stale.length();i++)if(key.equals(stale.optString(i)))return;
        JSONObject previous=obj(obj(state,"identityChoices"),key);
        if(!choice.optString("mode").equals(previous.optString("mode"))||
            !choice.optString("canonicalId").equals(previous.optString("canonicalId"))||
            !choice.optString("distinctRoster").equals(previous.optString("distinctRoster")))return;
        JSONArray prior=rows(previous,"supportingPortraits"),portraits=rows(candidate,"portraits");
        JSONArray retained=new JSONArray();java.util.HashSet<String> roots=new java.util.HashSet<>();
        if(choice.has("portraitSha256"))roots.add(choice.getString("portraitSha256"));
        // The previous primary was already explicitly reviewed. Changing the
        // primary view must not discard that valid independent evidence.
        for(int i=-1;i<prior.length();i++){
            JSONObject pick=i<0?previous:prior.optJSONObject(i);
            if(pick==null||!pick.has("portraitInspection"))continue;
            String receipt=pick.optString("portraitReceipt"),hash=pick.optString("portraitSha256");
            if(hash.isEmpty()||receipt.isEmpty()||roots.contains(hash))continue;
            for(int n=0;n<portraits.length();n++){
                JSONObject original=portraits.optJSONObject(n);
                if(original==null||!receipt.equals(original.optString("receipt"))||
                    !hash.equals(obj(original,"source").optString("sha256"))||!matchesPortraitIdentity(candidate,original,choice))continue;
                JSONObject inspection=pick.getJSONObject("portraitInspection");
                if(!"owner-attested-original-preview".equals(inspection.optString("state"))||
                    !hash.equals(inspection.optString("sha256"))||!receipt.equals(inspection.optString("receipt")))continue;
                // Keep the original attestation, not a new preview claim.
                retained.put(new JSONObject().put("portraitSha256",hash).put("portraitReceipt",receipt).put("portraitInspection",inspection));
                roots.add(hash);break;
            }
        }
        if(retained.length()>0)choice.put("supportingPortraits",retained);
    }
    private void chooseIdentity(JSONObject candidate,JSONObject portrait){
        JSONArray matches=rows(obj(candidate,"canonicalMatches"),"entries");ArrayList<String> labels=new ArrayList<>();ArrayList<JSONObject> choices=new ArrayList<>();
        try{
            JSONObject objective=obj(state,"objective");
            for(int i=0;i<matches.length();i++){JSONObject match=matches.getJSONObject(i);if(!portraitMatchInScope(objective,match))continue;
                labels.add("Existing "+match.getString("canonicalId")+" · "+match.optString("canonicalName"));
                choices.add(new JSONObject().put("mode","existing").put("canonicalId",match.getString("canonicalId")));}
            boolean overlapping=!candidate.isNull("rosterNameOverlap");
            String fresh=matches.length()>0?"New Character, distinct from existing name matches":"New Character";
            labels.add(overlapping?fresh+" · separate from other same-name roster candidates":fresh);
            JSONObject create=new JSONObject().put("mode","new").put("distinctFromMatches",matches.length()>0);
            if(overlapping)create.put("distinctRoster",candidate.getString("rosterNameOverlap"));
            choices.add(create);
            choose("Select exact identity",labels,index->{try{
                JSONObject choice=choices.get(index);JSONObject source=obj(portrait,"source");
                boolean seen=portrait!=null&&source.optString("sha256").equals(viewedHash)&&portrait.optString("receipt").equals(viewedReceipt);
                boolean compatible=compatiblePortrait(candidate,portrait,choice);
                if(portrait!=null)choice.put("portraitSha256",source.getString("sha256")).put("portraitReceipt",portrait.get("receipt"));
                if(seen)choice.put("portraitInspection",new JSONObject().put("state","owner-attested-original-preview")
                    .put("sha256",source.getString("sha256")).put("receipt",portrait.get("receipt")).put("resource",source.getJSONObject("resource")));
                preserveReviewedReferences(candidate,choice);
                if(!compatible){choice.put("acknowledgeUnverifiedPortrait",true);
                    confirm("Unresolved visual evidence",candidate.optString("name")+" · "+labels.get(index)+"\nThis original is not independently verified for the chosen identity, or was not available to inspect. Inclusion does not verify it.",()->select(candidate,"include",choice));}
                else confirm("Include reviewed Character",candidate.optString("name")+" · "+labels.get(index),()->select(candidate,"include",choice));
            }catch(Exception e){error(e);}});
        }catch(Exception e){error(e);}
    }
    private void placement(){
        JSONObject proposal=obj(obj(state,"proposal"),"placement"),objective=obj(state,"objective");
        JSONArray matches=rows(obj(proposal,"canonicalMatches"),"entries"),names=rows(proposal,"names");ArrayList<String> labels=new ArrayList<>();ArrayList<JSONObject> choices=new ArrayList<>();
        try{
            if("update-characters".equals(objective.optString("mode"))){labels.add("Existing "+objective.getString("seriesScope"));choices.add(new JSONObject().put("mode","existing").put("canonicalId",objective.getString("seriesScope")));}
            else {
                for(int i=0;i<matches.length();i++){JSONObject m=matches.getJSONObject(i);if("retired".equals(m.optString("lifecycle")))continue;
                    labels.add("Existing "+m.getString("canonicalId")+" · "+m.optString("canonicalName"));choices.add(new JSONObject().put("mode","existing").put("canonicalId",m.getString("canonicalId")));}
                if("add-series".equals(objective.optString("mode"))||"character-subject".equals(objective.optString("mode")))
                    for(int i=0;i<names.length();i++){String name=names.getString(i);
                    labels.add("New distinct franchise root: "+name);choices.add(new JSONObject().put("mode","new-root").put("name",name).put("aliases",new JSONArray()).put("distinctFromMatches",matches.length()>0));
                    labels.add("New child series: "+name);choices.add(new JSONObject().put("mode","new-child").put("name",name).put("aliases",new JSONArray()).put("distinctFromMatches",matches.length()>0));}
            }
            if("character-subject".equals(objective.optString("mode"))&&labels.isEmpty())throw new IOException(
                "No supported series was found for this Character. Continue evidence research before choosing a placement.");
            choose("Canonical series placement",labels,i->{JSONObject c=choices.get(i);if("new-child".equals(c.optString("mode")))childPlacement(c,proposal);else if("new-root".equals(c.optString("mode")))reviewAliases(c,proposal);else confirm("Confirm placement",labels.get(i),()->place(c));});
        }catch(Exception e){error(e);}
    }
    private void childPlacement(JSONObject choice,JSONObject proposal){
        JSONArray related=rows(obj(proposal,"relatedCanonicalMatches"),"entries"),relations=rows(proposal,"relations");
        ArrayList<String> roots=new ArrayList<>();ArrayList<String> ids=new ArrayList<>();
        for(int i=0;i<related.length();i++){JSONObject r=related.optJSONObject(i);if(r==null||"retired".equals(r.optString("lifecycle")))continue;
            String id=r.optString("franchise");if(!id.isEmpty()&&!ids.contains(id)){ids.add(id);roots.add(id+" · via "+r.optString("canonicalName"));}}
        choose("Franchise root",roots,i->{ArrayList<String> labels=new ArrayList<>();ArrayList<Integer> indices=new ArrayList<>();
            for(int j=0;j<relations.length();j++){JSONObject relation=relations.optJSONObject(j);if(relation!=null&&!relation.optBoolean("contested")){labels.add(relation.optString("role")+" · "+relation.opt("subject")+" → "+relation.opt("object"));indices.add(j);}}
            choose("Actual supporting relationship",labels,j->{try{choice.put("parentId",ids.get(i)).put("relation",indices.get(j));
                reviewAliases(choice,proposal);}catch(Exception e){error(e);}});
        });
    }
    private void reviewAliases(JSONObject choice,JSONObject proposal){
        if(!reviewAllowed())return;
        LinearLayout pane=column();JSONArray names=rows(proposal,"names");ArrayList<CheckBox> boxes=new ArrayList<>();ArrayList<String> aliases=new ArrayList<>();
        for(int i=0;i<names.length();i++){String name=names.optString(i);if(name.isEmpty()||name.equals(choice.optString("name")))continue;
            CheckBox box=new CheckBox(context());box.setText("Admit investigated alias: "+name);pane.addView(box);boxes.add(box);aliases.add(name);}
        CheckBox distinct=new CheckBox(context());distinct.setText("Confirm distinct series despite existing alternatives");pane.addView(distinct);distinct.setVisibility(choice.optBoolean("distinctFromMatches")?View.VISIBLE:View.GONE);
        text(pane,"Investigated relationships: "+rows(proposal,"relations"));
        ScrollView scroll=new ScrollView(context());scroll.addView(pane);
        AlertDialog review=new AlertDialog.Builder(context()).setTitle("Confirm actual series placement").setView(scroll).setPositiveButton("Record placement",null).setNegativeButton("Back",null).create();
        final JSONObject checkpoint=state;final int generation=displayGeneration;final AlertDialog current=dialog;
        review.setOnShowListener(d->review.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{try{
            if(!currentChoice(current,checkpoint,generation)||!reviewAllowed())throw new IOException("E_CONFLICT: current roster changed");
            if(choice.optBoolean("distinctFromMatches")&&!distinct.isChecked()){distinct.setError("Explicitly confirm distinct series");return;}
            JSONArray selected=new JSONArray();for(int i=0;i<boxes.size();i++)if(boxes.get(i).isChecked())selected.put(aliases.get(i));
            choice.put("aliases",selected).put("distinctFromMatches",distinct.isChecked());review.dismiss();place(choice);
        }catch(Exception e){error(e);}}));track(review);
    }
    private void place(JSONObject choice){try{send("placement",new JSONObject().put("placement",choice));}catch(Exception e){error(e);}}
    /** Stream only the exact authorized original in small native range reads.
     * Decode bounds first and subsample before allocating a display bitmap. */
    private final class OriginalStream extends InputStream {
        final JSONObject source,handle;final long size;final int previewGeneration;long position;byte[] chunk=new byte[0];int offset;
        final java.security.MessageDigest digest=java.security.MessageDigest.getInstance("SHA-256");
        OriginalStream(JSONObject source,int generation)throws Exception{this.source=source;previewGeneration=generation;handle=source.getJSONObject("resource");size=source.getLong("bytes");
            boolean research=false;JSONArray purposes=source.getJSONArray("purposes");for(int i=0;i<purposes.length();i++)research|="research".equals(purposes.optString(i));
            if(!research||size<=0||size>32L*1024*1024||source.getLong("notBefore")>System.currentTimeMillis()/1000||source.getLong("expires")<=System.currentTimeMillis()/1000||
                !source.getString("mime").startsWith("image/")||!source.getString("sha256").matches("[0-9a-f]{64}"))throw new IOException("Original descriptor, size or rights do not permit this preview");
            JSONObject info=new JSONObject(file.request(copy(handle).put("method","nativeQuery").put("operation","resourceInfo").put("id",handle.getString("object")).toString())).getJSONObject("info");
            if(!source.getString("sha256").equals(info.optString("sha256"))||size!=info.optLong("size")||!source.getString("mime").equals(info.optString("mime")))throw new IOException("E_INTEGRITY: retained original descriptor changed");}
        private boolean refill()throws IOException{
            if(position>=size)return false;
            try{
                if(closed||previewGeneration!=displayGeneration||Thread.currentThread().isInterrupted())throw new IOException("Cancelled original inspection");
                if(source.getLong("notBefore")>System.currentTimeMillis()/1000||source.getLong("expires")<=System.currentTimeMillis()/1000)throw new IOException("Original access expired or is not current");
                long end=Math.min(size,position+32768);
                JSONObject q=copy(handle).put("method","nativeResourceRead").put("id",handle.getString("object")).put("start",position).put("end",end);
                JSONObject result=new JSONObject(file.request(q.toString()));
                if(!handle.getString("namespace").equals(result.optString("namespace"))||!handle.getString("revision").equals(result.optString("revision"))||
                    !handle.getString("object").equals(result.optString("resource"))||!source.getString("sha256").equals(result.optString("sha256"))||
                    result.getLong("start")!=position||result.getLong("end")!=end)throw new IOException("E_INTEGRITY: original range changed");
                Object raw=result.get("bytes");JSONArray bytes=raw instanceof JSONObject?((JSONObject)raw).getJSONArray("nativeBytes"):(JSONArray)raw;
                if(bytes.length()!=end-position)throw new IOException("E_INTEGRITY: incomplete original range");
                chunk=new byte[bytes.length()];for(int i=0;i<chunk.length;i++){int v=bytes.getInt(i);if(v<0||v>255)throw new IOException("Invalid byte");chunk[i]=(byte)v;}
                digest.update(chunk);position=end;offset=0;return true;
            }catch(IOException e){throw e;}catch(Exception e){throw new IOException("Original preview unavailable",e);}
        }
        void verifyComplete()throws IOException{
            while(position<size){if(Thread.currentThread().isInterrupted())throw new IOException("Cancelled original inspection");if(!refill())break;}
            byte[] actual=digest.digest();StringBuilder text=new StringBuilder(64);
            for(byte value:actual){int v=value&255;text.append(Character.forDigit(v>>>4,16)).append(Character.forDigit(v&15,16));}
            if(closed||previewGeneration!=displayGeneration||position!=size||!text.toString().equals(source.optString("sha256"))||source.optLong("notBefore")>System.currentTimeMillis()/1000||source.optLong("expires")<=System.currentTimeMillis()/1000)
                throw new IOException("E_INTEGRITY: displayed original did not match the complete retained source under current rights");
        }
        @Override public int read()throws IOException{if(offset==chunk.length&&!refill())return -1;return chunk[offset++]&255;}
        @Override public int read(byte[] out,int start,int length)throws IOException{
            if(length==0)return 0;if(offset==chunk.length&&!refill())return -1;
            int n=Math.min(length,chunk.length-offset);System.arraycopy(chunk,offset,out,start,n);offset+=n;return n;
        }
    }
    private void preview(JSONObject portrait,ImageView target,TextView status,int generation){
        worker.execute(()->{Bitmap bitmap=null;String problem=null;String hash=null;
            try(ForeignMemory.Lease transfer=ForeignMemory.reserve(4L*1024*1024)){
                if(closed||generation!=displayGeneration)return;
                JSONObject source=portrait.getJSONObject("source");hash=source.getString("sha256");
                BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;
                try(InputStream in=new OriginalStream(source,generation)){BitmapFactory.decodeStream(in,null,options);}
                if(options.outWidth<1||options.outHeight<1)throw new IOException("Original is not a decodable image");
                options.inSampleSize=1;while((long)Math.max(options.outWidth,options.outHeight)>768L*options.inSampleSize)options.inSampleSize*=2;
                options.inJustDecodeBounds=false;options.inPreferredConfig=Bitmap.Config.ARGB_8888;
                if(closed||generation!=displayGeneration)return;
                long bitmapBytes=ForeignMemory.frameBitmapBytes(1536,1536);
                ForeignMemory.Lease retained=ForeignMemory.reserve(bitmapBytes);
                try {
                    try(OriginalStream in=new OriginalStream(source,generation)){bitmap=BitmapFactory.decodeStream(in,null,options);in.verifyComplete();}
                    if(bitmap==null||bitmap.getWidth()>1536||bitmap.getHeight()>1536||bitmap.getAllocationByteCount()>bitmapBytes)throw new IOException("Bounded original preview unavailable");
                    ForeignMemory.track(bitmap,retained);retained=null;
                }finally{if(retained!=null)retained.close();}
            }catch(Exception e){problem=e.getMessage();if(bitmap!=null){bitmap.recycle();bitmap=null;}}
            final Bitmap result=bitmap;final String reason=problem,actualHash=hash;
            view.post(()->{if(closed||generation!=displayGeneration||dialog==null||!dialog.isShowing()){if(result!=null)result.recycle();return;}
                previewPending=false;if(includeChoice!=null)includeChoice.setEnabled(!busy);
                if(result!=null){displayed=result;target.setImageBitmap(result);viewedHash=actualHash;viewedReceipt=portrait.optString("receipt");status.setText("Actual original · "+actualHash);}
                else status.setText("Original unavailable for preview: "+reason);
                if(supportChoice!=null){
                    JSONArray candidates=rows(obj(state,"proposal"),"candidates");
                    JSONObject candidate=candidates.optJSONObject(candidateIndex);
                    if(candidate!=null){
                        JSONObject selected=obj(obj(state,"identityChoices"),candidate.optString("key"));
                        supportChoice.setEnabled(!busy&&(hasSupportingReceipt(rows(selected,"supportingPortraits"),portrait.optString("receipt"))||
                            compatiblePortrait(candidate,portrait,selected)));
                    }
                }});
        });
    }
    @Override public void close(){closed=true;displayGeneration++;retireChoices();if(launch!=null)launch.dismiss();if(dialog!=null)dialog.dismiss();
        if(population!=null){population.close();population=null;}clearImage();}
}
