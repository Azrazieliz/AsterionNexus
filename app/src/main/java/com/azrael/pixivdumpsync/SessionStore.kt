package com.azrael.pixivdumpsync

import android.content.Context

object SessionStore {
    private const val PREFS = "pixivdump_prefs"
    private const val COOKIE_KEY = "pixiv_cookie"
    private const val VERIFIED_KEY = "pixiv_session_verified"
    private const val LAST_SYNC_KEY = "last_sync_summary"
    private const val AUTO_SYNC_KEY = "auto_sync"
    private const val FOLLOWING_FEED_ENABLED_KEY = "following_feed_enabled"
    private const val FOLLOWING_FEED_CURSOR_KEY = "following_feed_cursor"
    private const val FOLLOWING_PREVIEW_KEY = "following_preview_json"
    private const val BACKGROUND_ARTIST_OFFSET_KEY = "background_artist_offset"
    private const val LAST_AUTO_SYNC_AT_KEY = "last_auto_sync_at"
    private const val LAST_AUTO_SYNC_RESULT_KEY = "last_auto_sync_result"
    private const val EXCLUDED_TAGS_KEY = "excluded_artwork_tags"

    fun excludedTagsText(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(EXCLUDED_TAGS_KEY, "").orEmpty()

    fun excludedTags(context: Context): Set<String> =
        TagExclusionPolicy.parse(excludedTagsText(context))

    fun setExcludedTagsText(context: Context, value: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(EXCLUDED_TAGS_KEY, value.trim()).apply()
    }

    fun normalizeCookieInput(raw: String): String {
        var value = raw.trim()
        if (value.startsWith("Cookie:", ignoreCase = true)) {
            value = value.substringAfter(':').trim()
        }
        return value
            .replace("\r", "")
            .split('\n')
            .map { it.trim().trimEnd(';') }
            .filter { it.isNotBlank() }
            .joinToString("; ")
    }

    fun saveCookie(context: Context, value: String, verified: Boolean = false) {
        AppDb(context).use{db->db.changePublicationSession{
        db.setPublicationSetting("authorized","0")
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(COOKIE_KEY, normalizeCookieInput(value))
            .putBoolean(VERIFIED_KEY, verified)
            .commit()){"Pixiv session could not be saved"}
        db.setPublicationSetting("account",pixivUserIdFromCookie(context).orEmpty())
        db.setPublicationSetting("authorized",if(verified)"1" else "0")
        }}
        DownloadStateSignals.previewAccessChanged(context)
    }

    fun markVerified(context: Context) {
        AppDb(context).use{db->db.changePublicationSession{
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(VERIFIED_KEY, true)
            .commit()){"Pixiv verification could not be saved"}
        db.setPublicationSetting("account",pixivUserIdFromCookie(context).orEmpty())
        db.setPublicationSetting("authorized","1")
        }}
        DownloadStateSignals.previewAccessChanged(context)
    }

    fun clearCookie(context: Context) {
        AppDb(context).use{db->db.changePublicationSession{
        db.setPublicationSetting("authorized","0")
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .remove(COOKIE_KEY)
            .remove(VERIFIED_KEY)
            .commit()){"Pixiv logout could not be saved"}
        db.setPublicationSetting("account","")
        }}
        DownloadStateSignals.previewAccessChanged(context)
    }

    fun cookie(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(COOKIE_KEY, null)
            ?.takeIf { it.isNotBlank() }

    fun isLoggedIn(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getBoolean(VERIFIED_KEY, false) &&
            cookie(context)?.contains("PHPSESSID=") == true
    }

    fun pixivUserIdFromCookie(context: Context): String? = accountFromCookie(cookie(context))

    internal fun accountFromCookie(raw:String?):String? {
        val session = raw
            ?.split(';')
            ?.map { it.trim() }
            ?.firstOrNull { it.startsWith("PHPSESSID=") }
            ?.substringAfter('=')
            ?: return null

        return session.substringBefore('_')
            .takeIf { it.isNotBlank() && it.all(Char::isDigit) }
    }

    /** Read the cookie and its verification flag from one preference snapshot. */
    internal fun verifiedCookie(context:Context):String?{
        val state=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).all
        val raw=state[COOKIE_KEY] as? String
        return raw?.takeIf{state[VERIFIED_KEY]==true&&accountFromCookie(it)!=null}
    }
    internal fun verifiedAccount(context:Context):String?=accountFromCookie(verifiedCookie(context))
    private fun accountKey(context:Context,key:String,owner:String?=verifiedAccount(context)):String=
        key+":"+(owner?:"disconnected")

    fun setLastSyncSummary(context: Context, value: String,owner:String?=verifiedAccount(context)) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(accountKey(context,LAST_SYNC_KEY,owner), value).apply()
    }

    fun lastSyncSummary(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(accountKey(context,LAST_SYNC_KEY), "Never synced") ?: "Never synced"

    fun setAutoSync(context: Context, enabled: Boolean) {
        val owner=verifiedAccount(context)?:return
        setAutoSync(context,enabled,owner)
    }

    internal fun setAutoSync(context: Context,enabled:Boolean,owner:String){
        AppDb(context,owner).use{db->db.changePublicationSession{
            check(db.currentPixivAccount()==owner&&verifiedAccount(context)==owner){"Pixiv account changed"}
            db.setPublicationSetting("automatic:"+owner,if(enabled)"1" else "0")
            check(db.accountPublicationSetting(owner,"automatic")==enabled){"Pixiv automatic setting not saved"}
        }}
    }

    fun autoSync(context: Context): Boolean = authorizedSetting(context,"automatic")

    fun setFollowingFeedEnabled(context: Context, enabled: Boolean) {
        val owner=verifiedAccount(context)?:return
        setFollowingFeedEnabled(context,enabled,owner)
    }

    internal fun setFollowingFeedEnabled(context: Context,enabled:Boolean,owner:String){
        AppDb(context,owner).use{db->db.changePublicationSession{
            check(db.currentPixivAccount()==owner&&verifiedAccount(context)==owner){"Pixiv account changed"}
            db.setPublicationSetting("feed:"+owner,if(enabled)"1" else "0")
            check(db.accountPublicationSetting(owner,"feed")==enabled){"Pixiv Following setting not saved"}
        }}
    }

    fun followingFeedEnabled(context: Context): Boolean = authorizedSetting(context,"feed")

    /** The durable authorization row is also the UI and scheduler setting.
     * A crash cannot separate a preference toggle from the publication gate. */
    private fun authorizedSetting(context:Context,name:String):Boolean{
        val owner=verifiedAccount(context)?:return false
        return AppDb(context,owner).use{it.accountPublicationSetting(owner,name)}
    }

    fun setFollowingFeedCursor(context: Context, illustId: String?,owner:String?=verifiedAccount(context)) {
        if(owner==null)return
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (illustId.isNullOrBlank()) editor.remove(accountKey(context,FOLLOWING_FEED_CURSOR_KEY,owner))
        else editor.putString(accountKey(context,FOLLOWING_FEED_CURSOR_KEY,owner),illustId)
        editor.apply()
    }

    fun followingFeedCursor(context: Context,owner:String?=verifiedAccount(context)): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(accountKey(context,FOLLOWING_FEED_CURSOR_KEY,owner),null)
            ?.takeIf { it.isNotBlank() }

    fun setFollowingPreviewJson(context: Context, value: String?,owner:String?=verifiedAccount(context)) {
        if(owner==null)return
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (value.isNullOrBlank()) editor.remove(accountKey(context,FOLLOWING_PREVIEW_KEY,owner))
        else editor.putString(accountKey(context,FOLLOWING_PREVIEW_KEY,owner),value)
        editor.apply()
    }

    fun followingPreviewJson(context: Context): String? =
        verifiedAccount(context)?.let{followingPreviewJson(context,it)}

    internal fun followingPreviewJson(context:Context,owner:String):String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(accountKey(context,FOLLOWING_PREVIEW_KEY,owner),null)
            ?.takeIf { it.isNotBlank()&&verifiedAccount(context)==owner }

    fun backgroundArtistOffset(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(accountKey(context,BACKGROUND_ARTIST_OFFSET_KEY),0)
            .coerceAtLeast(0)

    fun setBackgroundArtistOffset(context: Context, value: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(accountKey(context,BACKGROUND_ARTIST_OFFSET_KEY),value.coerceAtLeast(0))
            .apply()
    }

    fun setLastAutoSyncResult(context: Context,result:String,owner:String?=verifiedAccount(context)) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putLong(accountKey(context,LAST_AUTO_SYNC_AT_KEY,owner),System.currentTimeMillis())
            .putString(accountKey(context,LAST_AUTO_SYNC_RESULT_KEY,owner),result)
            .apply()
    }

    fun lastAutoSyncAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(accountKey(context,LAST_AUTO_SYNC_AT_KEY),0L)

    fun lastAutoSyncResult(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(accountKey(context,LAST_AUTO_SYNC_RESULT_KEY),"Never run") ?: "Never run"
}
