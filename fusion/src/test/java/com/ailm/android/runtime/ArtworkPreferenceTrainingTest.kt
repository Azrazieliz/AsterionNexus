package com.ailm.android.runtime

import android.content.SharedPreferences
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ArtworkPreferenceTrainingTest{
    private val source="a".repeat(64)
    private val replacement="b".repeat(64)
    private val pixels=List(ArtworkVisualPreferenceModel.DESCRIPTOR_SIZE){it/20.0}
    private fun metadata(score:Int,origin:String="asterion_art_technical_v1")=JSONObject()
        .put("precision_overall_set",true).put("precision_overall_scale",PersonalRating.SCHEMA).put("precision_overall_score",score)
        .put("aesthetic_score",5.2).put("aesthetic_model_source",origin)
    private fun label(score:Int)=checkNotNull(ArtworkPreferenceTraining.label(metadata(score),score,true))

    @Test fun trainingRejectsPreviewUnreviewedAndSupersededEvidenceWithoutLosingTheOwnerRating(){
        assertEquals(ArtworkPreferenceTraining.Label(0,0),label(0))
        assertEquals(ArtworkPreferenceTraining.Label(-80,0),label(-80))
        assertNull(ArtworkPreferenceTraining.label(metadata(80).apply{remove("precision_overall_scale")},80,true))
        for(origin in listOf("verified_cached_technical_preview","unknown_previous_producer","Asterion Analysis","")){
            val row=metadata(80,origin)
            assertNull(ArtworkPreferenceTraining.label(row,80,true))
            assertEquals(80,row.getInt("precision_overall_score"))
        }
        val real=metadata(80)
        assertNull(ArtworkPreferenceTraining.label(real,80,false))
        assertNull(ArtworkPreferenceTraining.label(real,81,true))
        real.put(ArtworkAutomaticEvidence.REAPPROVAL,true)
        assertNull(ArtworkPreferenceTraining.label(real,80,true))
        assertEquals(80,real.getInt("precision_overall_score"))
    }

    @Test fun retainedTrainingReusesOnlyPixelsWithTheSameProvenSourceAndBaseline(){
        val prefs=MemoryPrefs()
        val train=ArtworkPreferenceLearning(prefs)
        ArtworkPreferenceTraining.teach(train,1,label(80),source,listOf("HC01"),pixels)
        check(train.examples()==1&&train.visualEvidence(pixels).examples==1)
        val old=checkNotNull(prefs.getString("image_1",null))
        assertEquals(source,JSONObject(old).getString("sourceRevision"))
        ArtworkPreferenceTraining.teach(ArtworkPreferenceLearning(prefs),1,label(80),source,listOf("HC01"),emptyList())
        assertEquals(old,prefs.getString("image_1",null))
        assertEquals(1,train.visualEvidence(pixels).examples)
        ArtworkPreferenceTraining.teach(train,1,label(80),replacement,listOf("HC02"),emptyList())
        val changed=JSONObject(checkNotNull(prefs.getString("image_1",null)))
        assertEquals(replacement,changed.getString("sourceRevision"))
        assertEquals(0,changed.getJSONArray("visual").length())
        assertEquals(0,train.visualEvidence(pixels).examples)
        assertEquals(0,train.evidence(listOf("HC01")).matchingTags)
        assertEquals(1,train.evidence(listOf("HC02")).matchingTags)
        assertEquals(1,train.examples())
    }

    @Test fun changedManualLabelRetractsOnlyThatSampleAndKeepsOtherLegacyRows(){
        val prefs=MemoryPrefs()
        val train=ArtworkPreferenceLearning(prefs)
        // The valid preference in another row predates per-sample proofs.
        train.revise(2,70,50,listOf("HC02"),pixels)
        val preserved=prefs.getString("image_2",null)
        ArtworkPreferenceTraining.teach(train,1,label(80),source,listOf("HC01"),pixels)
        train.retractSupersededEdit(1,80,false,null)
        assertEquals(2,train.examples())
        val preview=metadata(92,"verified_cached_technical_preview")
        assertNull(ArtworkPreferenceTraining.label(preview,92,true))
        train.retractSupersededEdit(1,92,false,source)
        val reopened=ArtworkPreferenceLearning(prefs)
        assertEquals(1,reopened.examples())
        assertEquals(1,reopened.visualEvidence(pixels).examples)
        assertNull(prefs.getString("image_1",null))
        assertEquals(preserved,prefs.getString("image_2",null))
        assertEquals(92,preview.getInt("precision_overall_score"))
        ArtworkPreferenceTraining.teach(reopened,1,label(92),source,listOf("HC01"),pixels)
        reopened.retractSupersededEdit(1,PersonalRating.UNRATED,false,source)
        assertEquals(preserved,prefs.getString("image_2",null))
        assertEquals(1,reopened.examples())
    }

    @Test fun priorUnstampedPixelsCannotTrainEvenWhenCurrentTagsHaveProof(){
        val prefs=MemoryPrefs()
        val baseline=ArtworkPreferenceLearning(prefs)
        baseline.revise(1,80,52,listOf("HC01"),pixels)
        assertEquals(1,baseline.visualEvidence(pixels).examples)
        ArtworkPreferenceTraining.teach(baseline,1,label(80),source,listOf("HC01"),emptyList())
        assertEquals(0,baseline.visualEvidence(pixels).examples)
        assertEquals(1,baseline.evidence(listOf("HC01")).matchingTags)
        assertEquals(1,baseline.examples())
    }

    private class MemoryPrefs:SharedPreferences{
        private val data=linkedMapOf<String,Any?>()
        override fun getAll()=data.toMutableMap()
        override fun getString(k:String?,d:String?)=data[k] as? String?:d
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(k:String?,d:MutableSet<String>?)=data[k] as? MutableSet<String>?:d
        override fun getInt(k:String?,d:Int)=data[k] as? Int?:d
        override fun getLong(k:String?,d:Long)=data[k] as? Long?:d
        override fun getFloat(k:String?,d:Float)=data[k] as? Float?:d
        override fun getBoolean(k:String?,d:Boolean)=data[k] as? Boolean?:d
        override fun contains(k:String?)=data.containsKey(k)
        override fun registerOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener?){}
        override fun unregisterOnSharedPreferenceChangeListener(l:SharedPreferences.OnSharedPreferenceChangeListener?){}
        override fun edit()=object:SharedPreferences.Editor{
            private val mutations=linkedMapOf<String,Any?>()
            private var itselfClear=false
            private fun stage(k:String?,v:Any?):SharedPreferences.Editor=apply{mutations[requireNotNull(k)]=v}
            override fun putString(k:String?,v:String?)=stage(k,v)
            override fun putStringSet(k:String?,v:MutableSet<String>?)=stage(k,v)
            override fun putInt(k:String?,v:Int)=stage(k,v)
            override fun putLong(k:String?,v:Long)=stage(k,v)
            override fun putFloat(k:String?,v:Float)=stage(k,v)
            override fun putBoolean(k:String?,v:Boolean)=stage(k,v)
            override fun remove(k:String?)=stage(k,null)
            override fun clear():SharedPreferences.Editor=apply{itselfClear=true}
            override fun commit():Boolean{
                if(itselfClear)data.clear()
                for((id,value) in mutations)if(value==null)data.remove(id)else data[id]=value
                return true
            }
            override fun apply(){commit()}
        }
    }
}
