package com.asterion.nexus

/** Explicit dialogue syntax, never inferred from ordinary unlabelled
 * narration. Capacity fragmentation preserves the exact owner text. */
internal object NexusVoiceDialoguePlan{
    const val POLICY="nexus.voice-dialogue/1"
    const val CONTEXT="asterion.voice-dialogue-prior-context/1"
    data class Turn(val ordinal:Int,val speaker:String,val text:String)
    data class Fragment(val turn:Int,val speaker:String,val text:String,val continued:Boolean)
    fun parse(script:String):List<Turn>{
        NexusVoiceScript.admit(script)
        val lines=script.lineSequence().filter(String::isNotBlank).toList()
        require(lines.isNotEmpty()){ "Enter labelled dialogue turns." }
        val turns=lines.mapIndexed{i,line->
            val colon=line.indexOf(':')
            require(colon>0&&colon<line.lastIndex){"Turn ${i+1}: write Speaker: words."}
            val speaker=line.substring(0,colon).trim();val text=line.substring(colon+1).trim()
            require(speaker.isNotBlank()&&text.isNotBlank())
            Turn(i,speaker,text)
        }
        require(turns.map{it.speaker}.toSet().size>=2){"Dialogue needs at least two named speakers."}
        return turns
    }
    fun expand(turns:List<Turn>,prepared:String):List<Fragment>{
        val parts=prepared.lineSequence().filter(String::isNotBlank).map(String::trim).toList()
        var turn=0;var offset=0
        val result=ArrayList<Fragment>(parts.size)
        for(text in parts){
            require(turn<turns.size);val current=turns[turn]
            require(text.isNotBlank()&&current.text.startsWith(text,offset)){"Dialogue planning changed the original words."}
            result+=Fragment(current.ordinal,current.speaker,text,offset>0)
            offset+=text.length
            require(offset==current.text.length||!current.text[offset].isLowSurrogate())
            while(offset<current.text.length&&current.text[offset].isWhitespace())offset++
            if(offset==current.text.length){turn++;offset=0}
        }
        require(turn==turns.size&&offset==0){"Dialogue planning omitted original words."}
        return result
    }
    fun elapsed(previousEnd:Long?,currentStart:Long):Long{
        require(currentStart>=0&&(previousEnd==null||previousEnd in 0..currentStart))
        return if(previousEnd==null)0L else currentStart-previousEnd
    }
}
