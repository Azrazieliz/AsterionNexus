package com.asterion.nexus

import android.content.Context
import org.json.JSONObject

/** Reusable, explicitly saved user-authored Sound directions. These are
 * drafts, not signed carrier tasks, audio results or new learning grants.
 * Always recheck the selected current Artist before an ordinary Run. */
internal object NexusSoundDirectionStore {
    data class Direction(val title:String,val brief:String,val sections:String,val elapsed:Boolean,
                         val seconds:String,val tempo:String,val beats:String,val bars:String,
                         val seed:String,val artistSha:String?,val search:Boolean,val barMemory:Boolean,val methodologySha:String?=null,val additionalArtistShas:List<String> = emptyList()){
        init{
            require(methodologySha==null||NexusCorpusProtocol.sha.matches(methodologySha))
            require(additionalArtistShas.all(NexusCorpusProtocol.sha::matches)&&additionalArtistShas.distinct().size==additionalArtistShas.size&&(artistSha==null||artistSha !in additionalArtistShas))
        }
        fun wire()=JSONObject().put("schema","nexus.sound-direction/1").put("title",title)
            .put("brief",brief).put("sections",sections).put("elapsed",elapsed).put("seconds",seconds)
            .put("tempo",tempo).put("beats",beats).put("bars",bars).put("seed",seed)
            .put("artistSha",artistSha?:JSONObject.NULL).put("search",search).put("barMemory",barMemory).apply{methodologySha?.let{put("methodologySha",it)};if(additionalArtistShas.isNotEmpty())put("additionalArtistShas",org.json.JSONArray(additionalArtistShas))}
    }
    fun from(row:JSONObject):Direction{
        require(row.getString("schema")=="nexus.sound-direction/1")
        val artist=row.optString("artistSha").takeIf{!row.isNull("artistSha")}
        require(artist==null||NexusCorpusProtocol.sha.matches(artist))
        return Direction(row.getString("title"),row.getString("brief"),row.getString("sections"),
            row.getBoolean("elapsed"),row.getString("seconds"),row.getString("tempo"),row.getString("beats"),
            row.getString("bars"),row.getString("seed"),artist,row.getBoolean("search"),row.getBoolean("barMemory"),row.optString("methodologySha").takeIf{row.has("methodologySha")},row.optJSONArray("additionalArtistShas")?.let{ar->(0 until ar.length()).map(ar::getString)}.orEmpty())
    }
    private fun prefs(c:Context,project:String)=c.getSharedPreferences(
        "nexus-sound-directions-"+NexusCorpusProtocol.digest(project),Context.MODE_PRIVATE)
    fun list(c:Context,project:String):List<Direction> =
        prefs(c,project).all.values.mapNotNull{value->runCatching{from(JSONObject(value as String))}.getOrNull()}
            .sortedWith(compareBy<Direction>{it.title}.thenBy{it.brief})
    fun save(c:Context,project:String,direction:Direction){
        require(direction.title.isNotBlank()&&direction.brief.isNotBlank()&&direction.seed.isNotBlank())
        val wire=direction.wire()
        check(prefs(c,project).edit().putString(NexusCorpusProtocol.digest(wire),wire.toString()).commit()){
            "Could not retain the Sound direction."
        }
    }
    fun remove(c:Context,project:String,direction:Direction){
        check(prefs(c,project).edit().remove(NexusCorpusProtocol.digest(direction.wire())).commit())
    }
}
