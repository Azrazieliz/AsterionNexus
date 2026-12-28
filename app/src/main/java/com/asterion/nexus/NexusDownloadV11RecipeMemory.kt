package com.asterion.nexus

import android.content.Context
import com.azrael.galleryflow.AdaptiveCatalog
import com.azrael.galleryflow.AdaptiveGalleryAdapter
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.AdaptiveRecipe
import com.azrael.galleryflow.AdaptiveRecipeHistory
import com.azrael.galleryflow.GalleryListing
import org.json.JSONObject
import java.security.MessageDigest

/** The common engine's reusable, verified extraction knowledge. One bank per
 * registered module/website section. Recipes are hints, not permission to
 * acquire a selection or evidence that its original has not changed. */
internal object NexusDownloadV11RecipeMemory {
    fun key(source:NexusDownloadV11Contract.Source,section:String):String{
        val value=listOf("nexus-download-recipe/1",source.module,source.id,section).joinToString("\u0000")
        return "v11:"+MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    fun verifiedRoutes(catalog:AdaptiveCatalog):List<AdaptiveRecipe> =
        catalog.entries.filter{it.url in catalog.verifiedRoutes&&GalleryListing.retainable(it.url)}
            .mapNotNull{catalog.routes[it.url]}.distinct()

    private fun recipes(snapshot:AdaptiveRecipeHistory.Snapshot?)=
        (listOfNotNull(snapshot?.current,snapshot?.previous)+snapshot?.alternatives.orEmpty()).distinct()

    class Session(private val context:Context,source:NexusDownloadV11Contract.Source,private val section:String){
        private val meta=JSONObject(source.metadata)
        private val registered=GalleryListing.retainable(section)&&
            AdaptiveProviderUrl.samePublisher(source.url,section)&&
            !meta.optBoolean("transient")&&source.module!="Unassigned" &&
            NexusDownloadV11Store(context).use{db->
                db.source(source.id,source.module)?.let{it.url==source.url}==true
            }
        private val id=key(source,section)
        private fun read(key:String)=runCatching{AdaptiveRecipeHistory.read(context,key)}.getOrNull()
            ?.takeIf{it.samples>0&&AdaptiveProviderUrl.sameSelection(section,it.seed)}
        private var current=if(registered)read(id)else null
        // Previously verified predecessor procedures are reusable only for
        // the same exact section. The old ledger and scheduler stay retired.
        private val predecessor=if(registered){
            listOf(section,meta.optString("entryUrl")).distinct()
                .filter{GalleryListing.retainable(it)&&AdaptiveProviderUrl.sameSelection(section,it)}
                .flatMap{recipes(read(AdaptiveGalleryAdapter.entityId(it)))}
        }else emptyList()
        fun candidates()=(recipes(current)+predecessor).distinct()
        private fun retain(observed:List<AdaptiveRecipe>,samples:Int){
            if(!registered||samples<=0||observed.isEmpty())return
            // A concurrent inspection must never overwrite a newer verified
            // bank. On a conflict, use the newer bank in this session too.
            runCatching{
                AdaptiveRecipeHistory.verifiedCatalog(context,id,section,current,observed.first(),observed,samples,
                    requireExpected=true)
            }.onSuccess{current=it}.onFailure{
                current=read(id)?:current
                android.util.Log.w("NexusDownload","Verified recipe remained pending: "+it.javaClass.simpleName)
            }
        }
        fun catalogue(catalog:AdaptiveCatalog){
            val observed=verifiedRoutes(catalog)
            retain(observed,catalog.verifiedRoutes.count{url->catalog.entries.any{it.url==url&&GalleryListing.retainable(url)}})
        }
        fun album(recipe:AdaptiveRecipe,promotable:Boolean){
            if(promotable)retain(listOf(recipe),1)
        }
    }
}
