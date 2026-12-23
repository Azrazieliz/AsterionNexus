package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Entry point and bounded driver for the existing signed E09 population journal.
 * Draft rosters always reopen through the existing independent owner-review pane. */
final class NativeResearchPopulationPane implements AutoCloseable {
    private final View view;
    private final NativePackage file;
    private final ExecutorService worker;
    private final JSONObject scope;
    private final ResearchRunPointers pointers;
    private final Consumer<Exception> error;
    private final Consumer<JSONObject> openChild;
    private AlertDialog dialog,choices;
    private LinearLayout body;
    private JSONObject state;
    private String run,command;
    private int generation;
    private boolean closed,inFlight,driving;

    NativeResearchPopulationPane(View view,NativePackage file,ExecutorService worker,JSONObject scope,
        ResearchRunPointers pointers,Consumer<Exception> error,Consumer<JSONObject> openChild){
        this.view=view;this.file=file;this.worker=worker;this.scope=scope;this.pointers=pointers;this.error=error;this.openChild=openChild;
    }
    private Context context(){return view.getContext();}
    private LinearLayout column(){LinearLayout result=new LinearLayout(context());result.setOrientation(LinearLayout.VERTICAL);return result;}
    private void text(LinearLayout layout,String value){TextView text=new TextView(context());text.setText(value);layout.addView(text);}
    private Button button(LinearLayout layout,String label,Runnable action){
        Button b=new Button(context());b.setAllCaps(false);b.setText(label);b.setOnClickListener(v->action.run());layout.addView(b);return b;
    }
    private ScrollView scroll(LinearLayout content){ScrollView s=new ScrollView(context());s.addView(content);return s;}
    private boolean current(int pin){return !closed&&generation==pin&&dialog!=null&&dialog.isShowing();}
    private String pointerScope()throws IOException{return ResearchRunPointers.scope(scope.optString("namespace"),scope.optString("revision"));}
    private void replace(AlertDialog next){
        if(choices!=null){choices.dismiss();choices=null;}
        AlertDialog old=dialog;dialog=null;generation++;
        if(old!=null)old.dismiss();
        dialog=next;
        next.setOnDismissListener(d->{if(dialog==next){
            dialog=null;generation++;driving=false;command=null;inFlight=false;
            if(choices!=null){choices.dismiss();choices=null;}
        }});
        next.show();
    }
    private boolean available(){
        long max=scope.optLong("maximumPopulationSeries");
        return scope.optBoolean("available")&&scope.optBoolean("populationResearch")&&max>0&&max<=65_536;
    }
    void open(String locale){
        if(closed||!available())return;
        LinearLayout form=column();
        EditText language=new EditText(context());language.setSingleLine(true);language.setHint("Evidence language");
        language.setText(locale);form.addView(language);
        EditText maximum=new EditText(context());maximum.setSingleLine(true);
        maximum.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);maximum.setHint("Maximum Series to research");
        maximum.setText(Long.toString(Math.min(64,scope.optLong("maximumPopulationSeries"))));form.addView(maximum);
        text(form,"Prepare draft Character rosters. No identity, portrait, or canonical change is approved by starting research.");
        try{
            List<String> recent=pointers.recentPopulation(pointerScope());
            for(String retained:recent)button(form,"Reopen retained run "+retained.substring(Math.max(0,retained.length()-12)),
                ()->start(retained,null,0,false));
        }catch(IOException failure){error.accept(failure);}
        AlertDialog launch=new AlertDialog.Builder(context()).setTitle("Research Characters across Series").setView(scroll(form))
            .setPositiveButton("Start bounded research",null).setNegativeButton("Close",null).create();
        replace(launch);
        launch.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                long count=Long.parseLong(maximum.getText().toString().trim());String wanted=language.getText().toString().trim();
                if(count<1||count>scope.optLong("maximumPopulationSeries")){maximum.setError("Enter a value within the authorized Series limit");return;}
                if(wanted.isEmpty()){language.setError("Enter an evidence language");return;}
                start("research-population-"+UUID.randomUUID(),wanted,count,true);
            }catch(NumberFormatException failure){maximum.setError("Enter an authorized finite count");}
        });
    }
    static boolean exactReport(JSONObject value,JSONObject scope,String run){
        if(value==null||scope==null||!ResearchRunPointers.validPopulation(run)||!scope.optBoolean("available")||!scope.optBoolean("populationResearch")||
            !"asterion.native-research-population/1".equals(value.optString("protocol"))||!run.equals(value.optString("run"))||
            scope.optString("namespace").isEmpty()||scope.optString("revision").isEmpty()||
            !scope.optString("namespace").equals(value.optString("producer"))||!scope.optString("revision").equals(value.optString("producerRevision"))||
            value.optLong("sequence",-1)<0)return false;
        String phase=value.optString("phase");
        return "active".equals(phase)||"paused".equals(phase)||"catalog-frontier-exhausted".equals(phase)||
            "bounded-frontier".equals(phase)||"cancelled".equals(phase);
    }
    private JSONObject nativeRequest(JSONObject q)throws Exception{
        return new JSONObject(file.request(q.put("method","nativeResearch").put("namespace",scope.getString("namespace"))
            .put("consumerRevision",scope.getString("revision")).toString()));
    }
    private JSONObject request(String operation,String id,long expected,JSONObject extra)throws Exception{
        JSONObject q=(extra==null?new JSONObject():extra).put("operation",operation).put("run",id);
        if(expected>=0)q.put("expectedSequence",expected);
        JSONObject actual=nativeRequest(q);
        if(!exactReport(actual,scope,id)||actual.getLong("sequence")<expected)
            throw new IOException("E_INTEGRITY: population report differs from the exact selected signed opening");
        return actual;
    }
    private void start(String id,String locale,long count,boolean newRun){
        if(closed||inFlight||!available()||!ResearchRunPointers.validPopulation(id))return;
        run=id;state=null;command=null;driving=newRun;
        body=column();
        replace(new AlertDialog.Builder(context()).setTitle("Series research frontier").setView(scroll(body))
            .setNegativeButton("Close panel",null).create());
        int pin=generation;inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject args=new JSONObject();
                if(newRun){
                    pointers.rememberPopulation(pointerScope(),id);args.put("locale",locale).put("maximumSeries",count);
                }
                JSONObject actual=request(newRun?"populationStart":"populationInspect",id,-1,args);
                view.post(()->{if(!current(pin))return;inFlight=false;state=actual;dispatch();});
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    private void fail(int pin,Exception failure){
        if(!current(pin))return;inFlight=false;driving=false;command=null;render();error.accept(failure);
    }
    private String phase(){return state==null?"":state.optString("phase");}
    private void dispatch(){
        render();if(closed||dialog==null||!dialog.isShowing()||inFlight)return;
        String next=command;command=null;
        if(next==null&&driving&&"active".equals(phase()))next="populationAdvance";
        if(next==null){driving=false;render();return;}
        final String operation=next,id=run;long sequence=state==null?-1:state.optLong("sequence",-1);
        int pin=generation;inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject actual=request(operation,id,sequence,null);
                if("populationAdvance".equals(operation)&&actual.getLong("sequence")==sequence&&
                    (!actual.has("transportChild")||actual.isNull("transportChild")))
                    throw new IOException("E_PENDING: inspect the durable population frontier before continuing");
                view.post(()->{if(!current(pin))return;inFlight=false;state=actual;dispatch();});
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    private void render(){
        if(dialog==null||body==null)return;body.removeAllViews();
        text(body,"Run "+run+(state==null?"":" · "+phase()));
        if(state!=null){
            text(body,state.optLong("enumeratedSeries")+" Series enumerated; "+state.optLong("readyCount")+" draft rosters ready; "+
                state.optLong("deferredCount")+" deferred.");
            JSONObject active=state.optJSONObject("active");
            if(active!=null)text(body,"Current Series: "+active.optString("series"));
        }
        text(body,"Draft rosters require separate owner review. Source frontier exhaustion does not mean Character population is complete.");
        if(inFlight||driving)text(body,"Working on the next bounded checkpoint.");
        if(!inFlight&&!driving&&("active".equals(phase())||"paused".equals(phase())))
            button(body,"Continue research",()->{
                driving=true;if("paused".equals(phase()))command="populationResume";dispatch();
            });
        if(driving||"active".equals(phase()))
            button(body,"Pause at checkpoint",()->{driving=false;command="populationPause";dispatch();});
        if(!inFlight&&!driving){
            button(body,"Refresh retained state",()->{command="populationInspect";dispatch();});
            if(state!=null&&state.optLong("readyCount")>0)button(body,"Review prepared Series rosters",()->list(false,0));
            if(state!=null&&state.optJSONObject("active")!=null&&("active".equals(phase())||"paused".equals(phase())))
                button(body,"Set aside current Series",()->defer(state.optJSONObject("active")));
            if(state!=null&&state.optJSONObject("active")==null&&state.optLong("deferredCount")>0&&
                ("active".equals(phase())||"bounded-frontier".equals(phase())||"catalog-frontier-exhausted".equals(phase())))
                button(body,"Reopen deferred Series research",()->list(true,0));
        }
    }
    private void list(boolean deferred,long after){
        if(inFlight||driving||state==null)return;
        final int pin=generation;final String id=run;long sequence=state.optLong("sequence");
        inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject page=request(deferred?"populationDeferredList":"populationReviewList",id,sequence,new JSONObject().put("after",after).put("limit",16));
                JSONArray entries=page.getJSONArray(deferred?"deferred":"reviews");
                if(entries.length()>16)throw new IOException("E_INTEGRITY: bounded Series list");
                boolean more=!page.isNull("next");long offset=more?page.getLong("next"):0;
                if(more&&(entries.length()==0||offset!=after+entries.length()))throw new IOException("E_INTEGRITY: review continuation does not advance");
                String[] labels=new String[entries.length()+(more?1:0)];
                for(int i=0;i<entries.length();i++){
                    JSONObject child=entries.getJSONObject(i);
                    labels[i]=child.getString("series")+(deferred&&!child.optBoolean("retryable")?" · cancelled":"");
                }
                if(more)labels[entries.length()]="Next page";
                view.post(()->{
                    if(!current(pin))return;inFlight=false;state=page;render();
                    AlertDialog next=new AlertDialog.Builder(context()).setTitle(deferred?"Choose deferred Series research":"Choose an exact Series review")
                        .setItems(labels,(d,i)->{
                            if(!current(pin)||inFlight||driving)return;
                            if(i==entries.length())list(deferred,offset);
                            else if(deferred)requeue(entries.optJSONObject(i),page.optLong("sequence"),pin);
                            else inspectChild(entries.optJSONObject(i),pin);
                        }).setNegativeButton("Close",null).create();
                    choices=next;next.setOnDismissListener(d->{if(choices==next)choices=null;});next.show();
                });
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    private void defer(JSONObject selected){
        if(selected==null||inFlight||driving||state==null)return;
        final int pin=generation;final String id=run;long sequence=state.optLong("sequence");
        inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject child=exactChild(selected);
                JSONObject updated=request("populationDefer",id,sequence,new JSONObject().put("childRun",child.getString("run"))
                    .put("expectedChildSequence",child.getLong("sequence")));
                view.post(()->{if(!current(pin))return;inFlight=false;state=updated;render();});
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    private void requeue(JSONObject selected,long sequence,int pin){
        if(selected==null||!current(pin))return;
        if(!selected.optBoolean("retryable")){error.accept(new IOException("Cancelled Series research cannot be restarted."));return;}
        final String id=run;inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject updated=request("populationRequeue",id,sequence,new JSONObject().put("childRun",selected.getString("run")));
                view.post(()->{if(!current(pin))return;inFlight=false;state=updated;render();});
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    private JSONObject exactChild(JSONObject selected)throws Exception{
        String child=selected.optString("run"),series=selected.optString("series");
        if(!ResearchRunPointers.validRun(child)||!child.startsWith("population-child-")||series.isEmpty())
            throw new IOException("E_INTEGRITY: valid signed Series child required");
        JSONObject actual=nativeRequest(new JSONObject().put("operation","inspect").put("run",child));
        JSONObject objective=actual.getJSONObject("objective");
        if(!NativeResearchPane.matchesReport(actual,scope)||!child.equals(actual.optString("run"))||
            !series.equals(objective.optString("seriesScope"))||!"update-characters".equals(objective.optString("mode"))||
            actual.getLong("sequence")<selected.optLong("sequence",0))
            throw new IOException("E_INTEGRITY: reopened roster does not match the retained Series child");
        return actual;
    }
    private void inspectChild(JSONObject selected,int pin){
        if(selected==null||!current(pin))return;
        inFlight=true;render();
        worker.execute(()->{
            try{
                JSONObject actual=exactChild(selected);
                pointers.remember(pointerScope(),actual.getString("run"));
                view.post(()->{if(!current(pin))return;close();openChild.accept(actual);});
            }catch(Exception failure){view.post(()->fail(pin,failure));}
        });
    }
    @Override public void close(){
        closed=true;generation++;driving=false;command=null;if(choices!=null)choices.dismiss();choices=null;
        if(dialog!=null)dialog.dismiss();dialog=null;body=null;
    }
}
