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
    @Test fun exactAuthoredMethodologyControlsProduceSeparatedReconstructibleLessons() {
        val root=listOf(java.io.File("src/main/assets/nexus-owner-methodologies"),
            java.io.File("app/src/main/assets/nexus-owner-methodologies")).first{it.isDirectory}
        val packages=JSONObject(java.io.File(root,"manifest.json").readText()).getJSONArray("packages")
        val p=NexusCorpusProtocol
        val workByFamily=mutableMapOf<Boolean,MutableSet<String>>()
        val sourceByFamily=mutableMapOf<Boolean,MutableSet<String>>()
        val sectionTargets=mutableMapOf<Pair<String,Boolean>,MutableSet<String>>()
        for(i in 0 until packages.length()){
            val packageRow=packages.getJSONObject(i);val chunks=packageRow.getJSONArray("chunks")
            val stream=java.io.SequenceInputStream(java.util.Collections.enumeration((0 until chunks.length()).map{j->
                java.io.File(root,chunks.getJSONObject(j).getString("asset")).inputStream() as java.io.InputStream
            }))
            val bytes=java.util.zip.GZIPInputStream(stream).use{it.readBytes()}
            assertEquals(packageRow.getString("sha256"),p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)))
            val payload=JSONObject(bytes.toString(Charsets.UTF_8));val id=payload.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            val authored=payload.getJSONObject("records").getJSONObject("objects").getJSONObject(id)
                .getJSONObject("payload").getJSONObject("data").getJSONObject("methodology")
            val observed=JSONObject().apply{for(section in listOf("controls","selectionPolicy","integration"))put(section,authored.getJSONObject(section))}
            val namespace=packageRow.getString("namespace");val family=NexusCreatorMethodologyLessons.reserved(namespace)
            // Test pins identify disposable source projection only, not a
            // signed installed carrier; production independently reopens it.
            val pin="a".repeat(64);val file="b".repeat(64)
            val lesson=NexusCreatorMethodologyLessons.pair(namespace,pin,file,packageRow.getString("sha256"),observed)
            val receipt=lesson.getJSONObject("methodologyStudyReceipt")
            assertFalse(receipt.getBoolean("ownerWrite"));assertFalse(receipt.getBoolean("operationExecuted"))
            assertFalse(receipt.getBoolean("operationalQualityAccepted"));assertEquals(p.digest(receipt),lesson.getString("receiptSha256"))
            val typed=JSONObject(lesson.getString("pair"));val context=typed.getJSONObject("context")
            assertEquals(setOf("availableAssets","availableResources","fittedKnowledge","fittedResources","nativeKernels","observedMechanisms","retainedVocalKnowledge","semanticReferences","task"),context.keys().asSequence().toSet())
            val task=context.getJSONObject("task");assertEquals(namespace,task.getJSONObject("objective").getString("identity"))
            assertFalse(task.getJSONObject("objective").getJSONObject("constraints").getBoolean("canonicalWrite"))
            assertEquals(0,context.getJSONArray("nativeKernels").length())
            assertEquals(3,task.getJSONArray("evidence").getJSONObject(0).getJSONArray("observations").length())
            val tree=typed.getJSONObject("tree");val nodes=tree.getJSONArray("nodes")
            fun decode(index:Int,table:JSONArray=nodes):Any?{val node=table.getJSONObject(index);assertEquals(index,node.getInt("id"));return when(node.getString("kind")){
                "object"->JSONObject().apply{val entries=node.getJSONArray("entries");for(j in 0 until entries.length()){
                    val entry=entries.getJSONObject(j);put(entry.getString("key"),decode(entry.getInt("value"),table))} }
                "array"->JSONArray().apply{val items=node.getJSONArray("items");for(j in 0 until items.length())put(decode(items.getInt(j),table))}
                "null"->JSONObject.NULL
                else->node.get("value")
            }}
            val reconstructed=(decode(tree.getInt("root")) as JSONObject).getJSONObject("data").getJSONObject("methodology")
            assertTrue(p.same(observed,reconstructed));assertEquals("K02",tree.getString("derivative"))
            // Every one of the 27 real authored sections remains attached to
            // its original nine-source family, and only its actual structured
            // value is a target. Scope metadata is input, not a second answer.
            val reassembled=JSONObject();val sectionSources=mutableSetOf<String>()
            for((ordinal,role) in listOf("controls","selectionPolicy","integration").withIndex()){
                val local=NexusCreatorMethodologyLessons.pair(namespace,pin,file,packageRow.getString("sha256"),observed,role)
                val localReceipt=local.getJSONObject("methodologyStudyReceipt")
                assertFalse(localReceipt.getBoolean("independentOriginal"));assertFalse(localReceipt.getBoolean("operationalQualityAccepted"))
                assertEquals(lesson.getString("workSha256"),local.getString("workSha256"))
                assertEquals(lesson.getString("sourceSha256"),localReceipt.getString("originalSourceSemanticSha256"))
                val targetDigest=localReceipt.getString("targetSemanticSha256");assertTrue(p.sha.matches(targetDigest))
                sectionTargets.getOrPut(role to family){mutableSetOf()}+=targetDigest
                assertTrue(sectionSources.add(local.getString("sourceSha256")));assertNotEquals(lesson.getString("sourceSha256"),local.getString("sourceSha256"))
                val localPair=JSONObject(local.getString("pair"));val localTask=localPair.getJSONObject("context").getJSONObject("task")
                val types=localTask.getJSONObject("objective").getJSONObject("constraints").getJSONObject("structuredOutputTypes")
                assertEquals("asterion.creator-structured-output-types/1",types.getString("schema"));assertEquals("K02",types.getString("profile"))
                val declared=types.getJSONObject("fields");assertEquals(setOf("controls","selectionPolicy","integration"),declared.keys().asSequence().toSet())
                assertTrue(declared.keys().asSequence().all{declared.getString(it)=="object"})
                val scope=localTask.getJSONObject("structuredConstructionScope");assertEquals(role,scope.getString("observedRole"))
                assertEquals(ordinal,scope.getInt("originalObservationIndex"));assertEquals(3,scope.getInt("originalObservationCount"))
                val original=localTask.getJSONArray("evidence").getJSONObject(0);assertEquals(lesson.getString("sourceSha256"),original.getString("root"))
                assertEquals(1,original.getJSONArray("observations").length())
                val localTree=localPair.getJSONObject("tree");val localValue=(decode(localTree.getInt("root"),localTree.getJSONArray("nodes")) as JSONObject)
                    .getJSONObject("data").getJSONObject("methodology")
                assertEquals(setOf(role),localValue.keys().asSequence().toSet());assertTrue(p.same(observed.getJSONObject(role),localValue.getJSONObject(role)))
                reassembled.put(role,localValue.getJSONObject(role))
            }
            assertTrue(p.same(observed,reassembled))
            workByFamily.getOrPut(family){mutableSetOf()}+=lesson.getString("workSha256")
            sourceByFamily.getOrPut(family){mutableSetOf()}+=lesson.getString("sourceSha256")
            val changed=p.copy(observed);changed.getJSONObject("selectionPolicy").put("testOnlyCorrection",false)
            val successor=NexusCreatorMethodologyLessons.pair(namespace,pin,file,packageRow.getString("sha256"),changed)
            assertEquals(lesson.getString("workSha256"),successor.getString("workSha256"))
            assertNotEquals(lesson.getString("sourceSha256"),successor.getString("sourceSha256"))
        }
        assertEquals(9,workByFamily.values.sumOf{it.size});assertEquals(9,sourceByFamily.values.sumOf{it.size})
        assertTrue(workByFamily.getValue(true).intersect(workByFamily.getValue(false)).isEmpty())
        assertTrue(sourceByFamily.getValue(true).intersect(sourceByFamily.getValue(false)).isEmpty())
        val commonIntegration=sectionTargets.getValue("integration" to false)
        assertEquals(1,commonIntegration.size);assertEquals(commonIntegration,sectionTargets.getValue("integration" to true))
        assertFalse(NexusCreatorMethodologyLessons.independentSectionTarget(commonIntegration.single(),sectionTargets.getValue("integration" to true)))
        for(role in listOf("controls","selectionPolicy"))assertTrue(sectionTargets.getValue(role to false).any{
            NexusCreatorMethodologyLessons.independentSectionTarget(it,sectionTargets.getValue(role to true))})
    }

    @Test fun noParentExperimentIsSeparateFromRealNumericalParentAndDisabledRetry() {
        val scope=NexusCreatorAutoStudy.unacquiredScope
        assertTrue(NexusCorpusProtocol.sha.matches(scope))
        assertEquals(scope,NexusCreatorAutoStudy.experimentScope(null,true))
        assertNull(NexusCreatorAutoStudy.experimentScope(null,false))
        assertNull(NexusCreatorAutoStudy.experimentScope("invalid",true))
        val real="a".repeat(64)
        assertNotEquals(scope,real)
        assertEquals(real,NexusCreatorAutoStudy.experimentScope(real,false))
        assertEquals(real,NexusCreatorAutoStudy.experimentScope(real,true))
    }

    @Test fun exactMethodologySourceDistinguishesIntegralFloatFromInteger() {
        fun source(value:Number)=JSONObject().put("controls",JSONObject().put("value",value))
            .put("selectionPolicy",JSONObject()).put("integration",JSONObject())
        val namespace="526907ae-5640-49d5-94c1-10ae1cf28836"
        val integer=NexusCreatorMethodologyLessons.sourceProjection(namespace,source(1))
        val number=NexusCreatorMethodologyLessons.sourceProjection(namespace,source(1.0))
        assertEquals(integer.work,number.work);assertNotEquals(integer.source,number.source)
        fun typed(raw:String,kind:String,literal:String):Boolean{
            val nodes=kotlinx.serialization.json.Json.parseToJsonElement(raw).let{it as kotlinx.serialization.json.JsonObject}
                .getValue("tree").let{it as kotlinx.serialization.json.JsonObject}.getValue("nodes") as kotlinx.serialization.json.JsonArray
            return nodes.any{node->val fields=node as kotlinx.serialization.json.JsonObject
                fields["kind"]?.toString()==JSONObject.quote(kind)&&fields["value"]?.toString()==literal}
        }
        assertTrue(typed(integer.raw,"integer","1"))
        assertTrue(typed(number.raw,"number","1.0"))
    }

    @Test fun reservedFamiliesHaveIndependentStableCourseOrderInsteadOfOneRepeatedHeldSource() {
        val root=listOf(java.io.File("src/main/assets/nexus-owner-methodologies"),
            java.io.File("app/src/main/assets/nexus-owner-methodologies")).first{it.isDirectory}
        val packages=JSONObject(java.io.File(root,"manifest.json").readText()).getJSONArray("packages")
        val held=(0 until packages.length()).map{packages.getJSONObject(it).getString("namespace")}
            .filter(NexusCreatorMethodologyLessons::reserved)
        assertTrue(held.size>=2)
        val firsts=(0 until 32).map{i->
            val key="independent-course-$i";val order=NexusCreatorTaxonomyLessons.independentOrder(held,key)
            assertEquals(held.toSet(),order.toSet())
            assertEquals(order,NexusCreatorTaxonomyLessons.independentOrder(held.reversed(),key))
            order.first()
        }.toSet()
        assertEquals(held.toSet(),firsts)
    }

}
