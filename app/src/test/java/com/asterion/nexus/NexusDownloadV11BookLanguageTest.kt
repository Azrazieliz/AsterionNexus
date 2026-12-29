package com.asterion.nexus

import com.asterion.nexus.NexusDownloadV11Contract.Member
import com.asterion.nexus.NexusDownloadV11Contract.Work
import com.asterion.nexus.NexusDownloadV11Contract.Output
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusDownloadV11BookLanguageTest {
    private val page="https://books.example.org/edition"
    private fun member(id:String,language:String?=null,conflict:Boolean=false):Member{
        val url="$page/$id.epub"
        val meta=JSONObject().put("sourcePage",page).put("memberKey",id)
        language?.let{meta.put("language",it)}
        NexusDownloadV11BookLanguage.memberEvidence(id,url,id,page,language,conflict)?.let{meta.put("sourceLanguageEvidence",it)}
        return Member(id,url,"$id.epub","application/epub+zip",metadata=meta.toString())
    }
    private fun work(members:List<Member>,proof:Boolean=false):Work{
        val meta=JSONObject().put("workUrl",page).put("language","en")
        if(proof)NexusDownloadV11BookLanguage.editionEvidence(page,members,"en")?.let{meta.put("sourceEditionLanguageEvidence",it)}
        return Work("w","s","Books","Title","identity","edition",members,true,meta.toString())
    }
    private fun output(work:Work)=Output(File("private.epub"),"private.epub","application/epub+zip","Books",work.members.map(Member::id))
    @Test fun oneKnownMemberAndBroadWorkLabelCannotAttestUnknownMember(){
        val work=work(listOf(member("a","en"),member("b")))
        val result=NexusDownloadV11BookLanguage.assess(work,output(work),emptySet())
        assertEquals("",result.sourceHint)
        assertEquals("partial-source-attestation",result.provenance.getString("state"))
        assertEquals(1,result.provenance.getInt("exactDeclaredMemberCount"))
    }
    @Test fun exactFullRosterAndEveryExactMemberAreIndependentPositiveRoutes(){
        val full=work(listOf(member("a"),member("b")),proof=true)
        assertEquals("en",NexusDownloadV11BookLanguage.assess(full,output(full),emptySet()).sourceHint)
        val changed=full.copy(members=listOf(member("a"),member("c")))
        assertEquals("",NexusDownloadV11BookLanguage.assess(changed,output(changed),emptySet()).sourceHint)
        assertEquals("",NexusDownloadV11BookLanguage.assess(full,output(full),setOf("b")).sourceHint)
        val explicit=work(listOf(member("a","en-US"),member("b","eng")))
        assertEquals("en",NexusDownloadV11BookLanguage.assess(explicit,output(explicit),emptySet()).sourceHint)
    }
    @Test fun conflictingEvidenceSuppressesBroadLanguageNotActualScopedTranslation(){
        val mixed=work(listOf(member("a","en"),member("b","ja")),proof=true)
        val result=NexusDownloadV11BookLanguage.assess(mixed,output(mixed),emptySet())
        assertEquals("mul",result.sourceHint)
        assertEquals("mixed-or-conflicting",result.provenance.getString("state"))
        assertTrue(result.provenance.isNull("attestedLanguage"))
        val conflict=work(listOf(member("a","en",true)))
        assertEquals("mul",NexusDownloadV11BookLanguage.assess(conflict,output(conflict),emptySet()).sourceHint)
    }
}
