package com.azrael.pixivdumpsync

import android.content.Context
import com.openlocal.office.core.FgPermanentStorage

/** Upload policy and transport projection. Credentials are issued exclusively
 * by the same authority as browsing, and never written by an upload path. */
object NduSettings {
    private const val PREF = "nocturne_ndus_cloud"
    private const val KUROHA_DIR = "kuroha_dir"
    private const val KYORA_DIR = "kyora_dir"
    fun currentAccountScope(ctx:Context)=FgPermanentStorage.current(ctx)?.upload.orEmpty()
    fun accountScope(ctx:Context)=currentAccountScope(ctx)
    fun enabled(ctx:Context)=FgPermanentStorage.current(ctx)?.paused==false
    fun expired(ctx:Context)=FgPermanentStorage.current(ctx)?.expired==true
    /** A legacy testing preference must never choose the storage destination. */
    @Suppress("UNUSED_PARAMETER")
    fun cloudOnly(ctx:Context):Boolean = true
    // A generation is a revocation boundary, not a transfer grant. The
    // outbox separately binds each one-off approval to one exact request.
    private const val UPLOAD_POLICY="publication-epoch"
    private const val PHONE_WAKE="confirmed-phone-wake"
    internal fun policyEpoch(ctx:Context):Long=ctx.getSharedPreferences(PREF,0).getLong(UPLOAD_POLICY,1L)
    internal fun oneOffEpoch(ctx:Context):Long{
        val state=ctx.getSharedPreferences(PREF,0)
        if(enabled(ctx))return 0L
        return state.getLong(PHONE_WAKE,0L).takeIf{it>0L&&it==state.getLong(UPLOAD_POLICY,1L)}?:0L
    }
    internal fun allowsPass(ctx:Context,oneOff:Long,power:AppPower.Ticket?=null):Boolean=
        cloudOnly(ctx)&&(if(power==null)AppPower.enabled(ctx) else AppPower.current(ctx,power))&&
            (if(oneOff==0L)enabled(ctx) else oneOff>0L&&oneOffEpoch(ctx)==oneOff)
    @Synchronized internal fun requestPhoneWake(ctx:Context,epoch:Long){
        check(epoch>0L&&epoch==policyEpoch(ctx)&&AppPower.enabled(ctx)&&cloudOnly(ctx))
        if(!enabled(ctx)&&oneOffEpoch(ctx)!=epoch)
            check(ctx.getSharedPreferences(PREF,0).edit().putLong(PHONE_WAKE,epoch).commit())
    }
    @Synchronized internal fun setPaused(ctx:Context,paused:Boolean){
        if(enabled(ctx)==!paused)return
        if(paused){
            check(ctx.getSharedPreferences(PREF,0).edit().remove(PHONE_WAKE)
                .putLong(UPLOAD_POLICY,Math.incrementExact(policyEpoch(ctx))).commit())
        }
        FgPermanentStorage.pause(ctx,paused)
        if(paused)NduPhoneBodyCancellation.live.powerOff()
        NduCloudScheduler.configure(ctx,!paused)
        if(!paused)NduCloudScheduler.requestImmediate(ctx)
    }
    fun domain(ctx:Context)=FgPermanentStorage.current(ctx)?.host?:"www.terabox.com"

    fun destination(ctx: Context, category: String): String {
        require(category in setOf("kuroha","kyora","x","comics","videos",
            "books","games","assets","koikatsu","images","torrents","creators","audio","originals"))
        val key = when(category) {
            "kuroha"->KUROHA_DIR;"kyora"->KYORA_DIR
            else->category+"_dir"
        }
        val folder = when(category) {
            "kuroha"->"Kuroha";"kyora"->"Kyora"
            "x"->"X";"comics"->"Comics"
            "videos"->"Videos";"books"->"Books";"games"->"Games"
            "assets"->"Assets";"koikatsu"->"Koikatsu"
            "images"->"Images";"torrents"->"Torrents"
            "creators"->"Creators";"audio"->"Audio"
            else->"Originals"
        }
        val fallback="/Nocturne/$folder"
        return ctx.getSharedPreferences(PREF,0).getString(key,fallback) ?: fallback
    }
    internal fun configuredDestination(ctx:Context,category:String):String?{
        val key=when(category){"kuroha"->KUROHA_DIR;"kyora"->KYORA_DIR;else->category+"_dir"}
        return ctx.getSharedPreferences(PREF,0).getString(key,null)
    }
    fun validateDirectory(input: String): String {
        // Preserve actual provider path spelling (including Unicode and
        // dots within a name). Reject traversal segments, not harmless text.
        val path = (if(input.startsWith("/"))input else input.trim()).trimEnd('/')
        require(path.length>=2&&path.toByteArray(Charsets.UTF_8).size<=4096&&path.startsWith("/")&&
            '\\' !in path && path.none(Char::isISOControl) &&
            path.split('/').drop(1).all { it.isNotBlank() && it!="." && it!=".." }) {
            "Choose a valid existing cloud folder"
        }
        return path
    }
    internal class Session(val token:String,val scope:String)
    internal fun session(ctx:Context):Session?=uploadAccounts(ctx).singleOrNull()?.let{Session(it.token,it.scope)}
    internal class UploadAccount(val browserScope:String,val scope:String,val token:String,val host:String,
                                 internal val cipherIdentity:String)
    internal fun uploadAccount(ctx:Context,browserScope:String):UploadAccount?{
        val owner=FgPermanentStorage.current(ctx)?.takeIf{it.browser==browserScope}?:return null
        return try{
            UploadAccount(owner.browser,owner.upload,owner.token(),owner.host,owner.generation)
                .takeIf{uploadBindingCurrent(ctx,it)}
        }catch(_:Exception){null}
    }
    internal fun uploadAccounts(ctx:Context):List<UploadAccount> =
        listOfNotNull(FgPermanentStorage.current(ctx)?.let{uploadAccount(ctx,it.browser)})
    internal fun stillAuthorized(ctx:Context,account:UploadAccount)=uploadBindingCurrent(ctx,account)
    internal fun uploadBindingCurrent(ctx:Context,account:UploadAccount):Boolean{
        val owner=FgPermanentStorage.current(ctx)?:return false
        return owner.generation==account.cipherIdentity&&owner.browser==account.browserScope&&
            owner.upload==account.scope&&owner.host==account.host
    }
    internal fun browserForReceipt(ctx:Context,scope:String):String?=
        FgPermanentStorage.current(ctx)?.takeIf{it.upload==scope}?.browser
    internal fun hasAccount(ctx:Context,browserScope:String)=FgPermanentStorage.current(ctx)?.browser==browserScope
    internal class UploadDirectory(val byBrowser:Map<String,String>,val retained:Boolean)
    internal fun checkedUploadDirectory(ctx:Context,browsers:Collection<String>):UploadDirectory{
        val owner=FgPermanentStorage.checked(ctx)?:return UploadDirectory(emptyMap(),false)
        check(owner.browser in browsers)
        return UploadDirectory(mapOf(owner.browser to owner.upload),true)
    }
    internal fun phoneWakeScopes(ctx:Context):Map<String,String> =
        FgPermanentStorage.current(ctx)?.let{mapOf(it.upload to it.browser)}.orEmpty()

    internal fun holdRemoteImports(ctx:Context,account:UploadAccount,
            rejected:NduTeraboxClient.SessionRejected):Boolean =
        rejected.code in setOf(-6,-9,2)&&holdExpired(ctx,account)
    internal fun holdRemoteImports(ctx:Context,account:UploadAccount,
            rejected:com.openlocal.office.core.FgTeraboxClient.MetadataFailure):Boolean =
        rejected.sessionExpired&&holdExpired(ctx,account)
    @Synchronized private fun holdExpired(ctx:Context,account:UploadAccount):Boolean =
        expired(ctx)&&stillAuthorized(ctx,account)&&TeraBoxRemoteQueue(ctx).use{it.holdRejectedLogin(account.scope)}>0

    /** Recovery is repeatable after process death. The marker is consumed
     * only once the exact original account's durable queues have recovered. */
    @Synchronized internal fun acknowledgeVerifiedSession(ctx:Context,account:UploadAccount):Boolean{
        val owner=FgPermanentStorage.checked(ctx)?:return false
        if(!owner.recovery||owner.expired||!stillAuthorized(ctx,account))return false
        NduCloudQueue(ctx).use{it.sessionRestored(account.scope)}
        TeraBoxRemoteQueue(ctx).use{it.sessionRestored(account.scope)}
        check(stillAuthorized(ctx,account))
        return true
    }
    internal class InvalidSessionFormat:IllegalArgumentException("Invalid TeraBox session")

    fun parseNdus(input: String): String {
        val raw=input.trim()
        if(raw.length>16*1024||raw.any{it.isISOControl()&&it!='\t'})throw InvalidSessionFormat()
        val header=Regex("^(?:cookie|set-cookie)\\s*:\\s*",RegexOption.IGNORE_CASE)
        val isHeader=header.containsMatchIn(raw)
        val body=header.replaceFirst(raw,"")
        val prefix=Regex("^ndus\\s*=",RegexOption.IGNORE_CASE)
        val value=if(isHeader||body.contains(';')||prefix.containsMatchIn(body)){
            val fields=body.split(';').map(String::trim).filter{prefix.containsMatchIn(it)}
            if(fields.size!=1)throw InvalidSessionFormat()
            fields.single().substringAfter('=').trim().let{quoted->
                if(quoted.length>=2&&quoted.first()=='"'&&quoted.last()=='"')quoted.drop(1).dropLast(1) else quoted
            }
        }else body
        // '=' is part of the opaque value, not another field delimiter.
        if(value.length !in 12..4096||value.any{it.code !in 0x21..0x7e||it in ";,\"\\"})
            throw InvalidSessionFormat()
        return value
    }
    fun configured(ctx:Context)=enabled(ctx)&&!expired(ctx)
}
