package org.asterion.runtime;

import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.Closeable;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Collection controls inside the ordinary File Creator surface. Pages show
 * actual durable outcomes; no separate taxonomy application or media copy. */
final class NativeCollectionPane implements Closeable {
    private final View view;
    private final NativePackage file;
    private final ExecutorService worker;
    private final Consumer<Exception> failure;
    private final BiConsumer<JSONObject,BooleanSupplier> openFile;
    private Panel current;
    private boolean closed;
    NativeCollectionPane(View view,NativePackage file,ExecutorService worker,Consumer<Exception> failure,BiConsumer<JSONObject,BooleanSupplier> openFile){
        this.view=view;this.file=file;this.worker=worker;this.failure=failure;this.openFile=openFile;
    }
    void show(JSONObject actual,boolean run){
        if(closed)return;try{if(current!=null)current.dialog.dismiss();current=new Panel(actual);current.dialog.show();if(run)current.advance();}catch(Exception error){failure.accept(error);}
    }
    @Override public void close(){closed=true;if(current!=null){current.stop();current.dialog.dismiss();current=null;}}
    // A delayed callback from a stopped slice is never a new user request.
    static boolean foregroundContinuationCurrent(boolean live,boolean changingMode,boolean ended,
                                                 AtomicBoolean token,AtomicBoolean current){
        return live&&!changingMode&&!ended&&token==current&&!token.get();
    }
    private final class Panel {
        final String run,revision,namespace,approvedResearch;
        boolean recordingResearchOutcome=false,recordedResearchOutcome=false;
        final AlertDialog dialog;
        final TextView status,detail;
        final LinearLayout entries;
        final Button proceed,pause,cancel,more,background;
        volatile boolean active=true,running=false;
        // Only touched by the UI thread; a pending Pause/Cancel/Background
        // is not an invitation to resume a prior foreground slice.
        boolean changingMode=false;
        volatile AtomicBoolean stopped=new AtomicBoolean();
        Object after=JSONObject.NULL;
        JSONObject latest;
        Panel(JSONObject value)throws Exception{
            run=value.getString("run");revision=value.getString("producerRevision");namespace=value.getString("producer");latest=value;
            approvedResearch=value.isNull("approvedResearchRun")?"":value.optString("approvedResearchRun");
            LinearLayout layout=new LinearLayout(view.getContext());layout.setOrientation(1);
            status=text(layout,"");detail=text(layout,"");proceed=button(layout,"Continue");pause=button(layout,"Pause");cancel=button(layout,"Cancel maintenance");
            Button inspect=button(layout,"Inspect entries"),refresh=button(layout,"Refresh");background=button(layout,"Continue in background");
            background.setVisibility(NativeCollection.backgroundAvailable(view.getContext())?View.VISIBLE:View.GONE);
            entries=new LinearLayout(view.getContext());entries.setOrientation(1);layout.addView(entries);more=button(layout,"More entries");more.setVisibility(View.GONE);
            android.widget.ScrollView scroll=new android.widget.ScrollView(view.getContext());scroll.addView(layout);
            dialog=new AlertDialog.Builder(view.getContext()).setTitle("Character collection maintenance").setView(scroll).setNegativeButton("Close",null).create();
            dialog.setOnDismissListener(ignored->{active=false;stop();});
            proceed.setOnClickListener(ignored->advance());pause.setOnClickListener(ignored->interrupt(false));cancel.setOnClickListener(ignored->interrupt(true));
            inspect.setOnClickListener(ignored->{after=JSONObject.NULL;page();});more.setOnClickListener(ignored->page());
            refresh.setOnClickListener(ignored->refresh());background.setOnClickListener(ignored->background());update(value);
        }
        Button button(LinearLayout layout,String title){Button control=new Button(view.getContext());control.setAllCaps(false);control.setText(title);layout.addView(control);return control;}
        TextView text(LinearLayout layout,String value){TextView text=new TextView(view.getContext());text.setText(value);text.setTextIsSelectable(true);layout.addView(text);return text;}
        boolean live(){return active&&!closed;}
        JSONObject request(String operation,JSONObject fields)throws Exception{return NativeCollection.request(file,revision,run,operation,fields);}
        void postError(Exception error){view.post(()->{if(live())failure.accept(error);});}
        void update(JSONObject value){
            latest=value;if(!live())return;
            NativeCollection.Completion completion=NativeCollection.completion(value);
            StringBuilder message=new StringBuilder(completion==NativeCollection.Completion.NONE?"Collection work remains incomplete.":NativeCollection.completionReason(completion));
            if(value.has("entries"))message.append("\n").append(value.optLong("entries")).append(" canonical entries enumerated");
            if(value.has("expected")&&!value.isNull("expected"))message.append(" of ").append(value.optLong("expected"));
            JSONObject counts=value.optJSONObject("counts");if(counts!=null)for(java.util.Iterator<String> keys=counts.keys();keys.hasNext();){String key=keys.next();long count=counts.optLong(key);if(count>0)message.append("\n").append(count).append(" ").append(key.replace('_',' '));}
            if(value.has("identity"))message.append("\n").append(value.optString("identity")).append(" · ").append(value.optString("phase",value.optString("status")));
            status.setText(message);if(value.has("reason"))detail.setText(value.optString("reason"));
            updateControls();
            if(completion==NativeCollection.Completion.APPROVED_SUBSET)retainResearchOutcome();
        }
        void retainResearchOutcome(){
            if(!live()||recordingResearchOutcome||recordedResearchOutcome||!ResearchRunPointers.validRun(approvedResearch))return;
            recordingResearchOutcome=true;
            worker.execute(()->{
                try{
                    JSONObject base=new JSONObject().put("method","nativeResearch").put("run",approvedResearch)
                        .put("namespace",namespace).put("consumerRevision",revision);
                    JSONObject actual=new JSONObject(file.request(new JSONObject(base.toString()).put("operation","inspect").toString()));
                    if(!"asterion.native-research/1".equals(actual.optString("protocol"))||!approvedResearch.equals(actual.optString("run"))||
                        !namespace.equals(actual.optString("producer"))||!revision.equals(actual.optString("producerRevision")))
                        throw new IOException("E_INTEGRITY: exact approved research completion origin");
                    JSONObject accepted=new JSONObject(file.request(base.put("operation","incorporateCollection").put("collectionRun",run)
                        .put("expectedSequence",actual.getLong("sequence")).toString()));
                    JSONObject observed=accepted.getJSONObject("observedOperativeCollection");
                    if(!approvedResearch.equals(accepted.optString("run"))||!run.equals(observed.optString("collectionRun"))||
                        !observed.optBoolean("approvedSubsetCompleteAtObservation")||observed.optBoolean("populationComplete"))
                        throw new IOException("E_INTEGRITY: the exact research run did not retain this approved subset");
                    view.post(()->{recordingResearchOutcome=false;recordedResearchOutcome=true;
                        if(live())detail.setText("The approved collection result is retained in its research record.");});
                }catch(Exception error){view.post(()->{recordingResearchOutcome=false;
                    if(live())detail.setText("The collection is complete. Refresh to retry linking it to the research record.");});}
            });
        }
        boolean ended(){
            return "cancelled".equals(latest.optString("status"))||NativeCollection.completion(latest)!=NativeCollection.Completion.NONE;
        }
        void updateControls(){
            if(!live())return;
            boolean usable=!changingMode&&!ended();
            proceed.setEnabled(usable&&!running);pause.setEnabled(usable);cancel.setEnabled(usable);background.setEnabled(usable);
        }
        void refresh(){worker.execute(()->{try{JSONObject state=request("inspect",null);view.post(()->update(state));}catch(Exception error){postError(error);}});}
        void advance(){
            if(running||!live()||changingMode||ended())return;
            running=true;AtomicBoolean token=new AtomicBoolean();stopped=token;updateControls();
            worker.execute(()->{
                NativeCollection.Slice outcome=null;
                try{
                    if(token.get())return;
                    JSONObject actual=request("inspect",null);
                    if(!token.get()&&"paused".equals(actual.optString("status")))request("resume",null);
                    if(!token.get())outcome=NativeCollection.advance(file,revision,run,64,30000,token,value->view.post(()->{
                        if(foregroundContinuationCurrent(live(),changingMode,ended(),token,stopped))update(value);
                    }));
                }catch(Exception error){view.post(()->{
                    if(foregroundContinuationCurrent(live(),changingMode,ended(),token,stopped))failure.accept(error);
                });}
                finally{
                    final NativeCollection.Slice result=outcome;
                    try{final JSONObject actual=request("inspect",null);view.post(()->{
                        running=false;
                        if(!live())return;
                        if(token.get()||token!=stopped){updateControls();return;}
                        update(actual);
                        if(result!=null){
                            detail.setText(result.reason);
                            if(result.reschedule&&!ended())view.postDelayed(()->{
                                if(foregroundContinuationCurrent(live(),changingMode,ended(),token,stopped))advance();
                            },100);
                        }
                    });}
                    catch(Exception error){view.post(()->{
                        running=false;
                        if(live()){
                            updateControls();
                            if(!token.get()&&token==stopped)failure.accept(error);
                        }
                    });}
                }
            });
        }
        void stop(){stopped.set(true);if(running)file.cancel();}
        void interrupt(boolean terminate){changeMode(terminate?"cancel":"pause");}
        void background(){changeMode("background");}
        void changeMode(String mode){
            if(!live()||changingMode||ended())return;
            changingMode=true;stop();updateControls();
            worker.execute(()->{
                try{
                    final JSONObject next;
                    final boolean scheduled;
                    if("background".equals(mode)){
                        JSONObject actual=request("inspect",null);
                        if(NativeCollection.completion(actual)==NativeCollection.Completion.NONE&&"paused".equals(actual.optString("status")))
                            actual=request("resume",null);
                        boolean incomplete=NativeCollection.completion(actual)==NativeCollection.Completion.NONE&&"active".equals(actual.optString("status"));
                        scheduled=incomplete&&NativeCollection.scheduleIfIncomplete(view.getContext(),namespace,revision,run);
                        next=incomplete&&!scheduled?request("inspect",null):actual;
                    }else{next=request(mode,null);scheduled=false;}
                    view.post(()->{
                        if(!live())return;
                        changingMode=false;update(next);
                        if(scheduled&&!ended())detail.setText("Android has accepted the bounded background continuation. Original-source grants and independent review remain required at each native stage.");
                    });
                }catch(Exception error){view.post(()->{
                    if(!live())return;
                    changingMode=false;updateControls();failure.accept(error);
                });}
            });
        }
        void page(){
            final Object cursor=after;more.setEnabled(false);worker.execute(()->{try{
                JSONObject result=request("list",new JSONObject().put("after",cursor).put("limit",16));
                view.post(()->{if(!live())return;try{
                    entries.removeAllViews();after=result.opt("after");if(after==null)after=JSONObject.NULL;
                    JSONArray rows=result.getJSONArray("entries");for(int i=0;i<rows.length();i++){
                        JSONObject item=rows.getJSONObject(i);String identity=item.getString("identity");
                        text(entries,identity+" · "+item.optString("status")+(item.has("taskStatus")&&!item.isNull("taskStatus")?" · "+item.optString("taskStatus"):""));
                        if(item.has("reason")&&!item.isNull("reason"))text(entries,item.optString("reason"));
                        JSONObject audit=item.optJSONObject("inspection");if(audit!=null&&audit.has("reason")&&!audit.isNull("reason"))text(entries,audit.optString("reason"));
                        if(item.optBoolean("associationRebaseRequired")){
                            if(file.canRefreshCollectionAuthority()){
                                Button refreshAuthority=button(entries,"Refresh authoritative snapshot · "+identity);
                                refreshAuthority.setOnClickListener(ignored->{refreshAuthority.setEnabled(false);worker.execute(()->{try{
                                    JSONObject state=file.refreshCollectionAuthority();
                                    view.post(()->{if(live())detail.setText(state.optBoolean("complete")?
                                        "Current authoritative snapshot is complete. Inspect the exact successor before approval.":
                                        "Snapshot refresh retained at a bounded page. Continue refresh or reopen the mirror as required.");});
                                }catch(Exception error){postError(error);}finally{view.post(()->{if(live())refreshAuthority.setEnabled(true);});}});});
                            }
                            Button rebase=button(entries,"Inspect association successor · "+identity);
                            rebase.setOnClickListener(ignored->worker.execute(()->{try{
                                JSONObject requirement=request("externalAssociationRebaseRequirements",new JSONObject().put("identity",identity).put("task",item.getString("task")));
                                if(!requirement.getBoolean("eligible")||!requirement.getBoolean("requiresOwnerApproval")||requirement.getBoolean("canonicalWrite"))
                                    throw new java.io.IOException("E_AUTHORITY: exact stopped association preview required");
                                String task=requirement.getString("task"),expected=requirement.getString("expected");
                                NexusCorpusClient.digest(expected);
                                String revision=requirement.getString("authorityRevision"),target=requirement.getJSONObject("target").getString("revision");
                                view.post(()->{if(!live())return;
                                    new AlertDialog.Builder(view.getContext()).setTitle("Approve exact association successor")
                                        .setMessage("Character "+identity+"\nAlready published native revision: "+target+"\nCurrent authority revision: "+revision+
                                            "\n\nCanonical facts and prior association are unchanged. Retain the refused receipt and authorize only this new revision-bound association. No new identity or reconstruction.")
                                        .setPositiveButton("Authorize successor",(dialog,which)->worker.execute(()->{try{
                                            request("externalAssociationRebase",new JSONObject().put("identity",identity).put("task",task).put("expected",expected));refresh();
                                            view.post(()->{if(live()){after=JSONObject.NULL;page();}});
                                        }catch(Exception error){postError(error);}})).setNegativeButton("Cancel",null).show();
                                });
                            }catch(Exception error){postError(error);}}));
                        }
                        if(!item.optBoolean("associationRebaseRequired")&&("unavailable".equals(item.optString("status"))||"paused".equals(item.optString("taskStatus")))){
                            Button retry=button(entries,"Retry "+identity+" with current access");retry.setOnClickListener(ignored->worker.execute(()->{try{request("retry",new JSONObject().put("identity",identity));refresh();}catch(Exception error){postError(error);}}));
                        }
                        if(!item.optBoolean("associationRebaseRequired")&&!item.isNull("task")&&("paused".equals(item.optString("taskStatus"))||"cancelled".equals(item.optString("taskStatus")))){
                            Button renew=button(entries,"Inspect expired original access · "+identity);
                            renew.setOnClickListener(ignored->worker.execute(()->{try{
                                JSONObject requirement=request("renewalRequirements",new JSONObject().put("identity",identity));
                                view.post(()->{if(!live())return;
                                    if(!requirement.optBoolean("eligible")){detail.setText("This checkpoint is not eligible for expired-source renewal.");return;}
                                    new AlertDialog.Builder(view.getContext()).setTitle("Renew exact stopped work")
                                        .setMessage("Current owner-granted originals must be supplied by the opening host. Preserve the old task, its checkpoint and private history; admit a new continuation only for the same sources.")
                                        .setPositiveButton("Renew",(dialog,which)->worker.execute(()->{try{
                                            request("renewEntry",new JSONObject().put("identity",identity).put("task",requirement.getString("task")).put("expected",requirement.getString("expected")));refresh();
                                        }catch(Exception error){postError(error);}})).setNegativeButton("Cancel",null).show();
                                });
                            }catch(Exception error){postError(error);}}));
                        }
                        if("associated".equals(item.optString("status"))||"unchanged".equals(item.optString("status"))){
                            Button inspect=button(entries,"Open "+identity);inspect.setOnClickListener(ignored->worker.execute(()->{try{JSONObject actual=request("inspectEntry",new JSONObject().put("identity",identity));view.post(()->{if(live())openFile.accept(actual.optJSONObject("targetFile"),this::live);});}catch(Exception error){postError(error);}}));
                        }
                    }
                    more.setVisibility(result.optBoolean("complete")?View.GONE:View.VISIBLE);more.setEnabled(true);
                }catch(Exception error){failure.accept(error);}});
            }catch(Exception error){postError(error);view.post(()->{if(live())more.setEnabled(true);});}});
        }
    }
}
