package org.asterion.runtime;

import android.app.AlertDialog;
import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import org.json.*;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;

/**
 * Visual authoring of the shared native workspace profile. The draft is local
 * to this view until Save; the host commits the complete tree and any new
 * local values in one revision-checked native author transaction.
 */
final class WorkspaceBuilder extends LinearLayout {
    interface Save { void apply(String id,JSONObject value,JSONArray added)throws Exception; }
    interface Action { void run()throws Exception; }
    interface Pick { void apply(Source source)throws Exception; }
    interface Read { void run()throws Exception; }
    private static final String[] TYPES={"text","binding","viewport","tool","relations","editor","revision","image","media","timeline","row","column"};
    private static final String[] TITLES={"Text","Value","Viewport","Operation","Relationships","Form","Reviewed revision","Image","Media","Timeline","Row","Column"};
    private final String owner,id;
    private final JSONObject draft;
    private final JSONArray catalog,pending=new JSONArray();
    private final boolean limited;
    private final Save save;
    private TextView status;
    private int selectedSection=0;
    private final java.util.Set<String> expanded=new java.util.HashSet<>();

    WorkspaceBuilder(Context context,String owner,JSONObject existing,JSONObject catalog,Save save)throws Exception{
        super(context);setOrientation(VERTICAL);
        this.owner=owner;this.save=save;this.catalog=catalog.getJSONArray("objects");limited=catalog.optBoolean("limited");
        if(existing==null){
            id=fresh("Workspace");
            draft=new JSONObject().put("version",1).put("kind","workspace").put("title","New workspace").put("navigation","tabs")
                .put("sections",new JSONArray().put(section("Overview")));
        }else{
            id=existing.getString("id");draft=new JSONObject(existing.getJSONObject("value").toString());
            if(!"workspace".equals(draft.optString("kind"))||draft.optInt("version")!=1)throw new IllegalArgumentException("Unsupported workspace version");
        }
        render();
    }
    private static String fresh(String prefix){return prefix+UUID.randomUUID().toString().replace("-","");}
    private JSONObject textNode(String title,String value)throws Exception{return new JSONObject().put("id",fresh("Node")).put("type","text").put("title",title).put("text",value).put("editable",true);}
    private JSONObject section(String title)throws Exception{return new JSONObject().put("id",fresh("Section")).put("title",title)
        .put("layout",new JSONObject().put("id",fresh("Layout")).put("type","column").put("children",new JSONArray().put(textNode("Notes","Enter the content here."))));}
    private LinearLayout column(LinearLayout into,int indent){
        LinearLayout row=new LinearLayout(getContext());row.setOrientation(VERTICAL);
        row.setPadding(dp(indent),dp(5),dp(4),dp(5));into.addView(row,new LayoutParams(-1,-2));return row;
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private void message(Exception e){if(status!=null)status.setText(String.valueOf(e.getMessage()));else Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
    private void action(LinearLayout into,String label,Action a){
        Button b=new Button(getContext());b.setAllCaps(false);b.setText(label);b.setContentDescription(label);
        b.setOnClickListener(v->{try{a.run();}catch(Exception e){message(e);}});into.addView(b,new LayoutParams(-1,-2));
    }
    private void compact(LinearLayout into,String label,Action a){
        Button b=new Button(getContext());b.setAllCaps(false);b.setText(label);b.setContentDescription(label);
        b.setMinWidth(0);b.setMinimumWidth(0);
        b.setOnClickListener(v->{try{a.run();}catch(Exception e){message(e);}});into.addView(b,new LayoutParams(0,-2,1));
    }
    private LinearLayout row(LinearLayout into){LinearLayout r=new LinearLayout(getContext());r.setOrientation(HORIZONTAL);into.addView(r,new LayoutParams(-1,-2));return r;}
    private TextView label(LinearLayout into,String title,boolean strong){
        TextView t=new TextView(getContext());t.setText(title);if(strong)t.setTypeface(null,android.graphics.Typeface.BOLD);
        t.setTextSize(strong?16:13);into.addView(t,new LayoutParams(-1,-2));return t;
    }
    private EditText field(LinearLayout into,String title,String value,boolean multi){
        label(into,title,false);EditText e=new EditText(getContext());e.setContentDescription(title);e.setSingleLine(!multi);
        if(multi){e.setMinLines(2);e.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);}
        e.setText(value);into.addView(e,new LayoutParams(-1,-2));return e;
    }
    private static String text(EditText e){return e.getText().toString();}
    private static String nonempty(EditText e)throws Exception{String t=text(e).trim();if(t.isEmpty()||t.length()>300)throw new IllegalArgumentException("Enter a nonempty label (maximum 300 characters)");return t;}
    private long number(EditText e,long lo,long hi)throws Exception{long n=Long.parseLong(text(e).trim());if(n<lo||n>hi)throw new IllegalArgumentException("Number must be between "+lo+" and "+hi);return n;}
    private void bindText(LinearLayout into,String label,JSONObject o,String key){
        EditText e=field(into,label,o.optString(key),false);
        e.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){try{o.put(key,s.toString());}catch(Exception ex){message(ex);}}
            public void afterTextChanged(Editable s){}
        });
    }
    private Spinner choices(LinearLayout into,String title,String[] names,int selected){
        label(into,title,false);Spinner sp=new Spinner(getContext());sp.setContentDescription(title);
        sp.setAdapter(new ArrayAdapter<String>(getContext(),android.R.layout.simple_spinner_dropdown_item,names));
        sp.setSelection(Math.max(0,selected));into.addView(sp,new LayoutParams(-1,-2));return sp;
    }
    private CheckBox check(LinearLayout into,String title,boolean selected){
        CheckBox b=new CheckBox(getContext());b.setText(title);b.setChecked(selected);b.setContentDescription(title);into.addView(b,new LayoutParams(-1,-2));return b;
    }
    private void dialog(String title,LinearLayout content,Action apply){
        ScrollView scroll=new ScrollView(getContext());scroll.addView(content);content.setPadding(dp(16),dp(8),dp(16),dp(8));
        AlertDialog d=new AlertDialog.Builder(getContext()).setTitle(title).setView(scroll).setNegativeButton("Cancel",null).setPositiveButton("Apply",null).create();
        d.setOnShowListener(v->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(b->{
            try{apply.run();d.dismiss();}catch(Exception e){Toast.makeText(getContext(),String.valueOf(e.getMessage()),Toast.LENGTH_LONG).show();}
        }));d.show();
    }
    private LinearLayout form(){LinearLayout content=new LinearLayout(getContext());content.setOrientation(VERTICAL);return content;}
    private void swap(JSONArray a,int i,int step)throws Exception{int j=i+step;if(j<0||j>=a.length())return;Object x=a.get(i);a.put(i,a.get(j));a.put(j,x);render();}
    private void remove(JSONArray a,int i)throws Exception{
        if(a.length()<=1)throw new IllegalArgumentException("Keep at least one item");
        new AlertDialog.Builder(getContext()).setTitle("Remove item?").setMessage("This removes the component from the interface, not its bound data.")
            .setNegativeButton("Cancel",null).setPositiveButton("Remove",(d,w)->{a.remove(i);try{render();}catch(Exception e){message(e);}}).show();
    }
    private void render()throws Exception{
        removeAllViews();status=label(this,"",false);
        bindText(this,"Workspace title",draft,"title");
        Spinner nav=choices(this,"Navigation",new String[]{"Tabs","Sidebar"},"sidebar".equals(draft.optString("navigation"))?1:0);
        nav.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(android.widget.AdapterView<?> p){}
            public void onItemSelected(android.widget.AdapterView<?> p,View v,int i,long l){try{draft.put("navigation",i==1?"sidebar":"tabs");}catch(Exception e){message(e);}}
        });
        if(limited)label(this,"Large or additional objects are not included in this visual source picker. Existing bindings are preserved.",false);
        JSONArray sections=draft.getJSONArray("sections");
        selectedSection=Math.min(selectedSection,sections.length()-1);
        String[] sectionLabels=new String[sections.length()];
        for(int i=0;i<sections.length();i++)sectionLabels[i]=(i+1)+". "+sections.getJSONObject(i).optString("title");
        final int at=selectedSection;JSONObject currentSection=sections.getJSONObject(at);
        action(this,"Choose section ("+(at+1)+"/"+sections.length()+")",()->
            new AlertDialog.Builder(getContext()).setTitle("Workspace sections").setItems(sectionLabels,(d,i)->{
                selectedSection=i;try{render();}catch(Exception e){message(e);}
            }).show());
        LinearLayout panel=column(this,0);label(panel,"Section "+(at+1),true);
        bindText(panel,"Section title",currentSection,"title");
        LinearLayout r=row(panel);
        compact(r,"Up",()->{if(at>0){selectedSection=at-1;swap(sections,at,-1);}});
        compact(r,"Down",()->{if(at+1<sections.length()){selectedSection=at+1;swap(sections,at,1);}});
        compact(r,"Remove",()->remove(sections,at));
        node(panel,currentSection.getJSONObject("layout"),null,-1,0);
        action(this,"Add section",()->{if(sections.length()>=128)throw new IllegalArgumentException("Maximum 128 sections");sections.put(section("New section"));selectedSection=sections.length()-1;render();});
        action(this,"Save workspace",()->{
            if(draft.optString("title").trim().isEmpty())throw new IllegalArgumentException("Enter a workspace title");
            // Do not install unused draft values after a component was removed.
            JSONArray added=new JSONArray();java.util.HashSet<String> addresses=new java.util.HashSet<>();
            collectAddresses(draft,addresses);
            for(int i=0;i<pending.length();i++){JSONObject o=pending.getJSONObject(i);if(addresses.contains(owner+"/"+o.getString("id")))added.put(o);}
            save.apply(id,new JSONObject(draft.toString()),added);
        });
    }
    private void collectAddresses(Object o,java.util.Set<String> out)throws Exception{
        if(o instanceof JSONObject){JSONObject j=(JSONObject)o;for(Iterator<String> it=j.keys();it.hasNext();){String k=it.next();Object v=j.get(k);if("source".equals(k)&&v instanceof String)out.add((String)v);collectAddresses(v,out);}}
        else if(o instanceof JSONArray){JSONArray a=(JSONArray)o;for(int i=0;i<a.length();i++)collectAddresses(a.get(i),out);}
    }
    private static String name(String type){for(int i=0;i<TYPES.length;i++)if(TYPES[i].equals(type))return TITLES[i];return type;}
    private void node(LinearLayout into,JSONObject n,JSONArray siblings,int at,int depth)throws Exception{
        if(depth>24)throw new IllegalArgumentException("Workspace nesting exceeds supported profile");
        LinearLayout panel=column(into,Math.min(12,depth*3));panel.setBackgroundColor(depth%2==0?0x0d8099aa:0x168099aa);
        String type=n.getString("type");
        label(panel,name(type)+("row".equals(type)||"column".equals(type)?"":": "+n.optString("title")),true);
        LinearLayout controls=row(panel);compact(controls,"Configure",()->configure(n));
        if(siblings!=null){
            compact(controls,"Up",()->swap(siblings,at,-1));compact(controls,"Down",()->swap(siblings,at,1));compact(controls,"Remove",()->remove(siblings,at));
        }
        if(depth<24){
            LinearLayout wrap=row(panel);
            for(String arrangement:new String[]{"row","column"})compact(wrap,"Wrap in "+arrangement,()->{
                JSONObject wrapper=new JSONObject().put("id",fresh("Layout")).put("type",arrangement)
                    .put("children",new JSONArray().put(new JSONObject(n.toString())));
                if(siblings==null)draft.getJSONArray("sections").getJSONObject(selectedSection).put("layout",wrapper);
                else siblings.put(at,wrapper);
                expanded.add(wrapper.getString("id"));render();
            });
        }
        if("row".equals(type)||"column".equals(type)){
            JSONArray children=n.getJSONArray("children");
            final String nodeId=n.getString("id");
            if(depth>0){
                boolean open=expanded.contains(nodeId);
                action(panel,(open?"Collapse ":"Expand ")+children.length()+" components",()->{
                    if(open)expanded.remove(nodeId);else expanded.add(nodeId);render();
                });
                if(!open)return;
            }
            for(int i=0;i<children.length();i++)node(panel,children.getJSONObject(i),children,i,depth+1);
            action(panel,"Add component",()->{
                if(children.length()>=64||depth>=24)throw new IllegalArgumentException("Container limit");
                new AlertDialog.Builder(getContext()).setTitle("Add component").setItems(TITLES,(d,which)->{
                    try{JSONObject child=newComponent(TYPES[which]);children.put(child);render();configure(child);}catch(Exception e){message(e);}
                }).show();
            });
        }else if(n.has("source"))label(panel,"Source: "+sourceLabel(n.optString("source"),n.optString("path","/value")),false);
    }
    private JSONObject newComponent(String type)throws Exception{
        if("text".equals(type))return textNode("Text","");
        JSONObject n=new JSONObject().put("id",fresh("Node")).put("type",type);
        if("row".equals(type)||"column".equals(type))return n.put("children",new JSONArray().put(textNode("Text","")));
        n.put("title",name(type));
        if("binding".equals(type))n.put("editable",false);
        if("tool".equals(type))n.put("label","Run operation").put("bindings",new JSONObject());
        if("viewport".equals(type))n.put("projection","text");
        if("timeline".equals(type))n.put("duration",100).put("stages",new JSONArray()
            .put(new JSONObject().put("title","Start").put("tick",0)).put(new JSONObject().put("title","End").put("tick",100)));
        return n;
    }
    private static class Source {
        String address,path,label,type;boolean writable;Object value;
        Source(String address,String path,String label,String type,boolean writable,Object value){this.address=address;this.path=path;this.label=label;this.type=type;this.writable=writable;this.value=value;}
        JSONObject binding()throws Exception{return new JSONObject().put("source",address).put("path",path);}
    }
    private JSONObject objectAt(String address){
        if(!address.startsWith(owner+"/"))return null;
        String id=address.substring(owner.length()+1);
        for(JSONArray a:new JSONArray[]{pending,catalog})for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o!=null&&id.equals(o.optString("id")))return o;}
        return null;
    }
    private String human(JSONObject o){
        JSONObject v=o.optJSONObject("value");
        String title=o.optString("title");
        if(title.isEmpty()&&v!=null)title=v.optString("title",v.optString("name",v.optString("label")));
        return title.isEmpty()?o.optString("id"):title;
    }
    private String sourceLabel(String address,String path){
        if(address.isEmpty())return "Not selected";
        JSONObject o=objectAt(address);String title=o==null?"Existing external source":human(o);
        return "/value".equals(path)?title:title+" · "+path.substring(Math.min(7,path.length())).replace('/',' ');
    }
    private boolean scalar(Object v){return v instanceof String||v instanceof Boolean||v instanceof Integer||v instanceof Long;}
    private boolean projected(Object v,String filter){
        if("scalar".equals(filter))return scalar(v);
        if("mesh".equals(filter))return v instanceof JSONObject&&((JSONObject)v).has("vertices");
        if("series".equals(filter))return v instanceof JSONArray&&((JSONArray)v).length()>=2&&((JSONArray)v).opt(0) instanceof Number;
        if("records".equals(filter))return v instanceof JSONArray&&(((JSONArray)v).length()==0||((JSONArray)v).opt(0) instanceof JSONObject);
        return true;
    }
    private void paths(List<Source> out,String address,String path,String label,String type,boolean writable,Object value,String filter,int depth)throws Exception{
        if(out.size()>=512)return;
        if(projected(value,filter))out.add(new Source(address,path,label,type,writable,value));
        if(depth>=3||!(value instanceof JSONObject))return;
        JSONObject o=(JSONObject)value;int n=0;
        for(Iterator<String> it=o.keys();it.hasNext()&&n<32;n++){
            String k=it.next();paths(out,address,path+"/"+k.replace("~","~0").replace("/","~1"),label+" · "+k,type,writable,o.get(k),filter,depth+1);
        }
    }
    private List<Source> sources(String filter,boolean editable)throws Exception{
        List<Source> result=new ArrayList<>();
        for(JSONArray a:new JSONArray[]{pending,catalog})for(int i=0;i<a.length();i++){
            JSONObject o=a.getJSONObject(i);String type=o.optString("type");
            boolean writable="editable".equals(o.optString("authority"))&&!o.has("schema")&&!"core:operator".equals(type);
            if(editable&&!writable)continue;
            String addr=owner+"/"+o.getString("id"),label=human(o);
            Object value=o.opt("value");
            if("media".equals(filter)){
                if(type.equals("media:clip")||type.equals("audio:signal"))result.add(new Source(addr,"/value",label,type,writable,value));
            }else if(filter.contains(":")){
                if(filter.equals(type))result.add(new Source(addr,"/value",label,type,writable,value));
            }else if("relation".equals(filter)){
                result.add(new Source(addr,"/value",label,type,writable,value));
            }else if(!"core:operator".equals(type)&&!"core:representation".equals(type)&&!type.equals("core:tool")&&!type.equals("core:editor")&&!type.equals("core:revision")){
                paths(result,addr,"/value",label,type,writable,value,filter,0);
            }
            if(result.size()>=512)break;
        }
        return result;
    }
    private void pick(String title,String filter,boolean editable,Pick callback)throws Exception{
        List<Source> candidates=sources(filter,editable);
        if(candidates.isEmpty())throw new IllegalArgumentException("No compatible local source. Create a value or add the source document first.");
        String[] labels=new String[candidates.size()];
        for(int i=0;i<labels.length;i++)labels[i]=candidates.get(i).label;
        new AlertDialog.Builder(getContext()).setTitle(title).setItems(labels,(d,which)->{
            try{callback.apply(candidates.get(which));}catch(Exception e){message(e);}
        }).show();
    }
    private void sourceField(LinearLayout into,JSONObject n,String title,String filter,boolean editable){
        TextView selected=label(into,title+": "+sourceLabel(n.optString("source"),n.optString("path","/value")),false);
        action(into,"Choose "+title.toLowerCase(java.util.Locale.ROOT),()->pick(title,filter,editable,s->{
            n.put("source",s.address).put("path",s.path);n.remove("from");selected.setText(title+": "+s.label);
        }));
        action(into,"Enter pinned source address",()->{
            LinearLayout form=form();EditText address=field(form,"Package/object",n.optString("source"),false);
            dialog("Pinned source",form,()->{String value=text(address).trim();
                if(!value.matches("[A-Za-z][A-Za-z0-9._-]{0,127}/[A-Za-z][A-Za-z0-9._-]{0,127}"))throw new IllegalArgumentException("Expected package/object address");
                n.put("source",value).put("path","/value");n.remove("from");selected.setText(title+": "+value);
            });
        });
    }
    private void manualSource(JSONObject n,TextView selected,boolean live)throws Exception{
        LinearLayout form=form();
        EditText address=field(form,"Package/object",n.optString("source"),false);
        EditText path=live?null:field(form,"Value path (JSON pointer)",n.optString("path","/value"),false);
        dialog(live?"Pinned live computation":"Pinned data source",form,()->{
            String value=text(address).trim();
            if(!value.matches("[A-Za-z][A-Za-z0-9._-]{0,127}/[A-Za-z][A-Za-z0-9._-]{0,127}"))throw new IllegalArgumentException("Expected package/object address");
            if(path!=null){
                String pointer=text(path).trim();
                if(!pointer.equals("/value")&&!pointer.startsWith("/value/"))throw new IllegalArgumentException("Use /value or a path within /value");
                n.put("path",pointer);
            }else n.remove("path");
            n.put("source",value);n.remove("from");
            if("viewport".equals(n.optString("type")))n.put("live",live);
            selected.setText("Source: "+value+(path==null?"":" · "+text(path).trim()));
        });
    }
    private void newValue(JSONObject n,TextView selected)throws Exception{
        LinearLayout form=form();EditText name=field(form,"Value name",n.optString("title","Parameter"),false);
        Spinner kind=choices(form,"Value type",new String[]{"Whole number","Text","Boolean"},0);
        EditText initial=field(form,"Initial value","0",false);
        dialog("Create editable value",form,()->{
            Object v;switch(kind.getSelectedItemPosition()){
                case 0:v=number(initial,-9007199254740991L,9007199254740991L);break;
                case 1:v=text(initial);break;
                default:if(!"true".equals(text(initial))&&!"false".equals(text(initial)))throw new IllegalArgumentException("Enter true or false");v=Boolean.valueOf(text(initial));break;
            }
            String id=fresh("Value");pending.put(new JSONObject().put("id",id).put("type","core:data").put("authority","editable")
                .put("title",nonempty(name)).put("refs",new JSONArray()).put("value",v));
            n.put("source",owner+"/"+id).put("path","/value").put("editable",true);
            selected.setText("Value source: "+nonempty(name));
        });
    }
    private void bindings(LinearLayout into,JSONObject n)throws Exception{
        JSONObject bindings=n.optJSONObject("bindings");if(bindings==null){bindings=new JSONObject();n.put("bindings",bindings);}
        final JSONObject b=bindings;
        LinearLayout current=column(into,4);Action refresh=()->{
            current.removeAllViews();
            for(Iterator<String> it=b.keys();it.hasNext();){String k=it.next();JSONObject v=b.getJSONObject(k);
                label(current,k+" ← "+sourceLabel(v.optString("source"),v.optString("path","/value")),false);
                action(current,"Remove binding "+k,()->{b.remove(k);configureBindingsRefresh(current,b);});
            }
        };
        refresh.run();
        action(into,"Bind operation input",()->{
            LinearLayout form=form();EditText param=field(form,"Input name","",false);
            dialog("Choose an input",form,()->{
                String name=nonempty(param);
                if(!name.matches("[A-Za-z][A-Za-z0-9._-]{0,127}"))throw new IllegalArgumentException("Invalid input name");
                pick("Choose input value","any",false,s->{b.put(name,s.binding());configureBindingsRefresh(current,b);});
            });
        });
        JSONObject literals=n.optJSONObject("inputs");if(literals==null){literals=new JSONObject();n.put("inputs",literals);}
        final JSONObject values=literals;
        LinearLayout fixed=column(into,4);literalRows(fixed,values);
        action(into,"Set fixed operation input",()->{
            LinearLayout form=form();EditText param=field(form,"Input name","",false);
            Spinner type=choices(form,"Input type",new String[]{"Whole number","Text","Boolean"},0);EditText value=field(form,"Input value","0",false);
            dialog("Fixed input",form,()->{
                String name=nonempty(param);if(!name.matches("[A-Za-z][A-Za-z0-9._-]{0,127}"))throw new IllegalArgumentException("Invalid input name");
                Object v;if(type.getSelectedItemPosition()==0)v=number(value,-9007199254740991L,9007199254740991L);
                else if(type.getSelectedItemPosition()==1)v=text(value);
                else{if(!"true".equals(text(value))&&!"false".equals(text(value)))throw new IllegalArgumentException("Enter true or false");v=Boolean.valueOf(text(value));}
                values.put(name,v);literalRows(fixed,values);
            });
        });
    }
    private void configureBindingsRefresh(LinearLayout current,JSONObject b)throws Exception{
        current.removeAllViews();
        for(Iterator<String> it=b.keys();it.hasNext();){String k=it.next();JSONObject v=b.getJSONObject(k);
            label(current,k+" ← "+sourceLabel(v.optString("source"),v.optString("path","/value")),false);
            action(current,"Remove binding "+k,()->{b.remove(k);configureBindingsRefresh(current,b);});
        }
    }
    private void literalRows(LinearLayout into,JSONObject v)throws Exception{
        into.removeAllViews();for(Iterator<String> it=v.keys();it.hasNext();){String k=it.next();
            label(into,k+" = "+String.valueOf(v.get(k)),false);action(into,"Remove fixed input "+k,()->{v.remove(k);literalRows(into,v);});
        }
    }
    private void configure(JSONObject original)throws Exception{
        JSONObject n=new JSONObject(original.toString());String type=n.getString("type");
        LinearLayout form=form();List<Read> read=new ArrayList<>();
        boolean container="row".equals(type)||"column".equals(type);
        if(container){
            Spinner layout=choices(form,"Arrangement",new String[]{"Horizontal row","Vertical column"},"row".equals(type)?0:1);
            read.add(()->n.put("type",layout.getSelectedItemPosition()==0?"row":"column"));
        }else{
            EditText title=field(form,"Component title",n.optString("title"),false);read.add(()->n.put("title",nonempty(title)));
        }
        EditText weight=field(form,"Relative size (1–16, blank = automatic)",n.optString("weight",""),false);
        read.add(()->{if(text(weight).trim().isEmpty())n.remove("weight");else n.put("weight",number(weight,1,16));});
        if(container){
            EditText breakpoint=field(form,"Row breakpoint (260–1800, blank = automatic)",n.optString("breakpoint",""),false);
            read.add(()->{if(text(breakpoint).trim().isEmpty())n.remove("breakpoint");else n.put("breakpoint",number(breakpoint,260,1800));});
        }
        if(!container){
            EditText height=field(form,"Minimum height (optional)",n.optString("minHeight",""),false);
            read.add(()->{if(text(height).trim().isEmpty())n.remove("minHeight");else n.put("minHeight",number(height,42,1000));});
        }
        switch(type){
            case "text":{
                EditText value=field(form,"Content",n.optString("text"),true);CheckBox editable=check(form,"Allow contextual text editing",n.optBoolean("editable"));
                read.add(()->{n.put("text",text(value)).put("editable",editable.isChecked());});break;
            }
            case "binding":{
                TextView selected=label(form,"Value source: "+sourceLabel(n.optString("source"),n.optString("path","/value")),false);
                action(form,"Choose value source",()->pick("Value source","scalar",false,s->{n.put("source",s.address).put("path",s.path);selected.setText("Value source: "+s.label);}));
                action(form,"Enter pinned value address",()->manualSource(n,selected,false));
                action(form,"Create editable value",()->newValue(n,selected));
                CheckBox editable=check(form,"Allow value editing",n.optBoolean("editable"));
                JSONObject r=n.optJSONObject("range");
                CheckBox range=check(form,"Integer adjustment buttons",r!=null);
                EditText min=field(form,"Minimum",r==null?"0":r.optString("min","0"),false),max=field(form,"Maximum",r==null?"100":r.optString("max","100"),false),step=field(form,"Step",r==null?"1":r.optString("step","1"),false);
                read.add(()->{if(n.optString("source").isEmpty())throw new IllegalArgumentException("Choose a value source");n.put("editable",editable.isChecked()||isPending(n.optString("source")));
                    if(range.isChecked())n.put("range",new JSONObject().put("min",number(min,-9007199254740991L,9007199254740991L)).put("max",number(max,-9007199254740991L,9007199254740991L)).put("step",number(step,1,9007199254740991L)));else n.remove("range");});break;
            }
            case "tool":{
                sourceField(form,n,"Operation","core:tool",false);
                EditText label=field(form,"Action label",n.optString("label","Run operation"),false);read.add(()->n.put("label",nonempty(label)));
                bindings(form,n);
                JSONObject out=n.optJSONObject("output");
                TextView selected=label(form,"Result: "+(out==null?"Transient":sourceLabel(out.optString("source"),out.optString("path","/value"))),false);
                action(form,"Choose saved result",()->pick("Editable result target","any",true,s->{n.put("output",s.binding());selected.setText("Result: "+s.label);}));
                action(form,"Keep result transient",()->{n.remove("output");selected.setText("Result: Transient");});break;
            }
            case "viewport":{
                String[] projections={"mesh","series","text","records"};int initial=0;for(int i=0;i<projections.length;i++)if(projections[i].equals(n.optString("projection")))initial=i;
                Spinner view=choices(form,"Projection",new String[]{"3D mesh","Numeric series","Text","Records"},initial);
                TextView selected=label(form,"Source: "+(n.has("from")?"Operation result":sourceLabel(n.optString("source"),n.optString("path","/value"))),false);
                action(form,"Choose data source",()->pick("Projection data",projections[view.getSelectedItemPosition()].equals("text")?"scalar":projections[view.getSelectedItemPosition()],false,s->{
                    n.put("source",s.address).put("path",s.path).put("live",false);n.remove("from");selected.setText("Source: "+s.label);
                }));
                action(form,"Choose live computation",()->pick("Exported core operator","core:operator",false,s->{
                    n.put("source",s.address).put("live",true);n.remove("path");n.remove("from");selected.setText("Live source: "+s.label);
                }));
                action(form,"Enter pinned data address",()->manualSource(n,selected,false));
                action(form,"Enter pinned live operator",()->manualSource(n,selected,true));
                action(form,"Choose operation result",()->pickToolNode(n,selected));
                bindings(form,n);EditText clock=field(form,"Clock input name (optional)",n.optString("clock"),false);
                JSONArray cols=n.optJSONArray("columns");StringBuilder c=new StringBuilder();if(cols!=null)for(int i=0;i<cols.length();i++){if(i>0)c.append(", ");c.append(cols.getString(i));}
                EditText columns=field(form,"Record columns (comma separated)",c.toString(),false);
                read.add(()->{n.put("projection",projections[view.getSelectedItemPosition()]);
                    if(text(clock).trim().isEmpty())n.remove("clock");else n.put("clock",text(clock).trim());
                    if("records".equals(n.optString("projection"))){JSONArray names=new JSONArray();for(String col:text(columns).split(","))if(!col.trim().isEmpty())names.put(col.trim());if(names.length()<1||names.length()>6)throw new IllegalArgumentException("Choose 1–6 record columns");n.put("columns",names);}
                });break;
            }
            case "relations":sourceField(form,n,"Knowledge source","relation",false);break;
            case "image":{sourceField(form,n,"Image source","media:image",false);EditText alt=field(form,"Image description",n.optString("alt"),false);read.add(()->n.put("alt",text(alt)));break;}
            case "media":sourceField(form,n,"Media source","media",false);break;
            case "editor":sourceField(form,n,"Form source","core:editor",false);break;
            case "revision":sourceField(form,n,"Revision source","core:revision",false);break;
            case "timeline":{
                EditText duration=field(form,"Duration in ticks",n.optString("duration","100"),false);
                JSONArray stages=n.getJSONArray("stages");LinearLayout area=column(form,4);List<EditText[]> fields=new ArrayList<>();
                Action add=()->{LinearLayout r=column(area,3);EditText[] pair={field(r,"Stage title","Stage",false),field(r,"Stage tick","0",false)};fields.add(pair);action(r,"Remove stage",()->{if(fields.size()<=1)throw new IllegalArgumentException("Keep one stage");fields.remove(pair);area.removeView(r);});};
                for(int i=0;i<stages.length();i++){add.run();JSONObject st=stages.getJSONObject(i);fields.get(i)[0].setText(st.optString("title"));fields.get(i)[1].setText(st.optString("tick"));}
                action(form,"Add stage",()->{if(fields.size()>=256)throw new IllegalArgumentException("Maximum 256 stages");add.run();});
                read.add(()->{long end=number(duration,1,1000000);JSONArray next=new JSONArray();for(EditText[] f:fields)next.put(new JSONObject().put("title",nonempty(f[0])).put("tick",number(f[1],0,end)));n.put("duration",end).put("stages",next);});break;
            }
            default:break;
        }
        dialog("Configure "+name(type),form,()->{
            for(Read r:read)r.run();
            if(!container&&!"text".equals(type)&&!"timeline".equals(type)&&!n.has("source")&&!n.has("from"))throw new IllegalArgumentException("Choose a source");
            // Replace the draft node only after the dialog is explicitly applied.
            List<String> keys=new ArrayList<>();for(Iterator<String> it=original.keys();it.hasNext();)keys.add(it.next());
            for(String key:keys)original.remove(key);
            for(Iterator<String> it=n.keys();it.hasNext();){String key=it.next();original.put(key,n.get(key));}
            render();
        });
    }
    private boolean isPending(String address){
        if(!address.startsWith(owner+"/"))return false;for(int i=0;i<pending.length();i++)if(address.equals(owner+"/"+pending.optJSONObject(i).optString("id")))return true;return false;
    }
    private void collectTools(JSONObject n,List<JSONObject> tools)throws Exception{
        if("tool".equals(n.optString("type")))tools.add(n);
        JSONArray a=n.optJSONArray("children");if(a!=null)for(int i=0;i<a.length();i++)collectTools(a.getJSONObject(i),tools);
    }
    private void pickToolNode(JSONObject n,TextView selected)throws Exception{
        List<JSONObject> tools=new ArrayList<>();JSONArray sections=draft.getJSONArray("sections");for(int i=0;i<sections.length();i++)collectTools(sections.getJSONObject(i).getJSONObject("layout"),tools);
        if(tools.isEmpty())throw new IllegalArgumentException("Add an operation component first");
        String[] labels=new String[tools.size()];for(int i=0;i<labels.length;i++)labels[i]=tools.get(i).optString("title");
        new AlertDialog.Builder(getContext()).setTitle("Operation result").setItems(labels,(d,i)->{try{
            n.remove("source");n.remove("path");n.put("from",tools.get(i).getString("id")).put("live",false);selected.setText("Operation result: "+labels[i]);
        }catch(Exception e){message(e);}}).show();
    }
}
