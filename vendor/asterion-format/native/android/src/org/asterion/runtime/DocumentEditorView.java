package org.asterion.runtime;

import android.content.Context;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Shared native document authoring surface. No specialist app or browser is required.
 * Host grants the writable local package, owns its handle and supplies external file pickers.
 * All edits and source compilation use the same revision-checked machine protocol.
 * Construct and close this view on the Android UI thread; do not share its session with a
 * concurrently mutating editor. Close this view before closing the package handle.
 */
public final class DocumentEditorView extends LinearLayout implements AutoCloseable {
    private final NativePackage file;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final TextView status;
    private final LinearLayout body;
    private final ScrollView scroll;
    private PackageView preview;
    private PackageView.InputPicker inputPicker;
    private PackageView.OutputPicker outputPicker;
    private java.util.concurrent.CompletableFuture<Void> previewDrained=java.util.concurrent.CompletableFuture.completedFuture(null);
    public void setInputPicker(PackageView.InputPicker picker){inputPicker=picker;}
    public void setOutputPicker(PackageView.OutputPicker picker){outputPicker=picker;}
    private View previewBack;
    private volatile boolean closed;
    private boolean busy,writable;
    private JSONObject state,manifest;
    private String redoTarget;
    private interface Action { void run() throws Exception; }
    private interface Work { JSONObject run() throws Exception; }
    private interface ResultAction { void run(JSONObject result) throws Exception; }

    public DocumentEditorView(Context context,NativePackage file) {
        super(context);
        this.file=file;
        setOrientation(VERTICAL);
        status=new TextView(context);addView(status,new LayoutParams(-1,-2));
        scroll=new ScrollView(context);
        body=new LinearLayout(context);body.setOrientation(VERTICAL);
        int p=dp(12);body.setPadding(p,p,p,p);
        scroll.addView(body);addView(scroll,new LayoutParams(-1,0,1));
        refresh();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private JSONObject method(String name) throws JSONException{return new JSONObject().put("method",name);}
    private JSONObject query(JSONObject request) throws Exception{return new JSONObject(file.request(request.toString()));}
    private String revision() throws JSONException{return state.getString("revision");}
    private String owner() throws JSONException{return manifest.getString("id");}
    private void error(Exception e){status.setText("Error: "+e.getMessage());}
    private void perform(Work work,ResultAction then){
        if(closed||busy)return;
        busy=true;status.setText("Working");
        final java.util.concurrent.CompletableFuture<Void> ready=previewDrained;
        worker.execute(()->{
            if(closed)return;
            try{
                ready.join();
                if(closed)return;
                JSONObject result=work.run();
                post(()->{
                    if(closed)return;
                    busy=false;status.setText("");
                    try{then.run(result);}catch(Exception e){error(e);}
                });
            }catch(Exception e){post(()->{if(!closed){busy=false;error(e);}});}
        });
    }
    private void button(LinearLayout into,String text,Action action){
        Button b=new Button(getContext());b.setAllCaps(false);b.setText(text);
        b.setOnClickListener(v->{if(!busy&&!closed){try{action.run();}catch(Exception e){error(e);}}});
        into.addView(b,new LayoutParams(-1,-2));
    }
    private void label(LinearLayout into,String text){
        TextView t=new TextView(getContext());t.setText(text);t.setTextIsSelectable(true);
        into.addView(t,new LayoutParams(-1,-2));
    }
    private EditText field(LinearLayout into,String name,String text,boolean multiple){
        label(into,name);
        EditText e=new EditText(getContext());e.setContentDescription(name);e.setSingleLine(!multiple);
        if(multiple){e.setMinLines(2);e.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);}
        e.setText(text);into.addView(e,new LayoutParams(-1,-2));return e;
    }
    private static String text(EditText e){return e.getText().toString();}
    private void reset(String title){
        releasePreview();
        scroll.setVisibility(View.VISIBLE);body.removeAllViews();scroll.scrollTo(0,0);
        label(body,title);
    }
    private void releasePreview(){
        if(preview!=null){
            PackageView previous=preview;preview=null;removeView(previous);
            java.util.concurrent.CompletableFuture<Void> drained=new java.util.concurrent.CompletableFuture<>();
            previewDrained=java.util.concurrent.CompletableFuture.allOf(previewDrained,drained);
            previous.closeWithRelease(()->drained.complete(null));
        }
        if(previewBack!=null){removeView(previewBack);previewBack=null;}
    }
    private JSONObject object(String id,String type,Object value) throws JSONException{
        return new JSONObject().put("id",id).put("type",type).put("refs",new JSONArray())
            .put("authority","editable").put("value",value);
    }
    private JSONObject mutation(String expected) throws JSONException{return method("author").put("expected",expected);}
    /** Refresh the authoritative package root. Unsaved fields are discarded only on explicit navigation. */
    public void refresh(){
        if(closed||busy)return;
        releasePreview();scroll.setVisibility(View.VISIBLE);
        perform(()->{
            query(method("root"));
            JSONObject s=query(method("inspect"));
            return s.put("writable",query(method("capabilities")).getJSONObject("grants").optBoolean("edit"));
        },s->{state=s;manifest=s.getJSONObject("manifest");writable=s.optBoolean("writable");index();});
    }
    private void commit(JSONObject q){
        perform(()->query(q),r->{redoTarget=null;refresh();});
    }
    private void index() throws Exception{
        reset(owner()+" · "+manifest.getString("profile"));
        label(body,"Revision "+revision());
        if(writable){
            button(body,"New workspace",()->workspace(null));
            button(body,"New publication",()->publication(null));
            button(body,"New document-defined editor",this::declareEditor);
            button(body,"New page",()->page(null));
            button(body,"New table",()->table(null,null));
            button(body,"New object",()->valueEditor(null));
            button(body,"Add source",this::source);
            if(!manifest.isNull("parent")&&manifest.has("parent")){
                button(body,"Undo",()->{
                    JSONObject q=method("undo").put("expected",revision());
                    perform(()->query(q),r->{redoTarget=r.getString("previous");refresh();});
                });
            }
            if(redoTarget!=null){
                button(body,"Redo",()->{
                    JSONObject q=method("redo").put("expected",revision()).put("target",redoTarget);
                    perform(()->query(q),r->{redoTarget=null;refresh();});
                });
            }
        }else label(body,"Read-only package");
        button(body,"Preview",()->showPreview(null));
        button(body,"Revision history",()->perform(()->query(method("history").put("limit",64)),r->{
            reset("Revision history");button(body,"Objects",this::refresh);
            JSONArray revisions=r.optJSONArray("items");
            label(body,revisions==null?r.toString(2):revisions.toString(2));
        }));
        button(body,"Refresh",this::refresh);
        JSONObject objects=manifest.getJSONObject("objects");
        if(objects.length()==0)label(body,"Empty document");
        for(Iterator<String> it=objects.keys();it.hasNext();){
            String id=it.next();button(body,id,()->perform(()->query(method("object").put("id",id)),this::inspectObject));
        }
    }
    private void inspectObject(JSONObject o) throws Exception{
        String id=o.getString("id"),type=o.getString("type");
        reset(id+" · "+type);button(body,"Objects",this::refresh);
        button(body,"Preview object",()->showPreview(id));
        if(writable&&"editable".equals(o.optString("authority"))&&!o.has("schema")&&!"core:operator".equals(type)){
            JSONObject v=o.optJSONObject("value");
            if("core:representation".equals(type)&&v!=null){
                if("page".equals(v.optString("kind")))button(body,"Edit page",()->page(o));
                if("publication".equals(v.optString("kind")))button(body,"Edit publication",()->publication(o));
                if("workspace".equals(v.optString("kind")))button(body,"Edit workspace",()->workspace(o));
                if("table".equals(v.optString("kind"))&&v.has("source")&&!v.has("entry")){
                    String address=v.getString("source"),prefix=owner()+"/";
                    if(address.startsWith(prefix))button(body,"Edit table cells",()->perform(
                        ()->query(method("object").put("id",address.substring(prefix.length()))),
                        data->{if(!"editable".equals(data.optString("authority"))||data.has("schema"))
                            throw new IllegalArgumentException("Table source is read-only");table(o,data);}));
                }
            }
            button(body,"Edit structured value",()->valueEditor(o));
        }
        label(body,o.toString(2));
    }
    private void showPreview(String id){
        perform(()->{
            if(id!=null)query(method("select").put("id",id));
            return query(method("inspect"));
        },r->{
            reset("Native preview");
            button(body,"Back to objects",this::refresh);
            // Keep the navigation button visible while the shared native view fills the rest.
            View back=body.getChildAt(body.getChildCount()-1);
            body.removeView(back);
            scroll.setVisibility(View.GONE);
            // Use a button outside the preview; remove it with the preview on return.
            preview=new PackageView(getContext(),file);
            preview.setInputPicker(inputPicker);preview.setOutputPicker(outputPicker);
            previewBack=back;addView(back,new LayoutParams(-1,-2));
            addView(preview,new LayoutParams(-1,0,1));
            back.setOnClickListener(v->{if(!closed&&!busy)refresh();});
        });
    }
    private void workspace(JSONObject existing) throws Exception{
        final String expected=revision(),packageId=owner();
        final JSONObject index=manifest.getJSONObject("objects");
        perform(()->{
            JSONArray objects=new JSONArray();long bytes=0;boolean limited=false;
            for(Iterator<String> it=index.keys();it.hasNext();){
                if(objects.length()>=256||bytes>2*1024*1024){limited=true;break;}
                JSONObject o=query(method("object").put("id",it.next()));
                String type=o.optString("type");
                if(!type.startsWith("core:")&&!type.equals("media:image")&&!type.equals("media:clip")&&!type.equals("audio:signal"))continue;
                int length=o.toString().length();
                if(length>256*1024){limited=true;continue;}
                objects.put(o);bytes+=length;
            }
            return new JSONObject().put("objects",objects).put("limited",limited);
        },catalog->{
            reset(existing==null?"Create a native workspace":"Edit native workspace");
            button(body,"Discard / objects",this::refresh);
            android.widget.CheckBox home=new android.widget.CheckBox(getContext());
            home.setText("Set as opening representation (leave unchanged otherwise)");
            home.setChecked(false);
            body.addView(home,new LayoutParams(-1,-2));
            WorkspaceBuilder builder=new WorkspaceBuilder(getContext(),packageId,existing,catalog,(id,value,added)->{
                JSONObject q=mutation(expected);
                if(existing==null){
                    added.put(object(id,"core:representation",value));
                    q.put("objects",added);
                }else{
                    q.put("objects",added).put("edits",new JSONArray().put(new JSONObject().put("id",id).put("value",value)));
                }
                if(home.isChecked())q.put("home",id);
                commit(q);
            });
            body.addView(builder,new LayoutParams(-1,-2));
        });
    }
    private void declareEditor() throws Exception{
        reset("New document-defined editor");button(body,"Discard / objects",this::refresh);
        final String expected=revision();
        EditText id=field(body,"Editor object ID","Parameters",false);
        EditText title=field(body,"Editor title","Edit parameters",false);
        LinearLayout rows=new LinearLayout(getContext());rows.setOrientation(VERTICAL);body.addView(rows);
        List<EditText[]> fields=new ArrayList<>();
        Action add=()->{
            if(fields.size()>=24)throw new IllegalArgumentException("Maximum 24 controls");
            LinearLayout row=new LinearLayout(getContext());row.setOrientation(VERTICAL);rows.addView(row);
            EditText[] f={field(row,"Field name","field"+(fields.size()+1),false),field(row,"Label","Parameter",false),
                field(row,"Local source object","",false),field(row,"Value path","/value",false),field(row,"Minimum","-100",false),field(row,"Maximum","100",false)};
            fields.add(f);
            button(row,"Remove control",()->{fields.remove(f);rows.removeView(row);});
        };
        add.run();button(body,"Add integer control",add);
        button(body,"Save editor",()->{
            JSONArray controls=new JSONArray();
            for(EditText[] f:fields){
                String source=text(f[2]).trim();if(!source.contains("/"))source=owner()+"/"+source;
                controls.put(new JSONObject().put("kind","integer").put("name",text(f[0])).put("label",text(f[1])).put("source",source)
                    .put("path",text(f[3])).put("min",Long.parseLong(text(f[4]))).put("max",Long.parseLong(text(f[5]))));
            }
            commit(mutation(expected).put("objects",new JSONArray().put(object(text(id),"core:editor",
                new JSONObject().put("version",1).put("title",text(title)).put("fields",controls)))));
        });
    }
    private void source() throws Exception{
        reset("Add checked source");
        button(body,"Discard / objects",this::refresh);
        final String expected=revision();
        EditText src=field(body,"Asterion source","asterion 2; package "+owner()+" "+manifest.getString("profile")+";\n",true);
        button(body,"Compile and save",()->commit(method("semanticModify").put("expected",expected).put("source",text(src))));
    }
    private Object parse(String raw) throws JSONException {
        JSONTokener t=new JSONTokener(raw);
        Object value=t.nextValue();
        if(t.nextClean()!=0)throw new JSONException("Trailing content");
        return value;
    }
    private static String literal(Object value){
        if(value==null||value==JSONObject.NULL)return "null";
        if(value instanceof String)return JSONObject.quote((String)value);
        return value.toString();
    }
    private void valueEditor(JSONObject existing) throws Exception{
        reset(existing==null?"New typed object":"Edit structured value");button(body,"Discard / objects",this::refresh);
        String expected=revision();
        EditText id=field(body,"Object ID",existing==null?"":existing.getString("id"),false);
        EditText type=field(body,"Type",existing==null?"core:data":existing.getString("type"),false);
        if(existing!=null){id.setEnabled(false);type.setEnabled(false);}
        EditText value=field(body,"JSON value",existing==null?"{}":literal(existing.get("value")),true);
        button(body,"Save object",()->{
            Object v=parse(text(value));JSONObject q=mutation(expected);
            if(existing==null)q.put("objects",new JSONArray().put(object(text(id),text(type),v)));
            else q.put("edits",new JSONArray().put(new JSONObject().put("id",text(id)).put("value",v)));
            commit(q);
        });
    }
    private static final class Block {
        final JSONObject original; final LinearLayout row; EditText text,target;
        Block(JSONObject original,LinearLayout row){this.original=original;this.row=row;}
    }
    private void addBlock(LinearLayout into,List<Block> blocks,JSONObject value) throws Exception{
        if(blocks.size()>=256)throw new IllegalArgumentException("Maximum 256 blocks in this editor");
        LinearLayout row=new LinearLayout(getContext());row.setOrientation(VERTICAL);
        into.addView(row,new LayoutParams(-1,-2));
        Block b=new Block(value,row);blocks.add(b);
        String kind=value.optString("kind");
        if("object".equals(kind)){
            b.text=field(row,"Link label",value.optString("label"),false);
            b.target=field(row,"Target object address",value.optString("target"),false);
        }else if("paragraph".equals(kind)||"heading".equals(kind)||"bullet".equals(kind)){
            b.text=field(row,kind,value.optString("text"),"paragraph".equals(kind));
        }else label(row,"divider".equals(kind)?"Divider":"Preserved block: "+value.toString());
        button(row,"Remove block",()->{blocks.remove(b);into.removeView(row);});
    }
    private static final class PublicationBlock {
        final JSONObject original; final LinearLayout row; EditText text,label,source,path,columns;
        CheckBox editable;
        PublicationBlock(JSONObject value,LinearLayout row){this.original=value;this.row=row;}
    }
    private void publicationBlock(LinearLayout into,List<PublicationBlock> blocks,JSONObject value) throws Exception{
        if(blocks.size()>=256)throw new IllegalArgumentException("Maximum 256 blocks");
        LinearLayout row=new LinearLayout(getContext());row.setOrientation(VERTICAL);into.addView(row,new LayoutParams(-1,-2));
        PublicationBlock b=new PublicationBlock(value,row);blocks.add(b);
        String kind=value.getString("kind");label(row,kind.substring(0,1).toUpperCase()+kind.substring(1));
        if("heading".equals(kind)||"lead".equals(kind)||"paragraph".equals(kind)||"quote".equals(kind)||"caption".equals(kind)||"formula".equals(kind)||"bullet".equals(kind)){
            b.text=field(row,"Text",value.optString("text"),true);
        }else if("link".equals(kind)){
            b.label=field(row,"Link label",value.optString("label"),false);
            b.source=field(row,"Destination",value.optString("target"),false);
        }else if("editor".equals(kind)){
            b.source=field(row,"Editor object",value.optString("source"),false);
        }else if("binding".equals(kind)||"image".equals(kind)||"series".equals(kind)||"table".equals(kind)){
            if("binding".equals(kind))b.label=field(row,"Label",value.optString("label"),false);
            b.source=field(row,"Source object",value.optString("source"),false);
            if(!"image".equals(kind))b.path=field(row,"Value path",value.optString("path","/value"),false);
            if("binding".equals(kind)){b.editable=new CheckBox(getContext());b.editable.setText("Allow contextual editing");b.editable.setChecked(value.optBoolean("editable"));row.addView(b.editable);}
            if("table".equals(kind)){JSONArray cols=value.optJSONArray("columns");StringBuilder names=new StringBuilder();if(cols!=null)for(int i=0;i<cols.length();i++){if(i>0)names.append(", ");names.append(cols.getString(i));}b.columns=field(row,"Column names (comma separated)",names.toString(),false);}
        }else if(!"divider".equals(kind))label(row,"Advanced block preserved. Use structured editor to change it.");
        button(row,"Move up",()->{int i=blocks.indexOf(b);if(i>0){blocks.remove(i);blocks.add(i-1,b);into.removeView(row);into.addView(row,i-1);}});
        button(row,"Remove block",()->{blocks.remove(b);into.removeView(row);});
    }
    private void publication(JSONObject existing) throws Exception{
        reset(existing==null?"New publication":"Edit publication");
        button(body,"Discard / objects",this::refresh);
        String expected=revision();
        JSONObject value=existing==null?new JSONObject().put("kind","publication").put("blocks",new JSONArray()):
            new JSONObject(existing.getJSONObject("value").toString());
        EditText id=field(body,"Publication ID",existing==null?"Publication":existing.getString("id"),false);
        if(existing!=null)id.setEnabled(false);
        EditText title=field(body,"Title",value.optString("title"),false);
        EditText kicker=field(body,"Section / collection label",value.optString("kicker"),false);
        EditText subtitle=field(body,"Subtitle",value.optString("subtitle"),true);
        label(body,"Presentation theme");
        Spinner themes=new Spinner(getContext());String[] names={"ivory","midnight","blueprint"};
        themes.setAdapter(new ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,names));
        for(int i=0;i<names.length;i++)if(names[i].equals(value.optString("theme")))themes.setSelection(i);
        body.addView(themes);
        CheckBox home=new CheckBox(getContext());home.setText("Use as document home");home.setChecked(false);body.addView(home);
        LinearLayout area=new LinearLayout(getContext());area.setOrientation(VERTICAL);body.addView(area);
        List<PublicationBlock> blocks=new ArrayList<>();
        JSONArray before=value.getJSONArray("blocks");
        if(before.length()>256)throw new IllegalArgumentException("Use structured editor for long publications");
        for(int i=0;i<before.length();i++)publicationBlock(area,blocks,before.getJSONObject(i));
        for(String kind:new String[]{"heading","lead","paragraph","quote","caption","formula","bullet","divider","link","binding","image","series","table","editor"}){
            button(body,"Add "+kind,()->publicationBlock(area,blocks,new JSONObject().put("kind",kind)));
        }
        button(body,"Save publication",()->{
            JSONArray contents=new JSONArray();
            for(PublicationBlock b:blocks){
                JSONObject block=new JSONObject(b.original.toString());String kind=block.getString("kind");
                if(b.text!=null)block.put("text",text(b.text));
                if(b.label!=null)block.put("label",text(b.label));
                if(b.source!=null){
                    String source=text(b.source).trim();if(!source.contains("/"))source=owner()+"/"+source;
                    block.put("link".equals(kind)?"target":"source",source);
                }
                if(b.path!=null)block.put("path",text(b.path));
                if(b.editable!=null)block.put("editable",b.editable.isChecked());
                if(b.columns!=null){JSONArray cols=new JSONArray();for(String col:text(b.columns).split(",")){if(!col.trim().isEmpty())cols.put(col.trim());}block.put("columns",cols);}
                contents.put(block);
            }
            value.put("title",text(title)).put("kicker",text(kicker)).put("subtitle",text(subtitle)).put("theme",String.valueOf(themes.getSelectedItem())).put("blocks",contents);
            JSONObject q=mutation(expected);
            if(existing==null)q.put("objects",new JSONArray().put(object(text(id),"core:representation",value)));
            else q.put("edits",new JSONArray().put(new JSONObject().put("id",text(id)).put("value",value)));
            if(home.isChecked())q.put("home",text(id));
            commit(q);
        });
    }
    private void page(JSONObject existing) throws Exception{
        reset(existing==null?"New page":"Edit page");
        button(body,"Discard / objects",this::refresh);
        String expected=revision();
        JSONObject value=existing==null?new JSONObject().put("kind","page").put("blocks",new JSONArray()):
            new JSONObject(existing.getJSONObject("value").toString());
        EditText id=field(body,"Page ID",existing==null?"":existing.getString("id"),false);
        if(existing!=null)id.setEnabled(false);
        EditText title=field(body,"Page title",value.optString("title"),false);
        CheckBox home=new CheckBox(getContext());home.setText("Use as document home");body.addView(home);
        LinearLayout area=new LinearLayout(getContext());area.setOrientation(VERTICAL);body.addView(area);
        List<Block> blocks=new ArrayList<>();
        JSONArray before=value.getJSONArray("blocks");
        if(before.length()>256)throw new IllegalArgumentException("Use structured editor for pages over 256 blocks");
        for(int i=0;i<before.length();i++)addBlock(area,blocks,before.getJSONObject(i));
        for(String kind:new String[]{"heading","paragraph","bullet","object","divider"}){
            button(body,"Add "+("object".equals(kind)?"link":kind),()->addBlock(area,blocks,new JSONObject().put("kind",kind)));
        }
        button(body,"Save page",()->{
            JSONArray contents=new JSONArray();
            for(Block b:blocks){
                JSONObject block=new JSONObject(b.original.toString());
                String kind=block.getString("kind");
                if("object".equals(kind)){
                    String target=text(b.target);
                    if(!target.startsWith(owner()+"/"))throw new IllegalArgumentException("Use a local object address: "+owner()+"/ID");
                    block.put("label",text(b.text)).put("target",target);
                }else if(b.text!=null)block.put("text",text(b.text));
                contents.put(block);
            }
            value.put("title",text(title)).put("blocks",contents);
            JSONObject q=mutation(expected);
            if(existing==null)q.put("objects",new JSONArray().put(object(text(id),"core:representation",value)));
            else q.put("edits",new JSONArray().put(new JSONObject().put("id",text(id)).put("value",value)));
            if(home.isChecked())q.put("home",text(id));
            commit(q);
        });
    }
    private void addRow(LinearLayout grid,List<EditText> columns,List<List<EditText>> rows,JSONObject data) throws Exception{
        if(rows.size()>=100)throw new IllegalArgumentException("Maximum 100 rows in this visual editor");
        LinearLayout row=new LinearLayout(getContext());row.setOrientation(HORIZONTAL);grid.addView(row);
        List<EditText> cells=new ArrayList<>();
        for(EditText column:columns){
            EditText cell=new EditText(getContext());cell.setSingleLine(true);cell.setMinWidth(dp(100));
            cell.setContentDescription("Cell "+text(column));cell.setText(data==null?"null":literal(data.get(text(column))));
            row.addView(cell,new LayoutParams(dp(140),-2));cells.add(cell);
        }
        rows.add(cells);
        Button remove=new Button(getContext());remove.setAllCaps(false);remove.setText("Remove");
        remove.setOnClickListener(v->{if(!busy){rows.remove(cells);grid.removeView(row);}});row.addView(remove);
    }
    private void table(JSONObject representation,JSONObject data) throws Exception{
        reset(representation==null?"New table":"Edit table cells");button(body,"Discard / objects",this::refresh);
        final String expected=revision();
        EditText id=field(body,"Table ID",representation==null?"":representation.getString("id"),false);
        EditText title=field(body,"Table title",representation==null?"":representation.getJSONObject("value").optString("title"),false);
        EditText dataId=field(body,"Record object ID",data==null?"":data.getString("id"),false);
        if(representation!=null){id.setEnabled(false);dataId.setEnabled(false);}
        JSONArray old=data==null?new JSONArray():data.getJSONArray("value");
        LinkedHashSet<String> keys=new LinkedHashSet<>();
        if(old.length()>100)throw new IllegalArgumentException("Use structured editor for tables over 100 rows");
        if(old.length()==0){keys.add("Name");keys.add("Value");}
        else{
            JSONObject first=old.getJSONObject(0);
            for(Iterator<String> it=first.keys();it.hasNext();)keys.add(it.next());
            if(keys.isEmpty()||keys.size()>12)throw new IllegalArgumentException("Use structured editor for non-rectangular or wide tables");
            for(int i=0;i<old.length();i++){JSONObject row=old.getJSONObject(i);
                if(row.length()!=keys.size())throw new IllegalArgumentException("Use structured editor for non-rectangular tables");
                for(String k:keys)if(!row.has(k))throw new IllegalArgumentException("Use structured editor for non-rectangular tables");
            }
        }
        label(body,"Cells contain JSON values: e.g. 12, true, or \"text\".");
        HorizontalScrollView horizontal=new HorizontalScrollView(getContext());
        LinearLayout grid=new LinearLayout(getContext());grid.setOrientation(VERTICAL);horizontal.addView(grid);body.addView(horizontal);
        LinearLayout headers=new LinearLayout(getContext());headers.setOrientation(HORIZONTAL);grid.addView(headers);
        List<EditText> columns=new ArrayList<>();List<List<EditText>> rows=new ArrayList<>();
        for(String key:keys){
            EditText column=new EditText(getContext());column.setSingleLine(true);column.setText(key);column.setContentDescription("Column name");
            headers.addView(column,new LayoutParams(dp(140),-2));columns.add(column);
        }
        for(int i=0;i<old.length();i++)addRow(grid,columns,rows,old.getJSONObject(i));
        button(body,"Add row",()->addRow(grid,columns,rows,null));
        button(body,"Add column",()->{
            if(columns.size()>=12)throw new IllegalArgumentException("Maximum 12 columns in this editor");
            if(!rows.isEmpty())throw new IllegalArgumentException("Add columns before adding rows; use structured editor for schema changes");
            EditText column=new EditText(getContext());column.setSingleLine(true);column.setText("Column"+(columns.size()+1));column.setContentDescription("Column name");
            headers.addView(column,new LayoutParams(dp(140),-2));columns.add(column);
        });
        CheckBox home=new CheckBox(getContext());home.setText("Use as document home");body.addView(home);
        button(body,"Save table",()->{
            LinkedHashSet<String> unique=new LinkedHashSet<>();
            for(EditText column:columns){String name=text(column).trim();if(name.isEmpty()||!unique.add(name))throw new IllegalArgumentException("Column names must be nonempty and unique");}
            JSONArray records=new JSONArray();
            for(List<EditText> cells:rows){JSONObject record=new JSONObject();
                for(int i=0;i<columns.size();i++)record.put(text(columns.get(i)).trim(),parse(text(cells.get(i))));
                records.put(record);
            }
            JSONObject value=representation==null?new JSONObject().put("kind","table").put("source",owner()+"/"+text(dataId)):
                new JSONObject(representation.getJSONObject("value").toString());
            value.put("title",text(title));JSONObject q=mutation(expected);
            if(representation==null)q.put("objects",new JSONArray().put(object(text(dataId),"core:data",records)).put(object(text(id),"core:representation",value)));
            else q.put("edits",new JSONArray().put(new JSONObject().put("id",text(dataId)).put("value",records)).put(new JSONObject().put("id",text(id)).put("value",value)));
            if(home.isChecked())q.put("home",text(id));commit(q);
        });
    }
    @Override public void close(){closeWithRelease(null);}
    public void closeWithRelease(Runnable release){
        if(closed){if(release!=null)throw new IllegalStateException("Editor already closed");return;}
        closed=true;releasePreview();
        final java.util.concurrent.CompletableFuture<Void> ready=previewDrained;
        try{file.cancel();}finally{
            worker.execute(()->ready.whenComplete((ignored,error)->{if(release!=null)release.run();}));
            worker.shutdown();
        }
    }
}
