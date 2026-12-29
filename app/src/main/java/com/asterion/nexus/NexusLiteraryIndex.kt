package com.asterion.nexus

import android.content.Context

/** Exact, completed Book index authority. Plain text, PDF and DOCX are eligible only when
 * independently classified in Books; their synthetic sections are not chapters.
 * Never acquire, infer a vote or promote an incomplete reading projection. */
internal object NexusLiteraryIndex {
    const val EPUB = "application/epub+zip"
    const val TXT = "text/plain"
    const val PDF = "application/pdf"
    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    fun sectioned(mime:String)=mime==TXT||mime==PDF||mime==DOCX
    fun coverageUnit(mime:String)=when(mime){PDF->"native-text-page";DOCX->"native-text-block-section";else->"native-text-section"}
    data class Pin(val location:Long,val stamp:Long,val mime:String,val count:Int,val languages:String)
    /** Full coverage is checked once at study admission, not for each
     * bounded text window. Partial, legacy and OCR rows cannot qualify. */
    fun hasCompleteNativeText(c:Context,sha:String,pin:Pin):Boolean{
        val observed=NexusBookIndex.DB(c.applicationContext).use{h->h.readableDatabase.rawQuery("""SELECT count(*) FROM chapters x JOIN book_text t ON t.docid=x.rowid
            WHERE x.sha=? AND x.chapter>=0 AND x.chapter<? AND x.source_method='native_text' AND x.coverage IN ('native_text','empty')""",
            arrayOf(sha,pin.count.toString())).use{it.moveToFirst();it.getInt(0)}}
        return observed==pin.count&&current(c,sha)==pin
    }
    fun current(c:Context,sha:String):Pin? {
        val pin=NexusBookIndex.DB(c.applicationContext).use{h->
            h.readableDatabase.rawQuery("""SELECT source_location,updated,lower(mime),chapter_count,declared_languages FROM books
                WHERE sha=? AND lower(mime) IN ('application/epub+zip','text/plain','application/pdf','application/vnd.openxmlformats-officedocument.wordprocessingml.document')
                AND state='complete' AND chapter_count>0 AND next_chapter=chapter_count""",arrayOf(sha)).use{
                if(it.moveToFirst()&&!it.isNull(0))Pin(it.getLong(0),it.getLong(1),it.getString(2),it.getInt(3),it.getString(4)?:"[]") else null
            }
        }?:return null
        if(pin.location<=0||pin.stamp<=0)return null
        val original=NexusRegistry(c).findLocation(pin.location,sha)?:return null
        if(!original.mime.equals(pin.mime,true))return null
        if(sectioned(pin.mime)&&NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?.domain?.equals("Books",true)!=true)return null
        return pin
    }
}
