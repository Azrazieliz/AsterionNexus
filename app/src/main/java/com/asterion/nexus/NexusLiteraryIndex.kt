package com.asterion.nexus

import android.content.Context

/** Exact, completed Book index authority. Direct and reader-native prose projections are
 * eligible only under established Books membership; their synthetic sections are not chapters.
 * Never acquire, infer a vote or promote an incomplete reading projection. */
internal object NexusLiteraryIndex {
    const val EPUB = "application/epub+zip"
    const val TXT = "text/plain"
    const val PDF = "application/pdf"
    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    private val direct=setOf(EPUB,TXT,PDF,DOCX)
    // Restrict additional reader projections to actual prose formats. A
    // spreadsheet, presentation or arbitrary archive is not a book merely
    // because some searchable fields could be extracted from it.
    private val proseKinds=setOf("doc","odt","sdocx","rtf","html","htm","xhtml","md","markdown","txt","fb2","mobi")
    private val proseProfiles=proseKinds.map{NexusDocumentTextIndex.METHOD+":"+it}.toSet()
    internal fun nativeProseProfiles()=proseProfiles.sorted()
    fun sectioned(mime:String)=mime!=EPUB
    fun coverageUnit(mime:String)=when(mime){PDF->"native-text-page";DOCX->"native-text-block-section";TXT->"native-text-section";else->"native-document-projection-section"}
    data class Pin(val location:Long,val stamp:Long,val mime:String,val count:Int,val languages:String,
                   val sourceMethod:String="native_text",val sourceProfile:String?=null)
    /** Full coverage is checked once at study admission, not for each
     * bounded text window. Partial, old unbound and OCR rows cannot qualify. */
    fun hasCompleteNativeText(c:Context,sha:String,pin:Pin):Boolean{
        val observed=NexusBookIndex.DB(c.applicationContext).use{h->h.readableDatabase.rawQuery("""SELECT count(*) FROM chapters x JOIN book_text t ON t.docid=x.rowid
            WHERE x.sha=? AND x.chapter>=0 AND x.chapter<? AND x.source_method=? AND x.coverage IN ('native_text','empty')""",
            arrayOf(sha,pin.count.toString(),pin.sourceMethod)).use{it.moveToFirst();it.getInt(0)}}
        return observed==pin.count&&current(c,sha)==pin
    }
    fun current(c:Context,sha:String):Pin? {
        val registry=NexusRegistry(c)
        val pin=NexusBookIndex.DB(c.applicationContext).use{h->
            val db=h.readableDatabase
            val base=db.rawQuery("""SELECT source_location,updated,lower(mime),chapter_count,declared_languages FROM books
                WHERE sha=? AND state='complete' AND chapter_count>0 AND next_chapter=chapter_count""",arrayOf(sha)).use{
                if(it.moveToFirst()&&!it.isNull(0))Pin(it.getLong(0),it.getLong(1),it.getString(2),it.getInt(3),it.getString(4)?:"[]") else null
            }?:return null
            if(base.location<=0||base.stamp<=0)return null
            val original=registry.findLocation(base.location,sha)?:return null
            if(!original.mime.equals(base.mime,true))return null
            val binding=NexusDocumentTextIndex.binding(db,sha)
            if(binding==null){
                if(base.mime !in direct)return null
                base
            }else{
                // Reader-native projection is already completely staged,
                // verified and issued. Reuse only its matching interpreter,
                // exact immutable source scope and full final page roster.
                val profile=NexusDocumentTextIndex.profile(original.mime,original.displayName)?:return null
                if(profile !in proseProfiles||!NexusDocumentTextIndex.same(binding,original,profile)||
                    !binding.ready()||!binding.issued()||binding.total()!=base.count||base.mime==EPUB)return null
                base.copy(sourceMethod=NexusDocumentTextIndex.METHOD,sourceProfile=profile)
            }
        }
        if(sectioned(pin.mime)&&NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha,requireCurrent=true)?.domain?.equals("Books",true)!=true)return null
        return pin
    }
}
