package org.asterion.runtime;

import android.app.AlertDialog;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.ExecutorService;

/** Actual bounded text selection inside the existing embeddable native view.
 * Android supplies UTF-16 selections; the native owner checks their exact
 * Unicode-scalar interval, source hash, revision and semantic correspondence. */
final class NativeTextPane implements AutoCloseable {
    interface Conversation { void open(JSONObject prompt); }
    private final View host;
    private final NativePackage file;
    private final ExecutorService worker;
    private final Conversation conversation;
    private final java.util.function.Consumer<JSONObject> openCorrection;
    private AlertDialog dialog;
    private AlertDialog contextDialog;
    private NativeEditorialPane editorial;
    private TextView text,position,selection;
    private LinearLayout navigation;
    private Button previous,next,ask,correct,passage;
    private JSONObject page;
    private long generation;
    private boolean disposed,busy;
    private static final int CHARACTERS=8192;
    private static final int STRUCTURE_PAGE=32;

    NativeTextPane(View host,NativePackage file,ExecutorService worker,Conversation conversation,java.util.function.Consumer<JSONObject> openCorrection){
        this.host=host;this.file=file;this.worker=worker;this.conversation=conversation;this.openCorrection=openCorrection;
    }
    void show(JSONObject actual){
        if(disposed)return;
        if("compare".equals(actual.optString("operation"))){try{
            if(editorial!=null)editorial.close();editorial=new NativeEditorialPane(host,file,worker,conversation,this::showContext);editorial.show(actual);
        }catch(Exception error){if(selection!=null)failure(error);else Toast.makeText(host.getContext(),String.valueOf(error.getMessage()),Toast.LENGTH_LONG).show();}return;}
        if(dialog!=null)dialog.dismiss();if(contextDialog!=null)contextDialog.dismiss();
        generation++;busy=false;
        LinearLayout form=new LinearLayout(host.getContext());form.setOrientation(LinearLayout.VERTICAL);
        navigation=new LinearLayout(host.getContext());navigation.setOrientation(LinearLayout.VERTICAL);
        ScrollView structure=new ScrollView(host.getContext());structure.setContentDescription("Written work structure");structure.addView(navigation);
        form.addView(structure,new LinearLayout.LayoutParams(-1,Math.round(104*host.getResources().getDisplayMetrics().density)));
        LinearLayout transport=new LinearLayout(host.getContext());transport.setOrientation(LinearLayout.HORIZONTAL);
        previous=button("Previous",()->move(-CHARACTERS));next=button("Next",()->move(CHARACTERS));
        position=new TextView(host.getContext());position.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        transport.addView(previous);transport.addView(position,new LinearLayout.LayoutParams(0,-2,1));transport.addView(next);form.addView(transport);
        text=new TextView(host.getContext());text.setTextSize(18);text.setTextIsSelectable(true);text.setPadding(16,12,16,12);
        // Keep authored text itself exposed to accessibility, not a generic description.
        ScrollView reading=new ScrollView(host.getContext());reading.addView(text);
        form.addView(reading,new LinearLayout.LayoutParams(-1,Math.round(320*host.getResources().getDisplayMetrics().density)));
        selection=new TextView(host.getContext());selection.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);form.addView(selection);
        LinearLayout actions=new LinearLayout(host.getContext());actions.setOrientation(LinearLayout.HORIZONTAL);
        ask=button("Ask or change selection",()->choose(true));actions.addView(ask);
        actions.addView(button("Inspect selection",()->choose(false)));form.addView(actions);
        passage=button("Choose a passage by character",()->choosePassage());form.addView(passage);
        correct=button("Correct selected text",()->choose(false,true));correct.setVisibility(View.GONE);form.addView(correct);
        if(actual.optBoolean("editorialComparisonAvailable"))form.addView(button("Compare original and revision",()->compare()));
        text.setCustomSelectionActionModeCallback(new ActionMode.Callback(){
            public boolean onCreateActionMode(ActionMode mode,Menu menu){menu.add(0,0x4153,0,"Inspect native context");return true;}
            public boolean onPrepareActionMode(ActionMode mode,Menu menu){return false;}
            public boolean onActionItemClicked(ActionMode mode,MenuItem item){if(item.getItemId()!=0x4153)return false;choose(false);return true;}
            public void onDestroyActionMode(ActionMode mode){}
        });
        dialog=new AlertDialog.Builder(host.getContext()).setTitle("Written work").setView(form).setNegativeButton("Close",null).create();
        final AlertDialog opened=dialog;dialog.setOnDismissListener(value->{if(dialog==opened){generation++;dialog=null;page=null;busy=false;}});
        dialog.show();try{display(actual);}catch(Exception error){failure(error);}
    }
    private Button button(String label,Runnable action){Button button=new Button(host.getContext());button.setText(label);button.setAllCaps(false);button.setOnClickListener(view->action.run());return button;}
    private JSONObject request(String operation)throws Exception{
        if(page==null)throw new IOException("The displayed document is no longer selected.");
        JSONObject q=new JSONObject().put("method","nativeText").put("operation",operation).put("object",page.getString("object"))
            .put("namespace",page.getString("namespace")).put("revision",page.getString("revision")).put("expected",page.getString("revision"));
        for(String key:new String[]{"lease","lease_epoch","generation","hostView","outputView"})if(page.has(key))q.put(key,page.get(key));
        return q;
    }
    static void verifyPinnedReply(JSONObject q,JSONObject reply)throws Exception{
        if(!"asterion.native-text/1".equals(reply.getString("protocol"))||!q.getString("operation").equals(reply.getString("operation")))
            throw new IOException("Unexpected native document operation.");
        for(String key:new String[]{"namespace","revision","object"})
            if(!q.getString(key).equals(reply.getString(key)))throw new IOException("Native document identity changed.");
        for(String key:new String[]{"hostView","outputView","lease","lease_epoch","generation"})
            if(q.has(key)&&!q.get(key).equals(reply.opt(key)))throw new IOException("Native document inspection route changed.");
        if("read".equals(q.getString("operation"))){
            if(q.getLong("start")!=reply.getLong("start")||
                q.has("textPath")&&!q.getString("textPath").equals(reply.getString("textPath"))||
                q.has("sha256")&&!q.getString("sha256").equals(reply.getString("sha256")))
                throw new IOException("Native document cursor or digest changed.");
        }else if("select".equals(q.getString("operation"))){
            JSONObject chosen=reply.getJSONObject("selection"),range=chosen.getJSONObject("textRange");
            for(String key:new String[]{"namespace","revision","object","hostView","outputView","lease","lease_epoch","generation"})
                if(q.has(key)&&!q.get(key).equals(chosen.opt(key)))throw new IOException("Native passage source changed.");
            if(!q.getString("textPath").equals(range.getString("path"))||!q.getString("sha256").equals(range.getString("sha256"))||
                q.getLong("start")!=range.getLong("start")||q.getLong("end")!=range.getLong("end")||!q.getString("text").equals(range.getString("text")))
                throw new IOException("The native answer selected a different literal interval.");
        }
    }
    private void display(JSONObject actual)throws Exception{
        if(!"asterion.native-text/1".equals(actual.getString("protocol"))||!"unicode-scalar".equals(actual.getString("offsetUnit")))throw new IOException("The native document range is unavailable.");
        String literal=actual.getString("text");long start=actual.getLong("start"),end=actual.getLong("end");
        if(end<start||end-start!=literal.codePointCount(0,literal.length())||end-start>65536)throw new IOException("The native document interval does not match its actual text.");
        page=actual;text.setText(literal);passage.setEnabled(!literal.isEmpty());
        selection.setText("Select text, or choose a passage by character, to inspect it or request a change.");
        position.setText((start+(actual.getLong("characters")==0?0:1))+"–"+end+" / "+actual.getLong("characters"));
        previous.setEnabled(start>0);next.setEnabled(!actual.isNull("next"));ask.setEnabled(actual.optBoolean("conversationAvailable"));
        correct.setVisibility(actual.optBoolean("retainedCorrectionAvailable")?View.VISIBLE:View.GONE);correct.setEnabled(true);
        navigation.removeAllViews();JSONArray structure=actual.getJSONArray("structure");
        if(structure.length()>STRUCTURE_PAGE)throw new IOException("The native structure page exceeds its bound.");
        final long after=actual.optLong("structureAfter",0);
        for(int i=0;i<structure.length();i++){
            final JSONObject entry=structure.getJSONObject(i);String title=entry.optString("title");if(title.isEmpty())title="Passage "+(entry.getInt("index")+1);
            navigation.addView(button(title,()->{if(page!=actual||busy)return;try{
                load(readPage(entry.getString("textPath"),entry.getLong("start"),
                    Math.min(CHARACTERS,Math.max(1,entry.getLong("end")-entry.getLong("start"))),after));
            }catch(Exception error){failure(error);}}));
        }
        if(after>0)navigation.addView(button("Previous structure",()->structure(Math.max(0,after-STRUCTURE_PAGE))));
        if(!actual.isNull("structureNext")){final long cursor=actual.getLong("structureNext");navigation.addView(button("More structure",()->structure(cursor)));}
    }
    private JSONObject readPage(String path,long start,long maximum,long after)throws Exception{
        JSONObject q=request("read").put("textPath",path).put("start",start).put("maximumCharacters",maximum)
            .put("structureAfter",after).put("structureLimit",STRUCTURE_PAGE);
        if(path.equals(page.getString("textPath")))q.put("sha256",page.getString("sha256"));
        return q;
    }
    private void structure(long after){if(page==null||busy)return;try{
        long start=page.getLong("start"),end=page.getLong("end");
        // Browsing the outline alone must not replace the exact visible passage.
        load(readPage(page.getString("textPath"),start,Math.max(1,end-start),after));
    }catch(Exception error){failure(error);}}
    private void move(long change){if(page==null||busy)return;try{long start=change>0?page.getLong("next"):Math.max(0,page.getLong("start")+change);
        load(readPage(page.getString("textPath"),start,CHARACTERS,page.optLong("structureAfter",0)));
    }catch(Exception error){failure(error);}}
    private void compare(){if(disposed||dialog==null||busy)return;try{JSONObject q=request("compare").put("open",true);final long ticket=++generation;busy=true;
        worker.execute(()->{try{JSONObject actual=new JSONObject(file.request(q.toString()));verifyPinnedReply(q,actual);host.post(()->{if(disposed||dialog==null||ticket!=generation)return;busy=false;show(actual);});}
            catch(Exception error){host.post(()->{if(!disposed&&dialog!=null&&ticket==generation){busy=false;failure(error);}});}});
    }catch(Exception error){failure(error);}}
    private void load(JSONObject q){
        if(disposed||dialog==null||busy)return;busy=true;final long ticket=++generation;previous.setEnabled(false);next.setEnabled(false);ask.setEnabled(false);correct.setEnabled(false);passage.setEnabled(false);
        worker.execute(()->{try{JSONObject result=new JSONObject(file.request(q.toString()));verifyPinnedReply(q,result);result.put("structureAfter",q.optLong("structureAfter",0));
            host.post(()->{if(disposed||dialog==null||ticket!=generation)return;busy=false;try{display(result);}catch(Exception error){failure(error);}});
        }catch(Exception error){host.post(()->{if(!disposed&&dialog!=null&&ticket==generation){busy=false;failure(error);}});}});
    }
    private static boolean boundary(String value,int offset){return !(offset>0&&offset<value.length()&&Character.isLowSurrogate(value.charAt(offset))&&Character.isHighSurrogate(value.charAt(offset-1)));}
    private EditText characterIndex(LinearLayout layout,String caption){
        TextView label=new TextView(host.getContext());label.setText(caption);
        EditText field=new EditText(host.getContext());field.setSingleLine(true);field.setId(View.generateViewId());
        field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);label.setLabelFor(field.getId());
        layout.addView(label);layout.addView(field);return field;
    }
    private void choosePassage(){
        if(disposed||dialog==null||busy||page==null)return;
        final JSONObject pinned=page;
        try{
            final String literal=pinned.getString("text");final int count=literal.codePointCount(0,literal.length());
            if(count==0)return;
            android.content.Context context=host.getContext();
            LinearLayout content=new LinearLayout(context);content.setOrientation(LinearLayout.VERTICAL);
            TextView guidance=new TextView(context);guidance.setText("Choose the first and last character of this page, both included: 1 to "+count+".");content.addView(guidance);
            EditText first=characterIndex(content,"First character"),last=characterIndex(content,"Last character");
            int selectedA=Math.min(text.getSelectionStart(),text.getSelectionEnd()),selectedZ=Math.max(text.getSelectionStart(),text.getSelectionEnd());
            if(selectedA>=0&&selectedZ>selectedA&&selectedZ<=literal.length()&&boundary(literal,selectedA)&&boundary(literal,selectedZ)){
                first.setText(String.valueOf(literal.codePointCount(0,selectedA)+1));last.setText(String.valueOf(literal.codePointCount(0,selectedZ)));
            }
            android.widget.Spinner operation=new android.widget.Spinner(context);operation.setContentDescription("Passage operation");
            java.util.ArrayList<String> labels=new java.util.ArrayList<>();java.util.ArrayList<Integer> actions=new java.util.ArrayList<>();
            labels.add("Inspect passage");actions.add(0);
            if(pinned.optBoolean("conversationAvailable")){labels.add("Ask or change passage");actions.add(1);}
            if(pinned.optBoolean("retainedCorrectionAvailable")){labels.add("Correct passage");actions.add(2);}
            operation.setAdapter(new android.widget.ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));content.addView(operation);
            ScrollView scroll=new ScrollView(context);scroll.addView(content);
            if(contextDialog!=null)contextDialog.dismiss();
            AlertDialog picker=new AlertDialog.Builder(context).setTitle("Choose an exact passage").setView(scroll)
                .setNegativeButton("Close",null).setPositiveButton("Use passage",null).create();
            contextDialog=picker;
            picker.setOnShowListener(d->picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                if(disposed||dialog==null||busy||page!=pinned){picker.dismiss();return;}
                int a,z;
                try{a=Integer.parseInt(first.getText().toString().trim());}
                catch(NumberFormatException e){first.setError("Enter a character number from 1 to "+count);return;}
                if(a<1||a>count){first.setError("Enter a character number from 1 to "+count);return;}
                try{z=Integer.parseInt(last.getText().toString().trim());}
                catch(NumberFormatException e){last.setError("Enter a character number from "+a+" to "+count);return;}
                if(z<a||z>count){last.setError("Enter a character number from "+a+" to "+count);return;}
                int index=operation.getSelectedItemPosition();if(index<0||index>=actions.size())return;
                int action=actions.get(index);
                int utf16Start=literal.offsetByCodePoints(0,a-1),utf16End=literal.offsetByCodePoints(0,z);
                picker.dismiss();submitPassage(utf16Start,utf16End,action==1,action==2);
            }));
            picker.show();
        }catch(Exception error){failure(error);}
    }
    private void choose(boolean askQuestion){choose(askQuestion,false);}
    private void choose(boolean askQuestion,boolean revision){
        if(disposed||dialog==null||busy||page==null)return;
        submitPassage(Math.min(text.getSelectionStart(),text.getSelectionEnd()),Math.max(text.getSelectionStart(),text.getSelectionEnd()),askQuestion,revision);
    }
    private void submitPassage(int a,int z,boolean askQuestion,boolean revision){
        if(disposed||dialog==null||busy||page==null)return;
        if(askQuestion&&!page.optBoolean("conversationAvailable")||revision&&!page.optBoolean("retainedCorrectionAvailable"))return;
        try{
            String literal=page.getString("text");
            if(a<0||a>=z||z>literal.length()||!boundary(literal,a)||!boundary(literal,z))throw new IOException("Select the actual text you want to inspect.");
            if(!literal.contentEquals(text.getText()))throw new IOException("The displayed text differs from the native source.");
            JSONObject q=request("select").put("textPath",page.getString("textPath")).put("sha256",page.getString("sha256"))
                .put("start",page.getLong("start")+literal.codePointCount(0,a)).put("end",page.getLong("start")+literal.codePointCount(0,z))
                .put("text",literal.substring(a,z)).put("ask",askQuestion).put("prepareRevision",revision);
            final long ticket=++generation;busy=true;
            worker.execute(()->{try{JSONObject reply=new JSONObject(file.request(q.toString()));verifyPinnedReply(q,reply);host.post(()->{
                if(disposed||dialog==null||ticket!=generation)return;busy=false;
                try{if(askQuestion){JSONObject prompt=reply.getJSONObject("commandPrompt");dialog.dismiss();conversation.open(prompt);}
                    else if(revision){chooseCorrection(reply.getJSONArray("revisionChoices"),reply.getJSONObject("selection"));}
                    else{JSONObject range=reply.getJSONObject("selection").getJSONObject("textRange");selection.setText("Selected: "+range.getString("text"));showContext(range);}}
                catch(Exception error){failure(error);}
            });}catch(Exception error){host.post(()->{if(!disposed&&dialog!=null&&ticket==generation){busy=false;failure(error);}});}});
        }catch(Exception error){failure(error);}
    }
    private void chooseCorrection(JSONArray choices,JSONObject selected)throws Exception{
        if(choices.length()==0)throw new IOException("No actual compatible correction operation is available.");
        String[] labels=new String[choices.length()];
        for(int i=0;i<choices.length();i++){
            JSONObject choice=choices.getJSONObject(i);
            if(!selected.toString().equals(choice.getJSONObject("selection").toString()))throw new IOException("The correction does not retain the exact selected passage.");
            labels[i]=choice.optString("title","Writing")+" · "+choice.optString("action");
        }
        if(choices.length()==1){JSONObject choice=choices.getJSONObject(0);dialog.dismiss();openCorrection.accept(choice);return;}
        new AlertDialog.Builder(host.getContext()).setTitle("Choose the native Writing operation").setItems(labels,(d,index)->{
            try{if(disposed||dialog==null)return;JSONObject choice=choices.getJSONObject(index);dialog.dismiss();openCorrection.accept(choice);}
            catch(Exception e){failure(e);}
        }).setNegativeButton("Cancel",null).show();
    }
    private void showContext(JSONObject range)throws Exception{
        JSONArray links=range.getJSONArray("links");LinearLayout content=new LinearLayout(host.getContext());content.setOrientation(LinearLayout.VERTICAL);int[] used={0,0};
        if(links.length()>1024)throw new IOException("Select a narrower passage to inspect its complete semantic context.");
        TextView excerpt=new TextView(host.getContext());excerpt.setText(range.getString("text"));excerpt.setTextIsSelectable(true);content.addView(excerpt);
        if(links.length()==0){TextView label=new TextView(host.getContext());label.setText("No semantic correspondence is recorded for this selected interval.");content.addView(label);}
        for(int i=0;i<links.length();i++){JSONObject link=links.getJSONObject(i);TextView label=new TextView(host.getContext());
            String kind=link.getString("kind");
            label.setText(label(kind)+" · "+link.getLong("start")+"–"+link.getLong("end")+"\n"+link.getString("path"));label.setTextIsSelectable(true);content.addView(label);
            if("attributed-source-evidence".equals(kind)||"conditional-source-inference".equals(kind)){
                TextView distinction=new TextView(host.getContext());
                distinction.setText("conditional-source-inference".equals(kind)?"Conditional inference, not an asserted source fact.":"Attributed source record, not a finding of truth.");content.addView(distinction);
            }
            appendContext(content,link.get("native"),0,used);}
        ScrollView scroll=new ScrollView(host.getContext());scroll.addView(content);
        if(contextDialog!=null)contextDialog.dismiss();contextDialog=new AlertDialog.Builder(host.getContext()).setTitle("Passage context").setView(scroll).setPositiveButton("Close",null).create();contextDialog.show();
    }
    private static String label(String key){String spaced=key.replaceAll("([a-z])([A-Z])","$1 $2").replace('_',' ').replace('-',' ');return spaced.isEmpty()?spaced:Character.toUpperCase(spaced.charAt(0))+spaced.substring(1);}
    private void appendContext(LinearLayout content,Object value,int depth,int[] used)throws Exception{
        if(depth>20||++used[0]>4096)throw new IOException("Select a narrower passage to inspect its complete semantic context.");
        if(value instanceof JSONObject){JSONObject record=(JSONObject)value;if(record.length()>4096-used[0])throw new IOException("Select a narrower passage to inspect its complete semantic context.");
            java.util.ArrayList<String> keys=new java.util.ArrayList<>();java.util.Iterator<String> names=record.keys();
            while(names.hasNext())keys.add(names.next());java.util.Collections.sort(keys);
            for(String key:keys){if(java.util.Arrays.asList("tokens","seed","contextDigest","sourceRevision","candidateRevision").contains(key))continue;
                TextView heading=new TextView(host.getContext());heading.setText(label(key));heading.setTypeface(null,android.graphics.Typeface.BOLD);heading.setPadding(depth*10,8,0,2);content.addView(heading);
                appendContext(content,record.get(key),depth+1,used);}
        }else if(value instanceof JSONArray){JSONArray rows=(JSONArray)value;for(int index=0;index<rows.length();index++)appendContext(content,rows.get(index),depth+1,used);}
        else{String literal=value==JSONObject.NULL?"Unavailable":value instanceof Boolean?((Boolean)value?"Yes":"No"):String.valueOf(value);
            used[1]=Math.addExact(used[1],literal.length());if(used[1]>262144)throw new IOException("Select a narrower passage to inspect its complete semantic context.");
            TextView row=new TextView(host.getContext());row.setText(literal);row.setTextIsSelectable(true);row.setPadding(depth*10,0,0,4);content.addView(row);}
    }
    private void failure(Exception error){selection.setText(String.valueOf(error.getMessage()));
        if(page!=null&&!busy){previous.setEnabled(page.optLong("start")>0);next.setEnabled(!page.isNull("next"));ask.setEnabled(page.optBoolean("conversationAvailable"));correct.setEnabled(true);passage.setEnabled(!page.optString("text").isEmpty());}
        Toast.makeText(host.getContext(),String.valueOf(error.getMessage()),Toast.LENGTH_LONG).show();}
    @Override public void close(){disposed=true;generation++;if(editorial!=null)editorial.close();host.post(()->{if(dialog!=null)dialog.dismiss();if(contextDialog!=null)contextDialog.dismiss();page=null;});}
}
