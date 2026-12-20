package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Plain Voice input never delegates to the explicit performance notation. */
internal object NexusVoiceScript {
    // No reinterpretation occurs without a bar; reuse those old work keys.
    // Bar-bearing plain takes must not reopen an old technical-notation take.
    fun interpretation(script:String,literal:Boolean):String?=
        if(literal&&'|' in script)"literal-v1" else null

    private fun phrase(line:String):JSONObject{
        val fields=line.split('|',limit=5).map{it.trim()}
        require(fields.size in 1..4)
        val text=if(fields.size==1)fields[0]else fields[1]
        val locale=if(fields.size==1)"" else fields[0]
        require(text.isNotBlank())
        fun words(index:Int)=fields.getOrNull(index).orEmpty().split(Regex("\\s+")).filter{it.isNotBlank()}
        val phones=words(2).map{it.toInt().also{n->require(n>0)}}
        val notes=words(3).map{item->
            val pair=item.split('/')
            require(pair.size==2)
            JSONObject().put("frequency_hz",pair.first().toDouble().also{require(it.isFinite()&&it>=1)})
                .put("samples",pair.last().toInt().also{require(it>0)})
        }
        require(phones.isEmpty()||locale.isNotEmpty())
        require(notes.isEmpty()||phones.size==notes.size)
        return JSONObject().put("language",locale).put("text",text).put("phones",JSONArray(phones)).put("notes",JSONArray(notes))
    }
    fun rows(script:String,literal:Boolean):List<JSONObject>{
        require(script.length<=131072){"This script exceeds the private text allowance."}
        val bytes=script.toByteArray(Charsets.UTF_8)
        require(bytes.size<=131072&&bytes.toString(Charsets.UTF_8)==script){"Use at most 131,072 complete UTF-8 bytes."}
        val lines=script.lineSequence().filter{it.isNotBlank()}.take(1025).toList()
        require(lines.size in 1..1024){"Use 1–1,024 nonempty phrase lines."}
        return lines.mapIndexed{i,line->
            try {
                if(literal)JSONObject().put("language","").put("text",line.trim())
                    .put("phones",JSONArray()).put("notes",JSONArray())
                else phrase(line)
            }catch(_:IllegalArgumentException){
                throw IllegalArgumentException("Phrase ${i+1}: enter words, or language | words | phone IDs | Hz/samples with one note per phone.")
            }
        }
    }
}
