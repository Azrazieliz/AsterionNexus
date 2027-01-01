package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Only the local trial selector and result interpretation are exercised.
 * Native product quality remains independently observed at runtime. */
class NexusCreatorDomainTrialsTest {
    private fun obj(s:String)=JSONObject(s)
    private fun exports(op:String)=JSONObject().put(op,JSONObject())
    private fun evaluate(profile:String,data:String,op:String,result:(JSONObject)->JSONObject)=
        NexusCreatorDomainTrials.evaluate(profile,obj(data),exports(op),{}){actual,input->
            assertEquals(op,actual);result(input)
        }

    @Test fun characterAndThemeCompareActualRetainedData(){
        val character=evaluate("K01","""{"character":{"voice":{"availability":{"state":"missing"}}}}""","character.voice.status"){
            obj("""{"availability":{"state":"missing"}}""")
        }
        assertEquals(1,character.getInt("passed"))
        val mismatch=evaluate("K01","""{"character":{"voice":{"availability":{"state":"missing"}}}}""","character.voice.status"){
            obj("""{"availability":{"state":"ready"}}""")
        }
        assertEquals(0,mismatch.getInt("passed"))
        val theme=evaluate("K03","""{"theme":{"defaultVersion":"tea","versions":{"tea":{}}}}""","theme.resolve"){
            assertEquals("tea",it.getString("version"));obj("""{"version":"tea","content":{},"systems":{}}""")
        }
        assertEquals(1,theme.getInt("passed"))
        assertFalse(theme.getBoolean("productionQualityAccepted"))
    }

    @Test fun styleUsesOnlyActualStudyAndPreservesProtectedFeatures(){
        val unavailable=evaluate("K04","""{"style":{"studies":{}}}""","style.apply"){
            fail("No invented study may be invoked");JSONObject()
        }
        assertEquals(0,unavailable.getInt("total"))
        val style=evaluate("K04","""{"style":{"studies":{"actual":{"native":{"width":2},"protectedFeatures":["form"]}}}}""","style.apply"){
            assertEquals(2,it.getJSONObject("native").getInt("width"))
            obj("""{"native":{"width":4},"protectedFeatures":["form"],"receiverModified":false}""")
        }
        assertEquals(1,style.getInt("passed"))
    }

    @Test fun aPassingDefaultDoesNotQualifyOtherThemeVersions() {
        val tested=mutableListOf<String>()
        val report=evaluate("K03","""{"theme":{"defaultVersion":"early","versions":{"early":{},"later":{},"other":{}}}}""","theme.resolve"){
            val id=it.getString("version");tested+=id
            if(id=="later")obj("""{"version":"early","content":{},"systems":{}}""")
            else JSONObject().put("version",id).put("content",JSONObject()).put("systems",JSONObject())
        }
        assertEquals(listOf("early","later","other"),tested)
        assertEquals(2,report.getInt("passed"));assertEquals(3,report.getInt("total"))
    }

    @Test fun aSecondStyleStudyCanVetoAndItsExactSourceIsBound() {
        val raw="""{"style":{"studies":{"first":{"native":{"width":2},"protectedFeatures":["form"]},"second":{"native":{"width":4},"protectedFeatures":["gesture"]}}}}"""
        val measured=evaluate("K04",raw,"style.apply"){
            val width=it.getJSONObject("native").getInt("width")
            JSONObject().put("native",JSONObject().put("width",width))
                .put("protectedFeatures",if(width==2)JSONArray().put("form") else JSONArray())
                .put("receiverModified",false)
        }
        assertEquals(1,measured.getInt("passed"));assertEquals(2,measured.getInt("total"))
        val source=obj(raw)
        val changed=obj(raw)
        changed.getJSONObject("style").getJSONObject("studies").getJSONObject("second")
            .getJSONObject("native").put("width",8)
        val exact=JSONObject().put("testedOperationSource",NexusCreatorDomainTrials.sourceProjection("K04",source))
            .put("domainOperationTests",measured)
        assertTrue(NexusCreatorDomainTrials.matchesTestedSource("K04",JSONObject().put("data",source),exact))
        assertFalse(NexusCreatorDomainTrials.matchesTestedSource("K04",JSONObject().put("data",changed),exact))
    }

    @Test fun artistExtentAndMotionClosureAreTestedWithoutGeneration(){
        val artist=evaluate("K05","""{"artist":{"eras":{"authored":{"arrangement":{"instruments":{"voice":{"sourceBoundary":{"operation":"artist.articulate","renderTailSeconds":{"numerator":1,"denominator":4},"evidence":["original"]}}}}}}}}""","artist.source-extent"){
            assertEquals("authored",it.getString("era"))
            obj("""{"renderTailSeconds":{"numerator":1,"denominator":4},"scope":"owned-era-source-support-upper-bound","evidence":[{"instrument":"voice","sourceBoundary":{"operation":"artist.articulate","renderTailSeconds":{"numerator":1,"denominator":4},"evidence":["original"]}}]}""")
        }
        assertEquals(1,artist.getInt("passed"))
        val motion=evaluate("K06","""{"motion":{"drivers":{"oscillation":{"basis":"harmonic","period":[2,1],"offset":[1.0],"harmonics":[{"order":1,"sin":[0.5],"cos":[0.0]}]}}}}""","motion.evaluate"){
            val t=it.getDouble("time")
            val angle=Math.PI*t
            JSONObject().put("receiverModified",false).put("drivers",JSONArray().put(JSONObject().put("id","oscillation")
                .put("value",JSONArray().put(1.0+0.5*kotlin.math.sin(angle)))
                .put("derivative",JSONArray().put(0.5*Math.PI*kotlin.math.cos(angle)))))
        }
        assertEquals(1,motion.getInt("passed"))
        val broken=evaluate("K06","""{"motion":{"drivers":{"oscillation":{"basis":"harmonic","period":[2,1],"offset":[1.0],"harmonics":[{"order":1,"sin":[0.5],"cos":[0.0]}]}}}}""","motion.evaluate"){
            JSONObject().put("receiverModified",false).put("drivers",JSONArray().put(JSONObject().put("id","oscillation")
                .put("value",JSONArray().put(it.getDouble("time"))).put("derivative",JSONArray().put(0))))
        }
        assertEquals(0,broken.getInt("passed"))
    }
}
