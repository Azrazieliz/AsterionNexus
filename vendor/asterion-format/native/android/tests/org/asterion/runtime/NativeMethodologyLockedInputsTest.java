package org.asterion.runtime;

import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.SeekBar;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future Laboratory fixtures; exercises the form's actual native-role binder. */
public final class NativeMethodologyLockedInputsTest extends InstrumentationTestCase {
    private JSONObject descriptor()throws Exception{
        return new JSONObject("{\"nodes\":{\"n\":{\"name\":\"Branch\",\"children\":[],\"leaves\":[\"c\"]}},"
            +"\"entries\":{\"c\":{\"name\":\"Concept\",\"eligible\":true}},\"roots\":[\"n\"],\"fixedCount\":15,"
            +"\"controls\":{\"A\":{\"label\":\"A\",\"default\":12.5},\"B\":{\"label\":\"B\",\"default\":0}}}");
    }
    private int count(View view,Class<?> type){
        int n=type.isInstance(view)?1:0;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)n+=count(group.getChildAt(i),type);}
        return n;
    }

    public void testFullyLockedLaboratoryValuesAreReadOnlyAndNeverExpanded()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject fixed=new JSONObject("{\"selections\":[{\"kind\":\"fixed\",\"value\":\"c\"}],\"controls\":{\"B\":-5.125},\"count\":15}");
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),descriptor(),new JSONObject(),fixed);
            assertEquals(0,count(pane.view(),SeekBar.class));assertEquals(0,count(pane.view(),Button.class));
            JSONObject actual=new JSONObject();
            pane.bind(actual);
            assertEquals(fixed.getJSONArray("selections").toString(),actual.getJSONArray("selections").toString());
            assertEquals(fixed.getJSONObject("controls").toString(),actual.getJSONObject("controls").toString());
            assertEquals(15,actual.getInt("count"));
        }catch(Exception error){throw new AssertionError(error);}
    });}

    public void testLockedSelectionLeavesScoresOperableAndUsesNativeDefaults()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject fixed=new JSONObject().put("selections",new JSONArray().put(new JSONObject().put("kind","fixed").put("value","c")));
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),descriptor(),new JSONObject(),fixed);
            assertEquals(2,count(pane.view(),SeekBar.class));assertEquals(0,count(pane.view(),Button.class));
            JSONObject actual=new JSONObject();pane.bind(actual);
            assertEquals(12.5,actual.getJSONObject("controls").getDouble("A"),0.0);
            assertEquals(fixed.getJSONArray("selections").toString(),actual.getJSONArray("selections").toString());
        }catch(Exception error){throw new AssertionError(error);}
    });}

    public void testOpenLiteralAndFreeScoreDoNotChangeAnExplicitNumericZero()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject form=descriptor().put("minimumTerms",2).put("openLiteral",true);
            form.getJSONObject("controls").getJSONObject("A").put("autonomous",true).put("default","X");
            form.getJSONObject("controls").getJSONObject("B").put("autonomous",true).put("default","X");
            JSONObject defaults=new JSONObject().put("controls",new JSONObject().put("B",0)).put("selections",new JSONArray()
                .put(new JSONObject().put("kind","fixed").put("value","c"))
                .put(new JSONObject().put("kind","fixed").put("value","rain glass").put("openLiteral",true)));
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,defaults,null);
            JSONObject actual=new JSONObject();pane.bind(actual);
            assertEquals("X",actual.getJSONObject("controls").getString("A"));
            assertEquals(0,actual.getJSONObject("controls").getInt("B"));
            JSONObject typed=actual.getJSONArray("selections").getJSONObject(1);
            assertTrue(typed.getBoolean("openLiteral"));
            assertEquals("rain glass",typed.getString("value"));
        }catch(Exception error){throw new AssertionError(error);}
    });}

    public void testFileOwnedScoreDomainAndPopulationSurviveUntouchedSubmission()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject form=descriptor().put("minimumTerms",0).put("maximumTerms",0).put("fixedCount",3);
            form.put("controls",new JSONObject().put("owned-score",new JSONObject()
                .put("label","Owned numerical influence").put("minimum",100.25).put("maximum",900.75).put("default",345.6789)));
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,new JSONObject(),null);
            JSONObject actual=new JSONObject();pane.bind(actual);
            assertEquals(345.6789,actual.getJSONObject("controls").getDouble("owned-score"),0.0);
            assertEquals(0,actual.getJSONArray("selections").length());
            assertEquals(3,actual.getInt("count"));
            try{NativeMethodologyPane.initialScore(form.getJSONObject("controls").getJSONObject("owned-score"),
                new JSONObject().put("owned-score",901.0),"owned-score");fail("Outside signed range");}
            catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("range"));}
        }catch(Exception error){throw new AssertionError(error);}
    });}

    public void testUnavailableRetainedEditableSelectionIsNotSilentlyDropped()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject defaults=new JSONObject("{\"selections\":[{\"kind\":\"fixed\",\"value\":\"not-on-the-exact-file\"}]}");
            try{new NativeMethodologyPane(getInstrumentation().getTargetContext(),descriptor(),defaults,null);fail("A retained concept was discarded");}
            catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("unavailable"));}
        }catch(Exception error){throw new AssertionError(error);}
    });}

    private static <T extends View> T first(View view,Class<T> type){
        if(type.isInstance(view))return type.cast(view);
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                T match=first(group.getChildAt(i),type);if(match!=null)return match;
            }
        }
        return null;
    }
    public void testSharedLeavesAppearOnceAndRemainSearchableViaBothBranches()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject form=descriptor();
            form.getJSONObject("nodes").put("n2",new JSONObject().put("name","Second route")
                .put("children",new JSONArray()).put("leaves",new JSONArray().put("c")));
            form.getJSONArray("roots").put("n2");
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,new JSONObject(),null);
            android.widget.Spinner choices=first(pane.view(),android.widget.Spinner.class);
            android.widget.EditText search=first(pane.view(),android.widget.EditText.class);
            assertEquals(3,choices.getAdapter().getCount());
            for(String query:new String[]{"Second route","Branch"}){
                search.setText(query);
                assertEquals(2,choices.getAdapter().getCount());
            }
        }catch(Exception error){throw new AssertionError(error);}
    });}
    public void testFixedOnlyMethodologyOffersActualLeavesWithoutRandomOrLiteralControls()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject form=descriptor().put("allowedKinds",new JSONArray().put("fixed")).put("openLiteral",false);
            JSONObject defaults=new JSONObject().put("selections",new JSONArray().put(new JSONObject().put("kind","fixed").put("value","c")));
            NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,defaults,null);
            android.widget.Spinner choices=first(pane.view(),android.widget.Spinner.class);
            android.widget.EditText search=first(pane.view(),android.widget.EditText.class);
            assertEquals(1,choices.getAdapter().getCount());search.setText("Branch");assertEquals(1,choices.getAdapter().getCount());
            JSONObject actual=new JSONObject();pane.bind(actual);
            assertEquals(defaults.getJSONArray("selections").toString(),actual.getJSONArray("selections").toString());
            for(JSONObject rejected:new JSONObject[]{new JSONObject().put("kind","wildcard").put("value","X"),
                new JSONObject().put("kind","fixed").put("value","outside").put("openLiteral",true)}){
                try{new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,
                    new JSONObject().put("selections",new JSONArray().put(rejected)),null);fail("An undeclared selection mode was restored");}
                catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("not declared"));}
            }
        }catch(Exception error){throw new AssertionError(error);}
    });}

    public void testSignedMultiplicityAndDistinctSlotsNeverSilentlyDropRetainedChoices()throws Throwable{runTestOnUiThread(()->{
        try{
            JSONObject concept=new JSONObject().put("kind","fixed").put("value","c");
            JSONObject defaults=new JSONObject().put("selections",new JSONArray().put(concept).put(concept));
            for(JSONObject form:new JSONObject[]{descriptor().put("maximumTerms",1),descriptor().put("distinctWithinCandidate",true)}){
                NativeMethodologyPane pane=new NativeMethodologyPane(getInstrumentation().getTargetContext(),form,defaults,null);
                JSONObject actual=new JSONObject();
                try{pane.bind(actual);fail("A disallowed saved selection was silently submitted");}
                catch(java.io.IOException expected){assertFalse(actual.has("selections"));}
            }
        }catch(Exception error){throw new AssertionError(error);}
    });}
}
