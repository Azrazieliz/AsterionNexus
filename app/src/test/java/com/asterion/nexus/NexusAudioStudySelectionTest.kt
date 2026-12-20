package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAudioStudySelectionTest {
    private val p=NexusCorpusProtocol
    private fun files(profile:String)=List(if(profile=="E05")7 else 3){
        "content://com.android.externalstorage.documents/document/primary%3A"+profile+"-"+it+".wav"
    }
    private fun saved(profile:String,refs:List<String> = files(profile),binding:String = p.digest("binding"))=
        NexusAudioStudySelection.Saved(profile,"2de26162-dc32-44f9-ae31-7613b3663460",binding,128L shl 20,
            p.digest("public owner"),p.digest("sheet bytes"),p.digest("signed scope"),refs)

    @Test fun eachToolReopensItsExactOrderedFilesWithoutInventingAuthority() {
        for(profile in listOf("E05","E06")){
            val initial=saved(profile)
            val restored=NexusAudioStudySelection.decode(initial.bytes(),profile)
            assertEquals(initial.references,restored.references)
            assertEquals(initial.owner,restored.owner)
            restored.requireSame(initial)
            restored.requireSheet(initial.sheetSha,initial.scopeSha)
            val row=JSONObject(String(restored.bytes(),Charsets.UTF_8))
            assertEquals(setOf("schema","locator","sheetSha256","scopeSha256"),row.keys().asSequence().toSet())
            assertEquals(setOf("schema","profile","job","binding","maximum","context","references"),
                row.getJSONObject("locator").keys().asSequence().toSet())
        }
    }

    @Test fun recoveryCannotSilentlySwitchProfilesRolesFileReferencesOrBinding() {
        val voice=saved("E06")
        val swapped=voice.references.toMutableList().apply{val speech=this[1];this[1]=this[2];this[2]=speech}
        val alias=voice.references.toMutableList().apply{this[1]+="%20copy"}
        assertThrows(IllegalArgumentException::class.java){NexusAudioStudySelection.decode(voice.bytes(),"E05")}
        for(other in listOf(saved("E06",swapped),saved("E06",alias),saved("E06",binding=p.digest("other binding")))){
            assertThrows(IllegalArgumentException::class.java){voice.requireSame(other)}
        }
        assertThrows(IllegalArgumentException::class.java){
            saved("E06",voice.references.toMutableList().apply{this[1]=this[2]})
        }
    }

    @Test fun malformedPointerCannotGrantPermissionOrSupplyAuxiliaryData() {
        val row=JSONObject(String(saved("E05").bytes(),Charsets.UTF_8))
        row.getJSONObject("locator").put("learningAllowed",true)
        assertThrows(IllegalArgumentException::class.java){
            NexusAudioStudySelection.decode(p.utf8(p.canonical(row)),"E05")
        }
        val original=saved("E05")
        assertThrows(IllegalArgumentException::class.java){
            original.requireSheet(original.sheetSha,p.digest("different scope"))
        }
        assertThrows(IllegalArgumentException::class.java){
            original.requireSheet(p.digest("different visible sheet"),original.scopeSha)
        }
    }
}
