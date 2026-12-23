package org.asterion.runtime;

import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future Android source fixture for the actual result pane's bound A/B selection. */
public final class ExactAnimationComparisonTest {
    private static final String RASTER_SHA="0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    private static JSONObject rasterCorrection(boolean sparse)throws Exception{
        JSONObject raw=output("raw-image","pinned-owner","pinned-revision")
            .put("construction","raw-construction").put("resource","raw-png")
            .put("sha256",RASTER_SHA).put("replacement","not-authorized");
        JSONObject receipt=new JSONObject().put("source","raw-image")
            .put("construction","raw-construction").put("resource","raw-png")
            .put("point",new JSONArray().put(13.5).put(27.5)).put("radius",4.0)
            .put("scope",sparse?"native-sparse-image-region-correction":"raster-samples")
            .put("outsideRegion",sparse?"protected-exact-source-samples":"protected-decoded-source-samples")
            .put("rawBaseline",raw).put("canonicalPublication",false);
        if(sparse)receipt.put("selectionDigest",RASTER_SHA).put("preserveSourceAlphaRequested",true)
            .put("localization","explicit").put("acquiredFeature",JSONObject.NULL);
        return receipt;
    }
    private static void rejectRasterReceipt(JSONObject receipt,String reason){
        if(NativeResultPane.rasterRestoration(receipt))throw new AssertionError(reason);
    }
    private static void verifyRasterCorrectionReceipts()throws Exception{
        for(boolean sparse:new boolean[]{true,false}){
            JSONObject actual=rasterCorrection(sparse);
            if(!NativeResultPane.rasterRestoration(actual))
                throw new AssertionError("Both native raster producers must reach the retained-comparison pane");

            rejectRasterReceipt(rasterCorrection(sparse).put("outsideRegion",
                sparse?"protected-decoded-source-samples":"protected-exact-source-samples"),
                "A preservation scope from the other producer must not qualify");
            rejectRasterReceipt(rasterCorrection(sparse).put("canonicalPublication",true),
                "A canonical write cannot masquerade as a retained comparison");
            for(String field:new String[]{"source","construction","resource"})
                rejectRasterReceipt(rasterCorrection(sparse).put(field,"unrelated-"+field),
                    "A different retained "+field+" must not qualify");
            for(String field:new String[]{"object","namespace","revision","construction","resource","sha256","replacement"}){
                JSONObject missing=rasterCorrection(sparse);
                missing.getJSONObject("rawBaseline").remove(field);
                rejectRasterReceipt(missing,"The raw result must carry its exact "+field);
            }
            JSONObject wrongAuthority=rasterCorrection(sparse);
            wrongAuthority.getJSONObject("rawBaseline").put("replacement","authorized");
            rejectRasterReceipt(wrongAuthority,"The original is never replaceable through comparison");
        }
    }
    private static JSONObject output(String object,String namespace,String revision)throws Exception{
        return new JSONObject().put("object",object).put("namespace",namespace).put("revision",revision);
    }
    private static JSONObject selection(JSONObject member)throws Exception{
        return output(member.getString("object"),member.getString("namespace"),member.getString("revision"));
    }
    private static JSONObject retainedRaster(String id)throws Exception{
        return output(id,"pinned-owner","pinned-revision").put("construction",id+"-construction").put("resource",id+"-png").put("sha256",RASTER_SHA);
    }
    private static JSONObject cohortReceipt(JSONObject raw,JSONObject a,JSONObject b,JSONObject selected,boolean winner)throws Exception{
        return new JSONObject().put("schema","asterion.retained-raster-refinement-set-selection/1")
            .put("canonicalPublication",false).put("rawBaseline",raw).put("candidateSelected",winner)
            .put("reason",winner?"unique-best-measured-fidelity":"tied-best-immutable-raw-fallback")
            .put("alternatives",new JSONArray().put(new JSONObject().put("candidate",a).put("individuallyAdmissible",true))
                .put(new JSONObject().put("candidate",b).put("individuallyAdmissible",true)))
            .put("selected",selected).put("selection",selection(selected));
    }
    private static void rejectsSelection(JSONObject reply,JSONObject raw,java.util.Map<String,JSONObject> candidates)throws Exception{
        try{NativeResultPane.verifiedRefinementMember(reply,raw,candidates,true);}
        catch(java.io.IOException rejected){return;}
        throw new AssertionError("A mismatched or unadmitted retained cohort selection was accepted");
    }
    // Wire-admission fixture only; it proves no perceptual quality or signed
    // ranking outcome. The actual rank and cryptographic verification are native.
    private static void verifyRestorationCohortSelection()throws Exception{
        JSONObject raw=rasterCorrection(true).getJSONObject("rawBaseline");
        JSONObject a=retainedRaster("first-restoration"),b=retainedRaster("second-restoration");
        java.util.Map<String,JSONObject> known=new java.util.LinkedHashMap<>();
        known.put(a.getString("object"),selection(a));known.put(b.getString("object"),selection(b));
        if(!"second-restoration".equals(NativeResultPane.verifiedRefinementMember(cohortReceipt(raw,a,b,b,true),raw,known,true).getString("object")))
            throw new AssertionError("The exact independently selected alternative must be selectable");
        if(!"raw-image".equals(NativeResultPane.verifiedRefinementMember(cohortReceipt(raw,a,b,raw,false),raw,known,true).getString("object")))
            throw new AssertionError("An independently co-ranked fallback must remain the immutable raw");
        rejectsSelection(cohortReceipt(raw,a,a,a,true),raw,known);
        rejectsSelection(cohortReceipt(raw,a,retainedRaster("unexpected"),a,true),raw,known);
        rejectsSelection(cohortReceipt(raw,a,b,retainedRaster("second-restoration").put("resource","switched-png"),true),raw,known);
        JSONObject unadmitted=cohortReceipt(raw,a,b,b,true);
        unadmitted.getJSONArray("alternatives").getJSONObject(1).put("individuallyAdmissible",false);
        rejectsSelection(unadmitted,raw,known);
    }
    private static JSONArray time(String n,String d){return new JSONArray().put(n).put(d);}
    private static void rejectSample(NativeAnimationTimeline.Source source,JSONObject sample)throws Exception{
        try{new NativeAnimationTimeline.Sample(source,1,sample);}
        catch(java.io.IOException rejected){return;}
        throw new AssertionError("Invalid native frame witness was accepted.");
    }
    private static void verifyNativeFrames()throws Exception{
        int[] counts={2,3};long[] cuts={0,2,3,4,6};
        int[][] indices={{0,0},{0,1},{1,1},{1,2}};
        for(int i=0;i<indices.length;i++){
            NativeAnimationTimeline.Cut cut=new NativeAnimationTimeline.Cut(counts,cuts[i]);
            if(!Arrays.equals(cut.indices,indices[i])||cut.previous!=cuts[Math.max(0,i-1)]||cut.next!=cuts[i+1])
                throw new AssertionError("The pair must move on the union of actual native cuts.");
        }
        try{new NativeAnimationTimeline.Cut(counts,6);throw new AssertionError("A terminal frame was duplicated.");}
        catch(IllegalArgumentException end){}
        JSONObject meta=new JSONObject().put("width",1).put("height",1).put("frameCount",2)
            .put("construction","original-program").put("resource","original-movie").put("spatial",false);
        JSONObject frame=output("before","owner","exact").put("retainedAnimation",meta);
        NativeAnimationTimeline.Source planar=new NativeAnimationTimeline.Source(frame);
        JSONObject pixels=new JSONObject().put("width",1).put("height",1).put("frame",1)
            .put("sourceExtent",new JSONArray().put(1).put(1)).put("argb",new JSONArray().put(4294967295L))
            .put("conventionalExport",false);
        JSONObject clock=new JSONObject().put("start",time("3","6")).put("end",time("6","6")).put("duration",time("6","6"));
        JSONObject flat=new JSONObject(pixels.toString()).put("namespace","owner").put("revision","exact")
            .put("object","before").put("frameCount",2).put("clock",clock);
        NativeAnimationTimeline.Sample a=new NativeAnimationTimeline.Sample(planar,1,flat);
        JSONObject study=new JSONObject().put("schema","asterion.native-motion-overlay/1")
            .put("frame",1).put("track",0).put("trackCount",1).put("notes",new JSONArray().put("signed phase"))
            .put("strokes",new JSONArray().put(new JSONArray().put(0).put(0.1).put(0.2).put(0.3).put(0.4)));
        NativeAnimationTimeline.Sample marked=new NativeAnimationTimeline.Sample(planar,1,new JSONObject(flat.toString()).put("overlay",study),0);
        if(marked.overlay.count!=1||marked.overlay.strokes.length!=1||!Arrays.equals(marked.pixels,a.pixels))
            throw new AssertionError("Inspection must not change actual decoded pixels.");
        try{new NativeAnimationTimeline.Overlay(study,0,0);throw new AssertionError("A different frame passed.");}
        catch(java.io.IOException expected){}
        try{new NativeAnimationTimeline.Overlay(study,1,1);throw new AssertionError("A different track passed.");}
        catch(java.io.IOException expected){}
        study.put("dependencies",new JSONArray().put("Motion driver · source @ r1"));
        if(!new NativeAnimationTimeline.Overlay(study,1,0).note.contains("source @ r1"))
            throw new AssertionError("Actual Motion source was dropped.");
        study.put("dependencies",new JSONArray().put(new JSONObject()));
        try{new NativeAnimationTimeline.Overlay(study,1,0);throw new AssertionError("Unbounded source record passed.");}
        catch(java.io.IOException expected){}
        if(a.pixels[0]!=-1)throw new AssertionError("Unsigned ARGB sample was changed.");
        rejectSample(planar,flat.put("revision","other"));flat.put("revision","exact");
        rejectSample(planar,flat.put("conventionalExport",true));flat.put("conventionalExport",false);
        clock.put("end",time("9007199254740993","9007199254740992"));rejectSample(planar,flat);
        meta.put("spatial",true);
        NativeAnimationTimeline.Source spatial=new NativeAnimationTimeline.Source(frame);
        JSONObject volume=output("before","owner","exact").put("frame",1).put("frameCount",2)
            .put("width",1).put("height",1).put("resource","frame-png").put("mime","image/png")
            .put("sourceTime",time("1","2")).put("sourceDuration",time("1","1")).put("mechanicalInterval",1)
            .put("mechanicalStart",time("1","2")).put("mechanicalEnd",time("3","4")).put("conventionalExport",false)
            .put("sha256",RASTER_SHA).put("sample",pixels.put("projection","actual-retained-window-png").put("frameSha256",RASTER_SHA));
        NativeAnimationTimeline.Sample b=new NativeAnimationTimeline.Sample(spatial,1,volume);
        if(a.duration.compareTo(b.duration)!=0)throw new AssertionError("Equivalent clocks must agree.");
        rejectSample(spatial,volume.put("mechanicalEnd",time("1","2")));volume.put("mechanicalEnd",time("3","4"));
        pixels.put("frameSha256","different");rejectSample(spatial,volume);
        JSONObject witness=new JSONObject().put("stage",2).put("task","before-task").put("checkpoint","original-checkpoint");
        JSONObject restored=new JSONObject(witness.toString()).put("recoveredActualBytes",true).put("newExecution",false);
        JSONObject receipt=new JSONObject().put("source","before").put("sourceTask",witness).put("canonicalPublication",false)
            .put("construction","original-program").put("edit",new JSONObject().put("source",output("original-program","owner","exact")));
        JSONObject current=new JSONObject().put("correction",receipt);
        JSONObject previous=new JSONObject().put("taskCheckpoint",restored).put("outputs",new JSONArray().put(frame))
            .put("namespace","owner").put("revision","exact").put("construction","original-program");
        if(!NativeResultPane.matchesAnimationBaseline(current,previous))throw new AssertionError("Exact reopened checkpoint expected.");
        restored.put("stage",3);
        if(NativeResultPane.matchesAnimationBaseline(current,previous))throw new AssertionError("Substituted stage was accepted.");
    }
    public static void verify()throws Exception{
        verifyNativeFrames();
        verifyRasterCorrectionReceipts();
        verifyRestorationCohortSelection();
        JSONObject unrelated=output("unrelated","owner","exact");
        JSONObject original=output("before","owner","exact");
        JSONObject candidate=output("after","owner","exact");
        JSONObject previous=new JSONObject().put("outputs",new JSONArray().put(unrelated).put(original));
        JSONObject edit=new JSONObject().put("source",output("construction","owner","exact"));
        JSONObject correction=new JSONObject().put("schema","asterion.retained-spatial-animation-correction/1")
            .put("canonicalPublication",false).put("source","before").put("edit",edit);
        JSONObject current=new JSONObject().put("correction",correction).put("outputs",new JSONArray().put(candidate));
        int[] pair=NativeResultPane.animationCorrectionPair(previous,current,Arrays.asList(unrelated,candidate,original));
        if(!Arrays.equals(pair,new int[]{2,1}))throw new AssertionError("Exact source and candidate must win over collection ordinals");
        if(NativeResultPane.animationCorrectionPair(previous,current,Arrays.asList(unrelated,candidate))!=null)
            throw new AssertionError("Unrelated object cannot substitute for the original");
        candidate.put("revision","other");
        if(NativeResultPane.animationCorrectionPair(previous,current,Arrays.asList(unrelated,candidate,original))!=null)
            throw new AssertionError("Foreign revision cannot substitute for the candidate");
    }
}
