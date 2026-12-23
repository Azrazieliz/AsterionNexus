package org.asterion.runtime;

import android.content.Context;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.Spinner;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/** Select two actual authored versions and derive the exact matched context
 * controls. The signed study still verifies the actual native realizations. */
final class NativeThemeComparisonPane {
    private final LinearLayout root;
    private final Spinner left,right;
    private final JSONArray versions;
    NativeThemeComparisonPane(Context context,JSONArray versions)throws Exception {
        this.versions=new JSONArray(versions.toString());
        if(versions.length()<2)throw new IOException("Two authored Theme versions are required");
        root=new LinearLayout(context);root.setOrientation(LinearLayout.VERTICAL);
        ArrayList<String> labels=new ArrayList<>();
        for(int i=0;i<versions.length();i++)labels.add(versions.getJSONObject(i).getString("title"));
        TextView a=new TextView(context);a.setText("Baseline version");root.addView(a);
        left=new Spinner(context);left.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));root.addView(left);
        TextView b=new TextView(context);b.setText("Comparison version");root.addView(b);
        right=new Spinner(context);right.setAdapter(new ArrayAdapter<String>(context,android.R.layout.simple_spinner_dropdown_item,labels));right.setSelection(1);root.addView(right);
        TextView note=new TextView(context);note.setText("Compare independently constructed works with the same producer. Equal context values remain controlled; differences are retained as actual interventions.");root.addView(note);
    }
    LinearLayout view(){return root;}
    private static void leaves(Object value,String path,Map<String,Object> output)throws Exception{
        if(value instanceof JSONObject){
            JSONObject object=(JSONObject)value;
            Iterator<String> fields=object.keys();
            if(!fields.hasNext()&&!path.isEmpty())output.put(path,value);
            while(fields.hasNext()){String field=fields.next();leaves(object.get(field),path+"/"+field.replace("~","~0").replace("/","~1"),output);}
        }else if(value instanceof JSONArray){
            JSONArray array=(JSONArray)value;
            if(array.length()==0&&!path.isEmpty())output.put(path,value);
            for(int i=0;i<array.length();i++)leaves(array.get(i),path+"/"+i,output);
        }else output.put(path,value);
    }
    private static boolean same(Object a,Object b)throws Exception{
        if(a instanceof Number&&b instanceof Number)
            return new java.math.BigDecimal(a.toString()).compareTo(new java.math.BigDecimal(b.toString()))==0;
        if(a instanceof JSONObject&&b instanceof JSONObject)return a.toString().equals(b.toString());
        if(a instanceof JSONArray&&b instanceof JSONArray)return a.toString().equals(b.toString());
        return a.equals(b);
    }
    void bind(JSONObject inputs)throws Exception{
        JSONObject a=versions.getJSONObject(left.getSelectedItemPosition()),b=versions.getJSONObject(right.getSelectedItemPosition());
        if(a.getString("id").equals(b.getString("id")))throw new IOException("Select two different Theme versions.");
        JSONObject ac=a.getJSONObject("context"),bc=b.getJSONObject("context");
        Map<String,Object> av=new LinkedHashMap<>(),bv=new LinkedHashMap<>();
        leaves(ac,"",av);leaves(bc,"",bv);
        if(!av.keySet().equals(bv.keySet()))throw new IOException("These versions have different context observations. Select a matched pair for a controlled study.");
        JSONArray controls=new JSONArray(),changes=new JSONArray();
        for(String path:av.keySet()){
            if(path.isEmpty())continue;
            if(same(av.get(path),bv.get(path)))controls.put(path);else changes.put(path);
        }
        if(controls.length()==0&&changes.length()>0)throw new IOException("The selected versions have no common observed context for a controlled study.");
        inputs.put("sides",new JSONArray().put(new JSONObject().put("version",a.getString("id")).put("context",ac).put("solutionIndex",0))
            .put(new JSONObject().put("version",b.getString("id")).put("context",bc).put("solutionIndex",0)));
        inputs.put("controlledPaths",controls).put("changedPaths",changes);
        inputs.put("title",a.getString("title")+" / "+b.getString("title"));
    }
}
