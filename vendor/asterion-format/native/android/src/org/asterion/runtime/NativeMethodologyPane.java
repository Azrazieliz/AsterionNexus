package org.asterion.runtime;

import android.content.Context;
import android.widget.*;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import org.json.*;
import java.util.*;
import java.io.IOException;

/** Selection-only projection of an actual pinned K02 profile. It emits the
 * existing produce-request roles, not a second taxonomy or a textual prompt. */
final class NativeMethodologyPane {
    private static final class Choice {
        final String id, kind, label;
        final boolean literal;
        Choice(String id,String kind,String label){this(id,kind,label,false);}
        Choice(String id,String kind,String label,boolean literal){this.id=id;this.kind=kind;this.label=label;this.literal=literal;}
    }
    private final Context context;
    private final JSONObject descriptor,fixed;
    private final boolean fixedSelections,fixedControls,distinct;
    private final long maximum;
    private final int minimum;
    private final LinkedHashMap<String,Branch> branches=new LinkedHashMap<>();
    private final LinearLayout root, selected;
    private final Spinner picker;
    private final TextView count;
    private final EditText search;
    private final ArrayList<Choice> choices=new ArrayList<>(), visible=new ArrayList<>(), slots=new ArrayList<>();
    private final LinkedHashMap<String,Double> scores=new LinkedHashMap<>();
    private final Set<String> autonomous=new HashSet<>();
    private final Set<String> allowedKinds=new HashSet<>();
    private JSONArray views;

    NativeMethodologyPane(Context context,JSONObject descriptor,JSONObject defaults,JSONObject fixedInputs)throws Exception{
        this.context=context;this.descriptor=descriptor;
        fixed=fixedInputs==null?new JSONObject():new JSONObject(fixedInputs.toString());
        fixedSelections=fixed.has("selections");fixedControls=fixed.has("controls");
        distinct=descriptor.optBoolean("distinctWithinCandidate",false);
        JSONArray authored=descriptor.optJSONArray("allowedKinds");
        if(authored==null){Collections.addAll(allowedKinds,"fixed","constrained","wildcard");if(descriptor.optBoolean("openLiteral",false))allowedKinds.add("literal");}
        else for(int i=0;i<authored.length();i++){
            String kind=authored.getString(i);
            if(!Arrays.asList("fixed","constrained","wildcard","literal").contains(kind)||!allowedKinds.add(kind))throw new IOException("Invalid signed Methodology selection mode.");
        }
        if(allowedKinds.contains("literal")&&!descriptor.optBoolean("openLiteral",false))throw new IOException("This Methodology does not expose a native literal constructor.");
        maximum=descriptor.isNull("maximumTerms")?Long.MAX_VALUE:descriptor.getLong("maximumTerms");
        minimum=descriptor.optInt("minimumTerms",1);
        if(minimum<0||maximum<0||maximum<minimum)throw new IOException("Invalid Methodology slot policy.");
        root=new LinearLayout(context);root.setOrientation(LinearLayout.VERTICAL);
        selected=new LinearLayout(context);selected.setOrientation(LinearLayout.VERTICAL);
        JSONObject nodes=descriptor.getJSONObject("nodes"), entries=descriptor.getJSONObject("entries");
        JSONArray roots=descriptor.getJSONArray("roots");
        index(roots,nodes,entries);
        views=descriptor.optJSONArray("views");
        if(views!=null)for(int i=0;i<views.length();i++){
            JSONObject row=views.getJSONObject(i);
            if(row.getInt("eligibleCount")==0||!"constrained".equals(row.getString("kind"))||!allowedKinds.contains("constrained"))continue;
            choices.add(new Choice(row.getString("id"),"constrained",row.getString("name")+" · scoped view"));
        }
        TextView heading=new TextView(context);heading.setText(descriptor.optBoolean("directConstruction",descriptor.optBoolean("singleConstruction"))?"Concepts":"Concepts for this study");if(!allowedKinds.isEmpty())root.addView(heading);
        TextView guidance=new TextView(context);
        guidance.setText((!descriptor.optBoolean("singleConstruction")&&!descriptor.isNull("fixedCount")?descriptor.getLong("fixedCount")+" results. ":"")+
            (distinct?"Each candidate needs distinct concepts. ":"")+
            (fixedSelections?"This operation fixes the selections.":(allowedKinds.contains("constrained")?"A branch draws from its eligible leaves. ":"")+
                (allowedKinds.contains("wildcard")?"X can draw from any branch.":"")));
        if(!allowedKinds.isEmpty())root.addView(guidance);
        search=new EditText(context);search.setSingleLine(true);search.setHint(allowedKinds.contains("constrained")?"Find a branch or leaf":"Find a concept");
        picker=new Spinner(context);picker.setContentDescription("Select a Methodology branch or leaf");
        Button add=new Button(context);add.setAllCaps(false);add.setText("Add selected concept or branch");
        add.setOnClickListener(v->{int i=picker.getSelectedItemPosition();if(i>=0&&i<visible.size())append(visible.get(i));});
        Button wildcard=new Button(context);wildcard.setAllCaps(false);wildcard.setText("Add wildcard ×");wildcard.setEnabled(branches.values().stream().anyMatch(branch->branch.eligible));
        wildcard.setOnClickListener(v->append(new Choice("X","wildcard","X · any eligible concept")));
        if(!fixedSelections){
            if(allowedKinds.contains("fixed")||allowedKinds.contains("constrained")||allowedKinds.contains("literal"))root.addView(search);
            if(allowedKinds.contains("fixed")||allowedKinds.contains("constrained")){root.addView(picker);root.addView(add);}
            if(allowedKinds.contains("wildcard"))root.addView(wildcard);
            if(allowedKinds.contains("literal")){
                search.setHint("Find a branch or type a fixed concept");
                Button literal=new Button(context);literal.setAllCaps(false);literal.setText("Add typed fixed concept");
                literal.setOnClickListener(v->{
                    String term=search.getText().toString().trim();
                    if(term.isEmpty()){search.setError("Type the fixed concept first.");return;}
                    append(new Choice(term,"fixed",term+" · fixed input",true));
                });root.addView(literal);
            }
        }
        count=new TextView(context);root.addView(count);root.addView(selected);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){filter();}
            public void afterTextChanged(Editable e){}
        });
        JSONObject initial=fixedSelections?fixed:defaults;
        JSONArray existing=initial.isNull("selections")?null:initial.getJSONArray("selections");
        if(existing!=null)for(int i=0;i<existing.length();i++){
            JSONObject row=existing.getJSONObject(i);
            String kind=row.getString("kind"), id=row.getString("value");
            String effective="fixed".equals(kind)&&row.optBoolean("openLiteral",false)?"literal":"branch".equals(kind)?"constrained":kind;
            if(!allowedKinds.contains(effective)&&authored!=null)throw new IOException("A retained Methodology selection mode is not declared at this exact revision: "+effective);
            if("wildcard".equals(kind)&&"X".equals(id)&&allowedKinds.contains("wildcard")){slots.add(new Choice(id,kind,"X · any eligible concept"));continue;}
            // A disappeared canonical ID must not turn into a new literal.
            if("literal".equals(effective)&&allowedKinds.contains("literal")&&!id.trim().isEmpty()){
                slots.add(new Choice(id,kind,id+" · fixed input",true));continue;
            }
            Choice retained=null;
            for(Choice choice:choices)if(choice.kind.equals(effective)&&choice.id.equals(id)){retained=choice;break;}
            if(retained==null){
                if(!fixedSelections)throw new IOException("A retained Methodology slot is unavailable at this exact revision: "+id);
                retained=new Choice(id,kind,id+" · "+kind);
            }
            slots.add(retained);
        }
        if(!fixedSelections)filter();renderSelected();
        JSONObject controls=descriptor.getJSONObject("controls");
        JSONObject scoreInputs=fixedControls?fixed:defaults;
        JSONObject values=scoreInputs.isNull("controls")?null:scoreInputs.getJSONObject("controls");
        if(fixedControls){TextView note=new TextView(context);note.setText("Scores bound by this operation");root.addView(note);}
        for(Iterator<String> keys=controls.keys();keys.hasNext();){
            String id=keys.next();JSONObject declaration=controls.getJSONObject(id);
            String label=declaration.optString("label",id);
            if(fixedControls&&(values==null||!values.has(id)))continue;
            TextView title=new TextView(context);root.addView(title);
            if(fixedControls){title.setText(label+" · "+values.get(id));continue;}
            if(!declaration.isNull("description")){TextView detail=new TextView(context);detail.setText(declaration.optString("description"));root.addView(detail);}
            final double lower=bound(declaration,"minimum",-100), upper=bound(declaration,"maximum",100);
            if(lower>upper||!Double.isFinite(upper-lower))throw new IOException("Invalid signed control interval.");
            SeekBar slider=new SeekBar(context);slider.setMax(2000);slider.setEnabled(lower<upper);slider.setContentDescription(label);
            boolean open=declaration.optBoolean("autonomous",false);
            Object supplied=values!=null&&!values.isNull(id)?values.get(id):declaration.get("default");
            boolean free=open&&"X".equals(supplied);
            double initialScore=free?Math.max(lower,Math.min(upper,0.0)):initialScore(declaration,values,id);
            if(open){
                if(free)autonomous.add(id);
                CheckBox automate=new CheckBox(context);automate.setText("X · let the specialist decide");
                automate.setChecked(free);slider.setEnabled(!free&&lower<upper);
                automate.setOnCheckedChangeListener((button,checked)->{
                    if(checked)autonomous.add(id);else autonomous.remove(id);
                    slider.setEnabled(!checked&&lower<upper);title.setText(label+" · "+(checked?"X":String.valueOf(scores.get(id))));
                });
                root.addView(automate);
            }
            // Preserve an existing fractional value exactly until a deliberate
            // slider movement. The display step is not a native constraint.
            slider.setProgress(lower==upper?0:(int)Math.round((initialScore-lower)/(upper-lower)*slider.getMax()));scores.put(id,initialScore);root.addView(slider);
            title.setText(label+" · "+(free?"X":String.valueOf(initialScore)));
            slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
                public void onProgressChanged(SeekBar bar,int progress,boolean user){if(user){double value=progress==bar.getMax()?upper:lower+(upper-lower)*progress/bar.getMax();scores.put(id,value);title.setText(label+" · "+value);}}
                public void onStartTrackingTouch(SeekBar bar){}
                public void onStopTrackingTouch(SeekBar bar){}
            });
        }
    }
    View view(){return root;}
    // Only one object per pinned identity. Shared branches can occur along
    // many paths: expanding every path both biases the visible list and can
    // exhaust Android's UI stack before the owner can make a choice.
    private static final class Branch {
        final String name;
        final JSONArray children,leaves;
        int next;
        boolean done,eligible;
        Branch(JSONObject node)throws JSONException{
            name=node.getString("name");children=node.getJSONArray("children");leaves=node.getJSONArray("leaves");
        }
    }
    private void index(JSONArray roots,JSONObject nodes,JSONObject entries)throws Exception{
        ArrayDeque<String> stack=new ArrayDeque<>();
        LinkedHashMap<String,Choice> ordered=new LinkedHashMap<>();
        for(int r=0;r<roots.length();r++){
            String rootId=roots.getString(r);
            if(branches.containsKey(rootId))continue;
            stack.push(rootId);
            while(!stack.isEmpty()){
                String id=stack.peek();
                Branch branch=branches.get(id);
                if(branch==null){
                    if(entries.has(id))throw new IOException("A Methodology branch and leaf share the same ID.");
                    branch=new Branch(nodes.getJSONObject(id));branches.put(id,branch);
                    ordered.put(id,new Choice(id,"constrained",branch.name+" · any eligible leaf"));
                    for(int i=0;i<branch.leaves.length();i++){
                        String leaf=branch.leaves.getString(i);
                        if(nodes.has(leaf))throw new IOException("Branch listed as a Methodology leaf.");
                        JSONObject entry=entries.getJSONObject(leaf);
                        if(!entry.getBoolean("eligible"))continue;
                        branch.eligible|=entry.optBoolean("delegatedEligible",true);
                        if(!ordered.containsKey(leaf))ordered.put(leaf,new Choice(leaf,"fixed",entry.getString("name")+" · "+leaf));
                    }
                }
                if(branch.next<branch.children.length()){
                    String childId=branch.children.getString(branch.next);
                    Branch child=branches.get(childId);
                    if(child==null){stack.push(childId);continue;}
                    if(!child.done)throw new IOException("Cyclic Methodology branch");
                    branch.eligible|=child.eligible;branch.next++;
                }else{
                    branch.done=true;stack.pop();
                    if(!branch.eligible)ordered.remove(id);
                }
            }
        }
        for(Choice choice:ordered.values())if(allowedKinds.contains(choice.kind))choices.add(choice);
    }
    private void filter(){
        String query=search.getText().toString().trim().toLowerCase(Locale.ROOT);
        Set<String> matches=new HashSet<>();ArrayDeque<Branch> pending=new ArrayDeque<>();
        for(Choice choice:choices){
            if(!query.isEmpty()&&!(choice.label+" "+choice.id).toLowerCase(Locale.ROOT).contains(query))continue;
            if(matches.add(choice.id)&&branches.containsKey(choice.id))pending.add(branches.get(choice.id));
        }
        if(!query.isEmpty()&&views!=null)for(int i=0;i<views.length();i++){
            JSONObject row=views.optJSONObject(i);if(row==null)continue;
            String label=row.optString("name")+" "+row.optString("id")+" "+row.optString("terms");
            if(!label.toLowerCase(Locale.ROOT).contains(query))continue;
            if(!row.isNull("fixedTarget"))matches.add(row.optString("fixedTarget"));
            JSONArray targets=row.optJSONArray("targets");
            if(targets!=null)for(int j=0;j<targets.length();j++){
                String id=targets.optString(j);
                if(matches.add(id)&&branches.containsKey(id))pending.add(branches.get(id));
            }
            matches.add(row.optString("id"));
        }
        // Selection-only methods may search branches without making the
        // branch itself a selectable (randomly resolved) choice.
        if(!query.isEmpty())for(Map.Entry<String,Branch> branch:branches.entrySet()){
            if((branch.getKey()+" "+branch.getValue().name).toLowerCase(Locale.ROOT).contains(query)&&matches.add(branch.getKey()))pending.add(branch.getValue());
        }
        // A shared leaf remains findable under every parent, independent
        // of which route to it was encountered first.
        while(!query.isEmpty()&&!pending.isEmpty()){
            Branch branch=pending.remove();
            for(int i=0;i<branch.leaves.length();i++)matches.add(branch.leaves.optString(i));
            for(int i=0;i<branch.children.length();i++){
                String id=branch.children.optString(i);
                if(matches.add(id))pending.add(branches.get(id));
            }
        }
        visible.clear();ArrayList<String> labels=new ArrayList<>();
        for(Choice choice:choices)if(matches.contains(choice.id)){visible.add(choice);labels.add(choice.label);}
        picker.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));
    }
    private void append(Choice choice){
        if(!allowedKinds.contains(choice.literal?"literal":choice.kind)){search.setError("This selection mode is not declared by the Methodology.");return;}
        if(slots.size()>=maximum){search.setError("This Methodology accepts at most "+maximum+" concepts.");return;}
        if(distinct&&"fixed".equals(choice.kind)){
            for(Choice slot:slots)if("fixed".equals(slot.kind)&&slot.id.equals(choice.id)){
                search.setError("This concept is already selected. Choose a different one.");return;
            }
        }
        search.setError(null);slots.add(choice);renderSelected();
    }
    private void move(int from,int to){
        if(from<0||from>=slots.size()||to<0||to>=slots.size())return;
        Collections.swap(slots,from,to);renderSelected();
    }
    private void renderSelected(){
        selected.removeAllViews();
        String target=maximum==Long.MAX_VALUE?"at least "+minimum:minimum==maximum?""+minimum:minimum+"–"+maximum;
        count.setText(slots.size()+(fixedSelections?" concepts fixed":" selected · "+target+" needed"));
        for(int i=0;i<slots.size();i++){
            Choice slot=slots.get(i);
            TextView row=new TextView(context);row.setText((i+1)+". "+slot.label);selected.addView(row);
            if(fixedSelections)continue;
            final int index=i;
            LinearLayout actions=new LinearLayout(context);actions.setOrientation(LinearLayout.HORIZONTAL);
            for(int delta:new int[]{-1,1}){
                Button change=new Button(context);change.setAllCaps(false);change.setText(delta<0?"Earlier":"Later");
                change.setContentDescription("Move "+slot.label+(delta<0?" earlier":" later"));
                change.setEnabled(index+delta>=0&&index+delta<slots.size());
                change.setOnClickListener(v->move(index,index+delta));
                actions.addView(change,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1));
            }
            Button remove=new Button(context);remove.setAllCaps(false);remove.setText("Remove");
            remove.setContentDescription("Remove "+slot.label);
            remove.setOnClickListener(v->{slots.remove(index);search.setError(null);renderSelected();});
            actions.addView(remove,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1));
            selected.addView(actions);
        }
    }
    private static double bound(JSONObject declaration,String key,double legacy)throws Exception{
        Object value=declaration.has(key)?declaration.get(key):legacy;
        if(!(value instanceof Number)||!Double.isFinite(((Number)value).doubleValue()))throw new IOException("Invalid signed control "+key);
        return ((Number)value).doubleValue();
    }
    static double initialScore(JSONObject declaration,JSONObject existing,String id)throws Exception{
        Object value=existing!=null&&!existing.isNull(id)?existing.get(id):declaration.get("default");
        if(!(value instanceof Number))throw new IOException("The saved score is not a native numeric control.");
        double score=((Number)value).doubleValue();
        if(!Double.isFinite(score)||score<bound(declaration,"minimum",-100)||score>bound(declaration,"maximum",100))throw new IOException("The saved score is outside the signed control range.");
        return score;
    }
    static void bindFields(JSONObject inputs,JSONObject fixed,JSONArray editedSelections,JSONObject editedControls,Long count)throws Exception{
        bindFields(inputs,fixed,editedSelections,editedControls,count,1);
    }
    private static void bindFields(JSONObject inputs,JSONObject fixed,JSONArray editedSelections,JSONObject editedControls,Long count,int minimum)throws Exception{
        if(!fixed.has("selections")&&editedSelections.length()<minimum)throw new IOException("Select at least "+minimum+" concept slots, including any wildcards.");
        inputs.put("selections",fixed.has("selections")?fixed.get("selections"):editedSelections);
        inputs.put("controls",fixed.has("controls")?fixed.get("controls"):editedControls);
        if(fixed.has("count"))inputs.put("count",fixed.get("count"));
        else if(count!=null)inputs.put("count",count);
    }
    void bind(JSONObject inputs)throws Exception{
        JSONArray selections=new JSONArray();
        if(!fixedSelections){
            if(slots.size()>maximum)throw new IOException("Reduce the selection to "+maximum+" concepts.");
            Set<String> fixedIds=new HashSet<>();
            for(Choice choice:slots){
                if(!allowedKinds.contains(choice.literal?"literal":choice.kind))throw new IOException("A selected concept mode is not declared by this Methodology.");
                if(distinct&&"fixed".equals(choice.kind)&&!fixedIds.add(choice.id))
                    throw new IOException("Choose a distinct concept for each fixed slot.");
                JSONObject slot=new JSONObject().put("kind",choice.kind).put("value",choice.id);
                if(choice.literal)slot.put("openLiteral",true);
                selections.put(slot);
            }
        }
        JSONObject controls=new JSONObject();
        if(!fixedControls)for(Map.Entry<String,Double> entry:scores.entrySet()){
            if(autonomous.contains(entry.getKey()))controls.put(entry.getKey(),"X");
            else controls.put(entry.getKey(),entry.getValue());
        }
        bindFields(inputs,fixed,selections,controls,descriptor.isNull("fixedCount")?null:descriptor.getLong("fixedCount"),minimum);
    }
}
