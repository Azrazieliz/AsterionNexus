package com.openlocal.office.core;

import static org.junit.Assert.*;
import org.junit.Test;
import org.json.JSONObject;

public class FgProviderAccountProofTest {
    @Test public void stableAccountSubjectIsNotLabelOrFolder()throws Exception{
        JSONObject first=new JSONObject().put("errno",0).put("uk",1234L);
        JSONObject later=new JSONObject().put("errno",0).put("data",new JSONObject().put("uk","1234"));
        String stored=FgProviderAccountProof.subject(first);
        assertTrue(FgProviderAccountProof.same(false,stored,FgProviderAccountProof.subject(later)));
        assertFalse(FgProviderAccountProof.same(false,stored,FgProviderAccountProof.subject(
            new JSONObject().put("errno",0).put("uid","1234"))));
        assertNull(FgProviderAccountProof.subject(new JSONObject().put("errno",0)
            .put("name","Primary").put("fs_id",1234L)));
        assertFalse(FgProviderAccountProof.same(false,null,null));
        assertTrue(FgProviderAccountProof.same(true,null,null));
        assertFalse(FgProviderAccountProof.same(true,stored,"a".repeat(64)));
    }
    @Test public void partialOrContradictoryIdentityCannotAuthorizeRotation()throws Exception{
        for(JSONObject reply:new JSONObject[]{
            new JSONObject().put("uk",12),new JSONObject().put("errno",-6).put("uk",12),
            new JSONObject().put("errno",0).put("uk",0),
            new JSONObject().put("errno",0).put("uid",123.0),
            new JSONObject().put("errno",0).put("uk",12).put("data",new JSONObject().put("uk",13))
        }){
            try{FgProviderAccountProof.subject(reply);fail("Unexpected account grant");}
            catch(java.io.IOException expected){}
        }
    }

    @Test public void stableNamespaceSurvivesOptionalFieldsWithoutWaivingConflicts()throws Exception{
        JSONObject old=new JSONObject().put("errno",0).put("uk",1234L);
        JSONObject richer=new JSONObject().put("errno",0).put("data",
            new JSONObject().put("uk","1234").put("uid","5678"));
        JSONObject publishing=new JSONObject().put("errno",0).put("uk","1234").put("user_id","92");
        String prior=FgProviderAccountProof.subject(old);
        FgProviderAccountProof.Observation read=FgProviderAccountProof.observe(richer);
        FgProviderAccountProof.Observation write=FgProviderAccountProof.observe(publishing);
        assertNotEquals(prior,read.subject());
        assertTrue(read.includes(prior));assertTrue(write.includes(prior));
        assertTrue(read.sameAccount(write));
        // A missing former field is not proof of the complete old record.
        assertFalse(FgProviderAccountProof.observe(old).includes(read.subject()));
        FgProviderAccountProof.Observation conflict=FgProviderAccountProof.observe(
            new JSONObject().put("errno",0).put("uk","1234").put("uid","5679"));
        assertTrue(conflict.includes(prior));
        assertFalse(read.sameAccount(conflict));assertTrue(read.contradicts(conflict));
        FgProviderAccountProof.Observation foreign=FgProviderAccountProof.observe(
            new JSONObject().put("errno",0).put("uid",1234L));
        assertFalse(foreign.includes(prior));
        assertFalse(FgProviderAccountProof.observe(old).sameAccount(foreign));
    }

}
