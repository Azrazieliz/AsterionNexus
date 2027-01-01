package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Exact review bindings. No wording may authorize a different OCR region
 * or claim reconstruction of hidden artwork. */
internal object NexusComicReviewPolicy{
    fun regionKey(source:String,geometry:String)=NexusLorePolicy.digest(source.length.toString()+":"+source+":"+geometry)
    fun validWording(text:String)=text.isNotBlank()&&text.length<=8192&&!NexusTranslationQueue.hasCjk(text)&&
        Charsets.UTF_8.newEncoder().canEncode(text)&&text.none{it.isISOControl()||it.category==CharCategory.FORMAT}
    data class Correction(val page:Int,val key:String,val source:String,val english:String)
    class Corrections(rows:List<Correction>){
        private val values=rows.sortedWith(compareBy<Correction>{it.page}.thenBy{it.key})
        private val index=values.associateBy{it.page to it.key}
        val fingerprint=NexusLorePolicy.digest(values.joinToString("\u0000"){
            it.page.toString()+":"+it.key+":"+NexusLorePolicy.digest(it.source)+":"+NexusLorePolicy.digest(it.english)
        })
        fun wording(page:Int,key:String,source:String):String?=
            index[page to key]?.takeIf{it.source==source&&validWording(it.english)}?.english
    }
    data class Bounds(val left:Int,val top:Int,val right:Int,val bottom:Int)
    data class Entry(val key:String,val source:String,val english:String,val reason:String,
                     val bounds:Bounds?,val editable:Boolean,val replaced:Boolean,
                     val fontPx:Int?=null,val changedPixels:Long?=null,val dialogueKey:String?=null)
    /** Navigation only. A flag, abstention or uncertain region is never
     * turned into an approval by moving through the remaining entries. */
    fun undecided(entries:List<Entry>,after:Int,decision:(String)->String?):Int?{
        require(after in -1 until entries.size)
        val remaining=if(after<0)entries.size else entries.size-1
        for(step in 1..remaining){
            val index=(after+step)%entries.size
            if(decision(entries[index].key)==null)return index
        }
        return null
    }
    private fun bounds(value:JSONArray?,width:Int,height:Int):Bounds?{
        if(value==null||value.length()!=4)return null
        val b=Bounds(value.getInt(0),value.getInt(1),value.getInt(2),value.getInt(3))
        return b.takeIf{it.left>=0&&it.top>=0&&it.right<=width&&it.bottom<=height&&it.left<it.right&&it.top<it.bottom}
    }
    /** Recover original ink geometry, not the larger rectangle subsequently
     * occupied by rendered English glyphs. This evidence existed in older
     * receipts even when the new detector uses different line ordinals. */
    fun sourceRegions(receipt:JSONObject):List<NexusComicHistoricalCorrespondence.Region>{
        val w=receipt.getInt("width");val h=receipt.getInt("height")
        require(w>0&&h>0)
        return buildList{
            for(kind in listOf("replaced","unresolved")){
                val rows=receipt.getJSONArray(kind)
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    val source=row.optString("source");val key=row.optString("key");val dialogue=row.optString("dialogue_key").ifBlank{key}
                    val geometry=row.optJSONArray("geometry")?:continue
                    if(source.isBlank()||dialogue.isBlank()||!row.optBoolean("editable_wording")||key!=regionKey(source,geometry.toString())||geometry.length()==0)continue
                    val members=(0 until geometry.length()).map{bounds(geometry.optJSONArray(it),w,h)?:error("Invalid original ink geometry")}
                    val envelope=Bounds(members.minOf{it.left},members.minOf{it.top},members.maxOf{it.right},members.maxOf{it.bottom})
                    add(NexusComicHistoricalCorrespondence.Region(key,dialogue,source,envelope))
                }
            }
        }
    }
    fun entries(receipt:JSONObject):List<Entry>{
        val w=receipt.getInt("width");val h=receipt.getInt("height")
        require(w>0&&h>0)
        val entries=buildList{
            for(kind in listOf("replaced","unresolved")){
                val rows=receipt.getJSONArray(kind)
                require(rows.length()<=10000)
                for(i in 0 until rows.length()){
                    val row=rows.getJSONObject(i)
                    val source=row.optString("source","")
                    val english=if(row.isNull("english"))"" else row.optString("english","")
                    val geometry=row.optJSONArray("geometry")
                    val b=bounds(row.optJSONArray("rect"),w,h)
                    val key=row.optString("key")
                    val editable=row.optBoolean("editable_wording")&&b!=null&&source.isNotBlank()&&
                        geometry!=null&&key==regionKey(source,geometry.toString())
                    val id=if(editable)key else NexusLorePolicy.digest(kind+":"+i+":"+row.toString())
                    add(Entry(id,source,english,row.optString("reason",if(kind=="replaced")"Reconstructed lettering" else "Unresolved region"),
                        b,editable,kind=="replaced",
                        row.optJSONObject("lettering")?.optInt("font_px")?.takeIf{it>0},
                        row.optLong("changed_pixels",0L).takeIf{it>0},
                        row.optString("dialogue_key").takeIf{it.isNotBlank()}))
                }
            }
        }
        val spatial=ordered(entries,receipt.optString("source_language"))
        val keys=NexusComicDialogue.keys(receipt)?:return spatial
        val ranks=keys.withIndex().associate{it.value to it.index}
        require(entries.mapNotNull{it.dialogueKey}.toSet()==ranks.keys){"Missing comic dialogue evidence"}
        return spatial.sortedBy{it.dialogueKey?.let(ranks::getValue)?:Int.MAX_VALUE}
    }

    /** Prefer spatial neighbors over showing all replacements before all
     * abstentions. Legacy receipts without language retain their old order.
     * This is review navigation; it does not certify semantic panel order. */
    fun ordered(entries:List<Entry>,language:String):List<Entry>{
        if(language !in setOf("ja","ko","zh"))return entries
        val sorted=entries.filter{it.bounds!=null}.sortedBy{it.bounds!!.top}
        val out=ArrayList<Entry>(entries.size)
        var first=0
        while(first<sorted.size){
            val anchor=sorted[first].bounds!!
            val band=anchor.top+(anchor.bottom-anchor.top)/2
            var after=first+1
            while(after<sorted.size && sorted[after].bounds!!.top<=band)after++
            val group=sorted.subList(first,after)
            out.addAll(group.sortedWith(compareBy<Entry>{
                val box=it.bounds!!
                if(language=="ja")-box.right else box.left
            }.thenBy{it.bounds!!.top}))
            first=after
        }
        out.addAll(entries.filter{it.bounds==null})
        return out
    }
}
