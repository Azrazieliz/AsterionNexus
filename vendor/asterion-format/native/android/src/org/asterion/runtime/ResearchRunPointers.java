package org.asterion.runtime;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded, private navigation pointers, never a journal or an access grant.
 * Every reopen still requires the live capability and an exact native inspect. */
final class ResearchRunPointers {
    static final int MAX_PER_SCOPE=8,MAX_TOTAL=24;
    private static final String STORE="asterion.research-navigation.v1",KEY="recent",POPULATION_KEY="recentPopulation";
    private static final int MAX_ENCODED_CHARS=16384;
    private final SharedPreferences preferences;

    ResearchRunPointers(Context context){
        Context app=context.getApplicationContext();
        preferences=(app==null?context:app).getSharedPreferences(STORE,Context.MODE_PRIVATE);
    }
    static boolean validRun(String run){
        return run!=null&&run.matches("[A-Za-z0-9_-]{1,128}")
            &&!"research-preferences".equals(run)&&!run.startsWith("research-population-");
    }
    static boolean validPopulation(String run){
        return run!=null&&run.matches("research-population-[A-Za-z0-9_-]{1,108}");
    }
    static String scope(String namespace,String revision)throws IOException{
        try{
            if(namespace==null||revision==null||!UUID.fromString(namespace).toString().equals(namespace)
                ||!revision.matches("[0-9a-f]{64}"))throw new IllegalArgumentException();
            return namespace+":"+revision;
        }catch(IllegalArgumentException error){throw new IOException("E_INTEGRITY: exact research producer navigation scope",error);}
    }
    static boolean validScope(String scope){
        if(scope==null||scope.length()!=101||scope.charAt(36)!=':')return false;
        try{return scope.equals(scope(scope.substring(0,36),scope.substring(37)));}
        catch(IOException error){return false;}
    }
    private static final class Pointer {
        final String scope,run;
        Pointer(String scope,String run){this.scope=scope;this.run=run;}
    }
    private static List<Pointer> parse(String stored,boolean population){
        ArrayList<Pointer> result=new ArrayList<>();
        if(stored==null||stored.length()>MAX_ENCODED_CHARS)return result;
        try{
            JSONArray values=new JSONArray(stored);
            if(values.length()>MAX_TOTAL)return result;
            for(int i=0;i<values.length();i++){
                JSONObject row=values.optJSONObject(i);
                if(row==null||row.length()!=2)continue;
                String scope=row.optString("scope"),run=row.optString("run");
                if(validScope(scope)&&(population?validPopulation(run):validRun(run)))result.add(new Pointer(scope,run));
            }
        }catch(JSONException ignored){}
        return result;
    }
    static List<String> recent(String stored,String scope){return recent(stored,scope,false);}
    private static List<String> recent(String stored,String scope,boolean population){
        if(!validScope(scope))return Collections.emptyList();
        ArrayList<String> result=new ArrayList<>();
        for(Pointer pointer:parse(stored,population)){
            if(pointer.scope.equals(scope)&&!result.contains(pointer.run))result.add(pointer.run);
            if(result.size()==MAX_PER_SCOPE)break;
        }
        return result;
    }
    static String remember(String stored,String scope,String run)throws IOException{return remember(stored,scope,run,false);}
    private static String remember(String stored,String scope,String run,boolean population)throws IOException{
        if(!validScope(scope)||!(population?validPopulation(run):validRun(run)))throw new IOException("E_INTEGRITY: exact retained research run identity");
        ArrayList<Pointer> ordered=new ArrayList<>();ordered.add(new Pointer(scope,run));
        for(Pointer pointer:parse(stored,population)){
            int inScope=0;boolean repeated=false;
            for(Pointer prior:ordered)if(prior.scope.equals(pointer.scope)){
                inScope++;repeated|=prior.run.equals(pointer.run);
            }
            if(!repeated&&inScope<MAX_PER_SCOPE)ordered.add(pointer);
            if(ordered.size()==MAX_TOTAL)break;
        }
        JSONArray result=new JSONArray();
        try{for(Pointer pointer:ordered)result.put(new JSONObject().put("scope",pointer.scope).put("run",pointer.run));}
        catch(JSONException error){throw new IOException("E_STORAGE: research navigation pointer",error);}
        return result.toString();
    }
    private String stored(String key){try{return preferences.getString(key,null);}catch(ClassCastException ignored){return null;}}
    List<String> recent(String scope){return recent(stored(KEY),scope);}
    List<String> recentPopulation(String scope){return recent(stored(POPULATION_KEY),scope,true);}
    void rememberPopulation(String scope,String run)throws IOException{
        synchronized(ResearchRunPointers.class){
            if(!preferences.edit().putString(POPULATION_KEY,remember(stored(POPULATION_KEY),scope,run,true)).commit())
                throw new IOException("E_STORAGE: could not retain the population resume pointer");
        }
    }
    void remember(String scope,String run)throws IOException{
        // A recoverable run ID must be durably known before starting its native
        // checkpoint. Serialize independent views of the same host prefs.
        synchronized(ResearchRunPointers.class){
            if(!preferences.edit().putString(KEY,remember(stored(KEY),scope,run)).commit())
                throw new IOException("E_STORAGE: could not retain the research resume pointer");
        }
    }
}
