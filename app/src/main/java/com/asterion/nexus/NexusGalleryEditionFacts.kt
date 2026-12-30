package com.asterion.nexus

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.ailm.android.runtime.PersonalRating
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONArray
import org.json.JSONObject

/** Same-edition descriptive alias. Staged metadata is accessible ONLY after
 * the ordinary verified retirement transaction records its exact predecessor,
 * successor and operation lineage. Neither a copied tag nor a saved rating
 * becomes fresh owner feedback, a new recognition receipt, or deletion proof. */
internal object NexusGalleryEditionFacts {
    private const val DB="nexus_gallery_equivalent_facts.sqlite"
    private class Store(c:Context):SQLiteOpenHelper(c,DB,null,1){
        override fun onCreate(db:SQLiteDatabase){db.execSQL("CREATE TABLE retained(new_sha TEXT NOT NULL,old_sha TEXT NOT NULL,operation TEXT NOT NULL,account TEXT NOT NULL,body TEXT NOT NULL,PRIMARY KEY(new_sha,old_sha,operation))")}
        override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown equivalent metadata schema")
    }
    data class Saved(val facts:StandaloneRuntime.GalleryFacts?,val facets:List<NexusPersonalUnderstanding.Facet>,val decision:PersonalRating.Decision?)
    private fun strings(a:JSONArray)=List(a.length()){a.getString(it)}.toSet()
    private fun array(s:Set<String>)=JSONArray(s.sorted())
    private fun encode(f:StandaloneRuntime.GalleryFacts)=JSONObject().put("characters",array(f.characters)).put("series",array(f.series)).put("tags",array(f.tags))
        .put("subjects",JSONArray(f.subjectTags.map(::array))).put("subjectCharacters",JSONArray(f.subjectCharacters.map{it?:JSONObject.NULL}))
        .put("memberships",JSONArray(f.memberships.map{JSONArray().put(it.seriesId?:JSONObject.NULL).put(it.seriesName?:JSONObject.NULL).put(it.characterId?:JSONObject.NULL).put(it.characterName?:JSONObject.NULL)}))
        .put("attributeTags",array(f.subjectAttributeTags))
    private fun decode(o:JSONObject):StandaloneRuntime.GalleryFacts {
        fun optional(a:JSONArray,i:Int)=if(a.isNull(i))null else a.getString(i)
        val subjects=o.getJSONArray("subjects");val ids=o.getJSONArray("subjectCharacters");val membership=o.getJSONArray("memberships")
        return StandaloneRuntime.GalleryFacts(strings(o.getJSONArray("characters")),strings(o.getJSONArray("series")),strings(o.getJSONArray("tags")),
            List(subjects.length()){strings(subjects.getJSONArray(it))},List(ids.length()){optional(ids,it)},
            List(membership.length()){i->membership.getJSONArray(i).let{StandaloneRuntime.GalleryMembership(optional(it,0),optional(it,1),optional(it,2),optional(it,3))}},strings(o.getJSONArray("attributeTags")))
    }
    fun retained(c:Context,sha:String):Saved? {
        if(!c.getDatabasePath(DB).isFile||!sha.matches(Regex("[0-9a-f]{64}")))return null
        val rows=Store(c).use{h->h.readableDatabase.rawQuery("SELECT old_sha,operation,account,body FROM retained WHERE new_sha=?",arrayOf(sha)).use{r->
            buildList{while(r.moveToNext())add(listOf(r.getString(0),r.getString(1),r.getString(2),r.getString(3)))}}}
        val valid=NexusRegistry(c).corpusReadDatabase().use{db->rows.filter{r->
            FgTeraboxClient.retainedScopeActive(c,r[2])&&db.rawQuery("SELECT 1 FROM content_relations WHERE output_sha=? AND source_sha=? AND kind='media_edition_supersedes' AND operation=?",
                arrayOf(sha,r[0],r[1])).use{it.moveToFirst()}}}
        val body=valid.singleOrNull()?.get(3)?.let(::JSONObject)?:return null
        val facets=body.getJSONArray("facets");val decision=body.optJSONObject("rating")?.let{PersonalRating.Decision(it.getInt("score"),it.getLong("stamp"))}
        return Saved(body.optJSONObject("facts")?.let(::decode),List(facets.length()){i->facets.getJSONArray(i).let{NexusPersonalUnderstanding.Facet(it.getString(0),it.getString(1),it.getString(2))}},decision)
    }
    /** Caller holds the exact original retirement lease and has independently
     * verified logical equivalent rendition metadata and both source pins. */
    fun stage(c:Context,account:String,old:FgCloudRevision.Selection,next:FgCloudRevision.Selection,oldSha:String,newSha:String,operation:String):Boolean {
        if(oldSha==newSha||old.md5==null||next.md5==null)return false
        val registry=NexusRegistry(c)
        if(NexusObservedLibrary.retainedCloudProof(c,account,old.objectId,old.path,old.size,old.md5)!=oldSha||
            NexusObservedLibrary.retainedCloudProof(c,account,next.objectId,next.path,next.size,next.md5)!=newSha)return false
        fun core(pin:FgCloudRevision.Selection)=if(FgTeraboxClient.mime(pin.path).startsWith("image/"))
            NexusCloudIdentity.boundArtwork(c,FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin),NexusCloudOperations.Remote(account,pin.objectId,pin.path,pin.size,checkNotNull(pin.md5))) else null
        val priorCore=core(old);val successorCore=core(next)
        val inherited=retained(c,oldSha)
        val current=priorCore?.let{StandaloneRuntime.nexusGalleryFacts(c,it.imageId,it.uri)}
        // If a bound predecessor cannot be read, do not claim metadata has
        // been preserved and permit retirement. A newer rendition remains.
        if(priorCore!=null&&current==null)return false
        val facts=current?.takeIf{it.currentlyAnalysed||it.tags.isNotEmpty()||it.memberships.isNotEmpty()}?:inherited?.facts
        val facets=(NexusPreferenceEvidence.verifiedLibraryDescriptor(c,oldSha,requireCurrent=true)?.facets?:inherited?.facets.orEmpty())
            .filter{it.role in setOf("observed","subject","treatment","composition","narrative","material","motion","acoustic")}
        fun decisions(sha:String,pin:FgCloudRevision.Selection,native:PersonalRating.Decision?,alias:PersonalRating.Decision?)=
            registry.galleryRatingDecisions(sha,account,pin.objectId,pin.size,pin.modified,pin.md5).map{PersonalRating.Decision(it.score,it.observedAt)}+listOfNotNull(native,alias)
        fun latest(rows:List<PersonalRating.Decision>):PersonalRating.Decision?{
            val stamp=rows.maxOfOrNull{it.observedAt}?:return null
            val same=rows.filter{it.observedAt==stamp}.distinct()
            check(same.size==1){"Conflicting equivalent edition rating"};return same.single()
        }
        val prior=latest(decisions(oldSha,old,priorCore?.decision,inherited?.decision))
        val successor=latest(decisions(newSha,next,successorCore?.decision,retained(c,newSha)?.decision))
        if(prior!=null&&successor!=null&&prior.score!=successor.score)return false
        val body=JSONObject().put("facts",facts?.let(::encode)?:JSONObject.NULL)
            .put("facets",JSONArray(facets.map{JSONArray(listOf(it.role,it.key,it.value))}))
            .put("rating",prior?.let{JSONObject().put("score",it.score).put("stamp",it.observedAt)}?:JSONObject.NULL)
        Store(c).use{h->h.writableDatabase.execSQL("INSERT OR REPLACE INTO retained VALUES(?,?,?,?,?)",arrayOf(newSha,oldSha,operation,account,body.toString()))}
        // No source facts can be consulted using this record before the
        // ordinary Registry lineage commits. No additional rating is saved.
        return true
    }
}
