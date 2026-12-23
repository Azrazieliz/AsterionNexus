package org.asterion.runtime;

import android.app.AlertDialog;
import android.graphics.Color;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.ExecutorService;

/** Paired literal revision passages. Navigation follows retained structural
 * identities, never a proportional or approximate text-position mapping. */
final class NativeEditorialPane implements AutoCloseable {
    interface Context { void show(JSONObject selected) throws Exception; }
    private final View host;private final NativePackage file;private final ExecutorService worker;
    private final NativeTextPane.Conversation conversation;private final Context context;
    private AlertDialog dialog;private LinearLayout units;private TextView status;
    private final TextView[] texts=new TextView[2];private final TextView[] positions=new TextView[2];
    private JSONObject page;private long generation;private boolean disposed,busy;
    private static final int PAGE=2048;
    NativeEditorialPane(View host,NativePackage file,ExecutorService worker,NativeTextPane.Conversation conversation,Context context){
        this.host=host;this.file=file;this.worker=worker;this.conversation=conversation;this.context=context;
    }
    private Button button(String label,Runnable operation){Button button=new Button(host.getContext());button.setAllCaps(false);button.setText(label);button.setOnClickListener(v->operation.run());return button;}
    void show(JSONObject actual)throws Exception{
        if(disposed)return;if(dialog!=null)dialog.dismiss();generation++;busy=false;
        LinearLayout form=new LinearLayout(host.getContext());form.setOrientation(LinearLayout.VERTICAL);
        status=new TextView(host.getContext());status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);form.addView(status);
        units=new LinearLayout(host.getContext());units.setOrientation(LinearLayout.VERTICAL);ScrollView structure=new ScrollView(host.getContext());structure.addView(units);
        form.addView(structure,new LinearLayout.LayoutParams(-1,Math.round(86*host.getResources().getDisplayMetrics().density)));
        LinearLayout pair=new LinearLayout(host.getContext());pair.setOrientation(LinearLayout.HORIZONTAL);
        for(int side=0;side<2;side++){
            final int selected=side;LinearLayout column=new LinearLayout(host.getContext());column.setOrientation(LinearLayout.VERTICAL);column.setPadding(8,0,8,0);
            TextView title=new TextView(host.getContext());title.setText(side==0?"Original":"Revision");title.setTypeface(null,android.graphics.Typeface.BOLD);column.addView(title);
            positions[side]=new TextView(host.getContext());column.addView(positions[side]);texts[side]=new TextView(host.getContext());texts[side].setTextSize(17);texts[side].setTextIsSelectable(true);
            texts[side].setContentDescription(side==0?"Actual original passage":"Actual revised passage");
            ScrollView reading=new ScrollView(host.getContext());reading.addView(texts[side]);column.addView(reading,new LinearLayout.LayoutParams(-1,Math.round(260*host.getResources().getDisplayMetrics().density)));
            column.addView(button("Inspect selected text",()->choose(selected,false)));column.addView(button("Ask about selected text",()->choose(selected,true)));
            pair.addView(column,new LinearLayout.LayoutParams(0,-2,1));
        }
        form.addView(pair);LinearLayout pages=new LinearLayout(host.getContext());pages.setOrientation(LinearLayout.HORIZONTAL);
        pages.addView(button("Previous page",()->move(false)));pages.addView(button("Next page",()->move(true)));form.addView(pages);
        dialog=new AlertDialog.Builder(host.getContext()).setTitle("Original and revision").setView(form).setNegativeButton("Close",null).create();
        final AlertDialog current=dialog;dialog.setOnDismissListener(v->{if(dialog==current){dialog=null;page=null;generation++;busy=false;}});
        dialog.show();display(actual);
    }
    private JSONObject request(String operation)throws Exception{
        if(page==null)throw new IOException("The exact editorial source is no longer selected.");
        JSONObject q=new JSONObject().put("method","nativeText").put("operation",operation).put("object",page.getString("object"))
            .put("namespace",page.getString("namespace")).put("revision",page.getString("revision")).put("expected",page.getString("revision"));
        for(String key:new String[]{"lease","lease_epoch","generation","hostView","outputView"})if(page.has(key))q.put(key,page.get(key));return q;
    }
    private JSONObject comparison()throws Exception{return page.getJSONObject("comparison");}
    private JSONObject pane(int side)throws Exception{JSONObject value=comparison();return value.isNull(side==0?"source":"target")?null:value.getJSONObject(side==0?"source":"target");}
    private void display(JSONObject actual)throws Exception{
        if(!"asterion.native-text/1".equals(actual.getString("protocol"))||!"asterion.editorial-comparison/1".equals(actual.getJSONObject("comparison").getString("schema")))
            throw new IOException("Actual retained editorial correspondence is unavailable.");
        page=actual;JSONObject value=comparison();status.setText("Passage "+(value.getLong("unit")+1)+" / "+value.getLong("units")+" · "+value.getString("kind").replace('-',' '));
        units.removeAllViews();JSONArray structure=value.getJSONArray("structure");if(structure.length()>32)throw new IOException("The native editorial structure exceeds its page.");
        for(int index=0;index<structure.length();index++){
            JSONObject row=structure.getJSONObject(index);final long unit=row.getLong("index");String label="Passage "+(unit+1)+" · "+row.getString("kind").replace('-',' ');
            units.addView(button(label,()->navigate(unit,0,0,-1)));
        }
        if(value.getLong("structureAfter")>0){final long before=Math.max(0,value.getLong("structureAfter")-32);units.addView(button("Earlier passages",()->structure(before)));}
        if(!value.isNull("structureNext")){final long next=value.getLong("structureNext");units.addView(button("More passages",()->structure(next)));}
        for(int side=0;side<2;side++){
            JSONObject p=pane(side);if(p==null){texts[side].setText(side==0?"New passage":"Removed passage");positions[side].setText("");continue;}
            String literal=p.getString("text");long first=p.getLong("start"),last=p.getLong("end");
            if(last<first||last-first!=literal.codePointCount(0,literal.length())||last-first>65536)throw new IOException("The exact editorial interval differs from its literal text.");
            SpannableString marked=new SpannableString(literal);JSONArray delta=value.getJSONObject("difference").optJSONArray(side==0?"source":"target");
            if(delta!=null){long a=Math.max(first,delta.getLong(0)),z=Math.min(last,delta.getLong(1));if(a<z){
                int begin=literal.offsetByCodePoints(0,Math.toIntExact(a-first)),end=literal.offsetByCodePoints(0,Math.toIntExact(z-first));
                marked.setSpan(new BackgroundColorSpan(Color.argb(75,side==0?210:90,side==0?110:190,110)),begin,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }}
            texts[side].setText(marked);positions[side].setText(first+"–"+last+" · unit "+p.getLong("unitStart")+"–"+p.getLong("unitEnd"));
        }
    }
    private void structure(long offset){try{JSONObject value=comparison();navigate(value.getLong("unit"),value.optJSONObject("source")==null?0:value.getJSONObject("source").getLong("offset"),
        value.optJSONObject("target")==null?0:value.getJSONObject("target").getLong("offset"),offset);}catch(Exception error){failure(error);}}
    private void move(boolean forward){if(page==null||busy)return;try{
        long[] offsets=new long[2];boolean changed=false;
        for(int side=0;side<2;side++){JSONObject p=pane(side);if(p==null)continue;offsets[side]=forward?(p.isNull("nextOffset")?p.getLong("offset"):p.getLong("nextOffset")):p.getLong("previousOffset");changed|=offsets[side]!=p.getLong("offset");}
        if(changed)navigate(comparison().getLong("unit"),offsets[0],offsets[1],comparison().getLong("structureAfter"));
    }catch(Exception error){failure(error);}}
    private void navigate(long unit,long source,long target,long structure){if(disposed||dialog==null||busy)return;try{
        JSONObject q=request("compare").put("unit",unit).put("sourceOffset",source).put("targetOffset",target).put("maximumCharacters",PAGE);
        if(structure>=0)q.put("structureAfter",structure);busy=true;final long ticket=++generation;
        worker.execute(()->{try{JSONObject result=new JSONObject(file.request(q.toString()));NativeTextPane.verifyPinnedReply(q,result);
            JSONObject actual=result.getJSONObject("comparison");
            if(actual.getLong("unit")!=unit||structure>=0&&actual.getLong("structureAfter")!=structure||
                (actual.optJSONObject("source")==null?0:actual.getJSONObject("source").getLong("offset"))!=source||
                (actual.optJSONObject("target")==null?0:actual.getJSONObject("target").getLong("offset"))!=target)
                throw new IOException("The paired editorial cursor changed.");
            host.post(()->{if(disposed||dialog==null||ticket!=generation)return;busy=false;try{display(result);}catch(Exception error){failure(error);}});}
            catch(Exception error){host.post(()->{if(!disposed&&dialog!=null&&ticket==generation){busy=false;failure(error);}});}});
    }catch(Exception error){failure(error);}}
    private static boolean boundary(String text,int offset){return !(offset>0&&offset<text.length()&&Character.isLowSurrogate(text.charAt(offset))&&Character.isHighSurrogate(text.charAt(offset-1)));}
    private void choose(int side,boolean ask){if(disposed||dialog==null||busy||page==null)return;try{
        JSONObject p=pane(side);if(p==null)throw new IOException("This side has no retained passage.");
        String literal=p.getString("text");int a=Math.min(texts[side].getSelectionStart(),texts[side].getSelectionEnd()),z=Math.max(texts[side].getSelectionStart(),texts[side].getSelectionEnd());
        if(a<0||a>=z||z>literal.length()||!boundary(literal,a)||!boundary(literal,z)||!literal.contentEquals(texts[side].getText()))throw new IOException("Select the actual passage you want to inspect.");
        if(ask&&!page.optBoolean("conversationAvailable"))throw new IOException("This source grants inspection without owner conversation.");
        JSONObject q=request("select").put("textPath",p.getString("textPath")).put("sha256",p.getString("sha256"))
            .put("start",p.getLong("start")+literal.codePointCount(0,a)).put("end",p.getLong("start")+literal.codePointCount(0,z)).put("text",literal.substring(a,z)).put("ask",ask);
        busy=true;final long ticket=++generation;worker.execute(()->{try{JSONObject result=new JSONObject(file.request(q.toString()));NativeTextPane.verifyPinnedReply(q,result);host.post(()->{
            if(disposed||dialog==null||ticket!=generation)return;busy=false;try{if(ask){JSONObject prompt=result.getJSONObject("commandPrompt");dialog.dismiss();conversation.open(prompt);}
                else context.show(result.getJSONObject("selection").getJSONObject("textRange"));}catch(Exception error){failure(error);}});
        }catch(Exception error){host.post(()->{if(!disposed&&dialog!=null&&ticket==generation){busy=false;failure(error);}});}});
    }catch(Exception error){failure(error);}}
    private void failure(Exception error){if(status!=null)status.setText(String.valueOf(error.getMessage()));}
    @Override public void close(){disposed=true;generation++;host.post(()->{if(dialog!=null)dialog.dismiss();page=null;});}
}
