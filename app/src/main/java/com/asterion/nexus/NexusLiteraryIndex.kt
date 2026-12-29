package com.asterion.nexus

import android.content.Context

/** Exact, completed Book index authority. Plain text is eligible only when
 * independently classified in Books; its synthetic sections are not chapters.
 * Never acquire, infer a vote or promote an incomplete reading projection. */
internal object NexusLiteraryIndex {
    const val EPUB = "application/epub+zip"
    const val TXT = "text/plain"
    data class Pin(val location:Long,val stamp:Long,val mime:String,val count:Int,val languages:String)
    fun current(c:Context,sha:String):Pin? {
        val pin=NexusBookIndex.DB(c.applicationContext).use{h->
            h.readableDatabase.rawQuery("""SELECT source_location,updated,lower(mime),chapter_count,declared_languages FROM books
                WHERE sha=? AND lower(mime) IN ('application/epub+zip','text/plain')
                AND state='complete' AND chapter_count>0 AND next_chapter=chapter_count""",arrayOf(sha)).use{
                if(it.moveToFirst()&&!it.isNull(0))Pin(it.getLong(0),it.getLong(1),it.getString(2),it.getInt(3),it.getString(4)?:"[]") else null
            }
        }?:return null
        if(pin.location<=0||pin.stamp<=0)return null
        val original=NexusRegistry(c).findLocation(pin.location,sha)?:return null
        if(!original.mime.equals(pin.mime,true))return null
        if(pin.mime==TXT&&NexusPreferenceEvidence.verifiedLibraryDescriptor(c,sha)?.domain?.equals("Books",true)!=true)return null
        return pin
    }
}
