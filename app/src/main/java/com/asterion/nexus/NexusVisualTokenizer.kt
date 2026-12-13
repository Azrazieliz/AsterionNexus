package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Files ByteTokenizer.acquire over the selected *construction* answers only.
 * Frequency ties use lexicographic (left, right) order. Adjacent matches
 * are replaced left-to-right without overlap, one learned rank at a time. */
internal class NexusVisualTokenizer private constructor(val merges: JSONArray, private val rows: List<IntArray>) {
    companion object {
        /** Never assign the embedding of an acquired merge to a new pair. */
        fun reuse(documents:List<ByteArray>,vocabulary:Int,retained:JSONArray,check:()->Unit):NexusVisualTokenizer{
            require(documents.size in 1..2&&documents.all{it.size in 1..6144}&&vocabulary in 264..768)
            require(retained.length()<=vocabulary-264)
            val rows=documents.map{raw->IntArray(raw.size){(raw[it].toInt() and 255)+8}}
            val lengths=rows.map{it.size}.toIntArray()
            for(i in 0 until retained.length()){
                check()
                val rule=retained.getJSONArray(i)
                val code=i+264
                val left=rule.getInt(0)
                val right=rule.getInt(1)
                require(rule.length()==2&&left in 8 until code&&right in 8 until code)
                for((j,row)in rows.withIndex()){
                    var at=0
                    var out=0
                    while(at<lengths[j]){
                        if(at+1<lengths[j]&&row[at]==left&&row[at+1]==right){row[out++]=code;at+=2}
                        else row[out++]=row[at++]
                    }
                    lengths[j]=out
                }
            }
            return NexusVisualTokenizer(retained,rows.mapIndexed{i,row->row.copyOf(lengths[i])})
        }
        fun acquire(documents: List<ByteArray>, vocabulary: Int, check: () -> Unit): NexusVisualTokenizer {
            require(documents.size in 1..2 && vocabulary in 264..768 && documents.all { it.size in 1..6144 })
            val rows = documents.map { raw -> IntArray(raw.size) { (raw[it].toInt() and 255) + 8 } }
            val lengths = rows.map { it.size }.toIntArray()
            val merges = JSONArray()
            val pieces = IntArray(vocabulary) { if (it in 8..263) 1 else 0 }
            var extent = 256
            val counts = IntArray(vocabulary * vocabulary)
            val used = IntArray(lengths.sum())
            for (id in 264 until vocabulary) {
                check()
                var size = 0
                var best = -1
                for ((i, row) in rows.withIndex()) for (j in 1 until lengths[i]) {
                    val pair = row[j - 1] * vocabulary + row[j]
                    if (counts[pair]++ == 0) used[size++] = pair
                    if (best < 0 || counts[pair] > counts[best] || (counts[pair] == counts[best] && pair < best))
                        best = pair
                }
                if (best < 0 || counts[best] < 2) break
                for (i in 0 until size) counts[used[i]] = 0
                val left = best / vocabulary
                val right = best % vocabulary
                pieces[id] = pieces[left] + pieces[right]
                extent += pieces[id]
                require(extent <= 65536)
                merges.put(JSONArray(listOf(left, right)))
                for ((i, row) in rows.withIndex()) {
                    var r = 0
                    var w = 0
                    while (r < lengths[i]) {
                        if (row[r] == left && r + 1 < lengths[i] && row[r + 1] == right) {
                            row[w++] = id
                            r += 2
                        } else row[w++] = row[r++]
                    }
                    lengths[i] = w
                }
            }
            return NexusVisualTokenizer(merges, rows.mapIndexed { i, tokens -> tokens.copyOf(lengths[i]) })
        }
    }

    fun required(index:Int)=rows[index].size+1

    fun teach(fields: JSONObject, index: Int, capacity: Int) {
        val ids = rows[index]
        require(ids.size + 1 <= capacity && capacity in 2..512) { "A complete teacher and EOS must fit the visual profile" }
        fun field(values: List<Int>, type: String) = JSONObject().put("shape", JSONArray(listOf(1, capacity)))
            .put("dtype", type).put("values", JSONArray(values))
        fields.put("tokens", field(List(capacity) { i -> if (i == 0) 1 else ids.getOrNull(i - 1) ?: 0 }, "int32"))
        fields.put("targets", field(List(capacity) { i -> if (i == ids.size) 2 else ids.getOrNull(i) ?: -100 }, "f32le"))
    }
}
