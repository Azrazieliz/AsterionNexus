package com.azrael.galleryflow

import android.content.Context

object Prefs {
    private const val NAME = "galleryflow_prefs"
    private const val AUTO_SYNC = "auto_sync"
    private const val EXCLUDED_TAGS = "excluded_tags"
    private const val SCOPED = "blocked_sites_migrated_v2"

    /** Several independent providers use site:all. A label change isn't a
     * registration change, but a new provider, path, kind or id always is. */
    internal fun tagScope(site:SourceEntity): String {
        val registration=com.azrael.pixivdumpsync.SiteControls.registrationKey(site.canonicalUrl)
            .ifBlank { site.canonicalUrl }
        val key=listOf(site.source.wireName,site.stableId,site.kind,registration)
            .joinToString(""){it.length.toString()+":"+it}
        return "site_tags_v2:"+java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')}
    }

    /** Preserve the effect of an older shared exclusion on every then-saved
     * registration exactly once. A subsequently added site cannot inherit it.
     * No global filters or live/backfill permissions change. */
    @Synchronized internal fun scopeLegacyTags(context:Context,db:android.database.sqlite.SQLiteDatabase){
        val prefs=context.getSharedPreferences(NAME,Context.MODE_PRIVATE)
        if(prefs.getBoolean(SCOPED,false))return
        val editor=prefs.edit()
        for((key,value)in prefs.all){
            if(!key.startsWith("blocked_for_")||value !is String||value.isBlank())continue
            val id=key.removePrefix("blocked_for_")
            db.rawQuery("SELECT source,canonical_url,kind FROM entities WHERE entity_id=?",arrayOf(id)).use{cursor->
                while(cursor.moveToNext()){
                    val type=SourceId.entries.firstOrNull{it.wireName==cursor.getString(0)}?:continue
                    val scoped=tagScope(SourceEntity(type,id,"",cursor.getString(1),cursor.getString(2)))
                    if(!prefs.contains(scoped))editor.putString(scoped,value)
                }
            }
        }
        check(editor.putBoolean(SCOPED,true).commit()){"Website filter migration could not be recorded"}
    }

    fun siteExcludedTags(context:Context,site:SourceEntity):String =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(tagScope(site),"").orEmpty()
    fun setSiteExcludedTags(context:Context,site:SourceEntity,text:String):Boolean{
        val current=GalleryDb(context).use{it.registrations(site.stableId,site.source.wireName).singleOrNull()}
            ?:return false
        if(current.canonicalUrl!=site.canonicalUrl||current.kind!=site.kind)return false
        return context.getSharedPreferences(NAME,Context.MODE_PRIVATE).edit()
            .putString(tagScope(site),text.trim()).commit()
    }
    fun effectiveExcludedTags(context:Context,entity:EntityRecord): String =
        excludedTags(context) + "\n" + siteExcludedTags(context,GalleryRequestScope.saved(entity))

    fun excludedTags(context: Context): String =
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString(EXCLUDED_TAGS, "").orEmpty()
    fun setExcludedTags(context: Context, text: String) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .edit().putString(EXCLUDED_TAGS, text.trim()).apply()
    }

    fun autoSync(context: Context): Boolean = context.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean(AUTO_SYNC, true)
    fun setAutoSync(context: Context, value: Boolean) {
        context.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean(AUTO_SYNC, value).apply()
    }
}
