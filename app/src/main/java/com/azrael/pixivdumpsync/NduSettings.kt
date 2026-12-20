package com.azrael.pixivdumpsync

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** An NDUS value grants access to the entire cloud account. Never log or export it. */
object NduSettings {
    private const val PREF = "nocturne_ndus_cloud"
    private const val ALIAS = "nocturne-ndus-aes-gcm-v1"
    private const val SECRET = "ndus_cipher"
    private const val ENABLE = "enabled"
    private const val KUROHA_DIR = "kuroha_dir"
    private const val KYORA_DIR = "kyora_dir"
    private const val DOMAIN = "domain"
    private const val ACCOUNT_SCOPE = "account_scope"
    private const val ACCOUNT_VAULT = "nexus_upload_account_vault"

    /** Opaque account binding, not a credential-derived identifier. */
    fun currentAccountScope(ctx:Context):String=ctx.getSharedPreferences(PREF,0).getString(ACCOUNT_SCOPE,"").orEmpty()
    @Synchronized fun accountScope(ctx:Context):String {
        if(cookie(ctx)==null)return ""
        val old=currentAccountScope(ctx)
        if(old.isNotBlank())return old
        val scope=java.util.UUID.randomUUID().toString()
        check(ctx.getSharedPreferences(PREF,0).edit().putString(ACCOUNT_SCOPE,scope).commit()){"Account scope not saved"}
        return scope
    }

    fun enabled(ctx: Context) = ctx.getSharedPreferences(PREF,0).getBoolean(ENABLE,false)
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
        if(state.getBoolean(ENABLE,false))return 0L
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
    private fun disable(ctx:Context,forget:Boolean){
        val edit=ctx.getSharedPreferences(PREF,0).edit().putBoolean(ENABLE,false)
            .putLong(UPLOAD_POLICY,Math.incrementExact(policyEpoch(ctx))).remove(PHONE_WAKE)
        if(forget)edit.remove(SECRET).remove(ACCOUNT_SCOPE)
        check(edit.commit()){"Could not persist the upload stop"}
        // Revoke only after the policy epoch and wake removal are durable.
        NduPhoneBodyCancellation.live.powerOff()
    }
    @Synchronized fun setEnabled(ctx: Context, yes: Boolean) {
        if(yes)check(ctx.getSharedPreferences(PREF,0).edit().putBoolean(ENABLE,true).commit())
        else disable(ctx,false)
        NduCloudScheduler.configure(ctx,yes)
    }
    fun domain(ctx: Context) = ctx.getSharedPreferences(PREF,0)
        .getString(DOMAIN,"www.terabox.com") ?: "www.terabox.com"
    fun setDomain(ctx: Context, host: String) {
        require(host in allowedDomains) { "Unsupported TeraBox domain" }
        ctx.getSharedPreferences(PREF,0).edit().putString(DOMAIN,host).apply()
    }
    private val allowedDomains = setOf("www.terabox.com","nephobox.com")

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
    fun setDestination(ctx: Context, category: String, directory: String) {
        require(category in setOf("kuroha","kyora"))
        val path = validateDirectory(directory)
        ctx.getSharedPreferences(PREF,0).edit()
            .putString(when(category){
                "kuroha"->KUROHA_DIR;"kyora"->KYORA_DIR
                else->category+"_dir"
            },path).apply()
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
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS,null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
            .apply {
                init(KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
            }.generateKey()
    }
    internal class Session(val token:String,val scope:String)
    @Synchronized internal fun session(ctx:Context):Session?{
        val token=cookie(ctx)?:return null
        val scope=accountScope(ctx)
        return if(scope.isBlank())null else Session(token,scope)
    }
    @Synchronized fun save(ctx: Context, input: String) {
        val cookie = parseNdus(input)
        val previous=this.cookie(ctx)
        val scope=if(previous==cookie)accountScope(ctx) else java.util.UUID.randomUUID().toString()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val a=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)
        val b=Base64.encodeToString(cipher.doFinal(cookie.toByteArray()),Base64.NO_WRAP)
        check(ctx.getSharedPreferences(PREF,0).edit().putString(SECRET,"$a:$b")
            .putString(ACCOUNT_SCOPE,scope).commit()){"Encrypted session not saved"}
    }
    /** Persist encrypted upload sessions separately from the active donor slot.
     * The browser scope is an opaque local account namespace, never a token.
     */
    @Synchronized internal fun saveAccount(ctx:Context,browserScope:String,input:String,uploadScope:String=browserScope){
        require(browserScope.matches(Regex("[0-9a-f-]{36}"))&&uploadScope.matches(Regex("[0-9a-f-]{36}")))
        val token=parseNdus(input)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        val encoded=Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+
            Base64.encodeToString(cipher.doFinal(token.toByteArray()),Base64.NO_WRAP)
        check(!ctx.getSharedPreferences(ACCOUNT_VAULT,0).contains("$browserScope:renewal"))
        check(ctx.getSharedPreferences(ACCOUNT_VAULT,0).edit()
            .putString(browserScope+":cipher",encoded).putString(browserScope+":scope",uploadScope)
            .putString(browserScope+":domain",domain(ctx)).remove(browserScope+":reviewed_session").commit()){"Account upload session not saved"}
    }
    /** Encrypted, immutable account lease for a queued upload. Selection of
     * another destination never changes credentials used by an existing job. */
    internal class UploadAccount(val browserScope:String,val scope:String,val token:String,val host:String,internal val cipherIdentity:String)
    @Synchronized internal fun uploadAccount(ctx:Context,browserScope:String):UploadAccount?{
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        if(vault.contains("$browserScope:renewal")){
            try{resolveRenewal(ctx,browserScope)}catch(_:Exception){return null}
        }
        val encoded=vault.getString(browserScope+":cipher",null)?:return null
        val scope=vault.getString(browserScope+":scope",null)?:return null
        val host=vault.getString(browserScope+":domain",null)?:return null
        if(!browserScope.matches(Regex("[0-9a-f-]{36}"))||!scope.matches(Regex("[0-9a-f-]{36}"))||host !in allowedDomains)return null
        val token=runCatching{readSession(encoded)}.getOrNull()?:return null
        return UploadAccount(browserScope,scope,token,host,encoded)
    }
    private fun sealSession(token:String):String{
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        return Base64.encodeToString(cipher.iv,Base64.NO_WRAP)+":"+
            Base64.encodeToString(cipher.doFinal(token.toByteArray(Charsets.UTF_8)),Base64.NO_WRAP)
    }
    private fun readSession(encoded:String):String{
        val parts=encoded.split(':',limit=2)
        require(parts.size==2)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),Charsets.UTF_8)
    }

    /** The browser and publisher have separate encrypted stores. Make the
     * verified browser replacement the commit point: before it the old lease
     * wins; afterwards an interrupted change repairs only its original slot.
     * No credential, provider subject or file address is written in plaintext. */
    @Synchronized internal fun renewAuthorized(ctx:Context,old:UploadAccount,replacement:String,
            change:com.openlocal.office.core.FgTeraboxClient.VerifiedRenewal){
        check(stillAuthorized(ctx,old))
        val browser=old.browserScope
        val client=com.openlocal.office.core.FgTeraboxClient.forScope(ctx,browser)
        check(client.sameAuthorizedSession(browser,old.token)){"Browsing and upload access no longer match"}
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val encoded=sealSession(parseNdus(replacement))
        check(vault.edit().putString("$browser:renewal",encoded)
            .putString("$browser:previous",old.cipherIdentity)
            .putString("$browser:renewal_scope",old.scope)
            .putString("$browser:renewal_host",old.host).commit()){"Could not prepare renewed access"}
        change.install()
        resolveRenewal(ctx,browser)
        check(vault.getString("$browser:cipher",null)==encoded&&client.sameAuthorizedSession(browser,replacement)){
            "Renewed access was not retained"
        }
    }

    private fun resolveRenewal(ctx:Context,browser:String){
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val encoded=vault.getString("$browser:renewal",null)?:return
        val previous=checkNotNull(vault.getString("$browser:previous",null))
        val scope=checkNotNull(vault.getString("$browser:renewal_scope",null))
        val domain=checkNotNull(vault.getString("$browser:renewal_host",null))
        check(scope.isNotBlank()&&domain in allowedDomains&&
            vault.getString("$browser:scope",null)==scope&&
            vault.getString("$browser:domain",null)==domain&&
            vault.getString("$browser:cipher",null)==previous)
        val client=com.openlocal.office.core.FgTeraboxClient.forScope(ctx,browser)
        val token=readSession(encoded)
        val edit=vault.edit().remove("$browser:renewal").remove("$browser:previous")
            .remove("$browser:renewal_scope").remove("$browser:renewal_host")
        if(client.sameAuthorizedSession(browser,token)){
            // Do not select an account or re-enable a paused destination here.
            val active=ctx.getSharedPreferences(PREF,0)
            if(currentAccountScope(ctx)==scope){
                check(this.domain(ctx)==domain&&cookie(ctx).let{it==token||it==readSession(previous)})
                check(active.edit().putString(SECRET,encoded).commit())
                check(cookie(ctx)==token)
            }
            check(client.sameAuthorizedSession(browser,token))
            // Authentication commits independently of a busy upload ledger.
            // A killed process leaves an exact, retryable acknowledgement
            // for this already authenticated lease, not an upload grant.
            edit.putString("$browser:cipher",encoded)
                .putString("$browser:reviewed_session",renewalWitness(scope,encoded))
        }else check(client.sameAuthorizedSession(browser,readSession(previous)))
        check(edit.commit()){"Failed to persist renewed access"}
    }
    private fun renewalWitness(scope:String,cipher:String):String =
        scope+":"+com.asterion.nexus.NexusOriginalStore.sourceKey(cipher)

    /** Serialize the old session's rejection with credential renewal. */
    @Synchronized internal fun holdRemoteImports(ctx:Context,account:UploadAccount,
                                                  rejected:NduTeraboxClient.SessionRejected):Boolean=
        holdRemoteImports(ctx,account,rejected.code)

    @Synchronized internal fun holdRemoteImports(ctx:Context,account:UploadAccount,
            rejected:com.openlocal.office.core.FgTeraboxClient.MetadataFailure):Boolean=
        rejected.sessionExpired&&rejected.operation in setOf("directory listing","file metadata")&&
            holdRemoteImports(ctx,account,rejected.providerCode)

    // Only the two typed entry points above may request this scoped hold.
    private fun holdRemoteImports(ctx:Context,account:UploadAccount,code:Int):Boolean{
        if(code !in setOf(-6,-9,2)||!stillAuthorized(ctx,account))return false
        return TeraBoxRemoteQueue(ctx).use{it.holdRejectedLogin(account.scope)}>0
    }

    /** Retry only explicit session rejection rows for this exact lease and
     * account. A fresh enrollment/remap cannot consume an older witness.
     * A failed ledger write leaves the witness for the next eligible pass. */
    @Synchronized internal fun acknowledgeVerifiedSession(ctx:Context,account:UploadAccount):Boolean {
        if(!stillAuthorized(ctx,account))return false
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val marker=account.browserScope+":reviewed_session"
        val expected=renewalWitness(account.scope,account.cipherIdentity)
        if(vault.getString(marker,null)!=expected)return false
        val browser=com.openlocal.office.core.FgTeraboxClient.forScope(ctx,account.browserScope)
        check(browser.sameAuthorizedSession(account.browserScope,account.token))
        NduCloudQueue(ctx).use{it.sessionRestored(account.scope)}
        TeraBoxRemoteQueue(ctx).use{it.sessionRestored(account.scope)}
        check(stillAuthorized(ctx,account)&&vault.getString(marker,null)==expected)
        check(vault.edit().remove(marker).commit())
        return true
    }

    /** Receipt projection needs only the saved opaque identity pairing. It
     * cannot restore a session, obtain a credential or select an account. */
    internal fun browserForReceipt(ctx:Context,scope:String):String?{
        if(scope.isBlank())return null
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        return com.openlocal.office.core.FgTeraboxClient.accounts(ctx).singleOrNull{
            vault.getString(it.scope+":scope",null)==scope
        }?.scope
    }
    @Synchronized internal fun uploadAccounts(ctx:Context):List<UploadAccount>{
        val authorized=com.openlocal.office.core.FgTeraboxClient.accounts(ctx).map{it.scope}.toSet()
        val accounts=authorized.mapNotNull{uploadAccount(ctx,it)}
        // An ambiguous legacy mapping is held, never assigned by ordering.
        return accounts.groupBy{it.scope}.values.filter{it.size==1}.map{it.single()}
    }
    @Synchronized internal fun stillAuthorized(ctx:Context,account:UploadAccount):Boolean=uploadBindingCurrent(ctx,account)
    /** Local revocation check without the settings monitor or a restore.
     * A final SQLite writer must not acquire that monitor: session
     * renewal takes it before waiting for this same outbox. */
    internal fun uploadBindingCurrent(ctx:Context,account:UploadAccount):Boolean{
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val browser=account.browserScope
        val marker="$browser:renewal"
        val cipher="$browser:cipher"
        fun matches()=!vault.contains(marker)&&vault.getString(cipher,null)==account.cipherIdentity&&
            vault.getString("$browser:scope",null)==account.scope&&vault.getString("$browser:domain",null)==account.host
        return matches()&&com.openlocal.office.core.FgTeraboxClient.scopeActive(ctx,browser)&&matches()
    }
    internal fun hasAccount(ctx:Context,browserScope:String):Boolean=
        ctx.getSharedPreferences(ACCOUNT_VAULT,0).contains(browserScope+":cipher")
    /** Opaque routing only. An old manual upload can have a vault namespace
     * without any automatic destination. Do not finish a pending renewal,
     * interpret a missing member as "browsing only", or load a credential. */
    internal class UploadDirectory(val byBrowser:Map<String,String>,val retained:Boolean)
    @Synchronized internal fun checkedUploadDirectory(ctx:Context,browsers:Collection<String>):UploadDirectory{
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val legacy=ctx.getSharedPreferences(PREF,0)
        val slots=vault.all.keys.mapTo(hashSetOf()){it.substringBefore(':')}
        val mapped=linkedMapOf<String,String>()
        val claimed=hashSetOf<String>()
        for(browser in browsers){
            if(browser !in slots)continue
            val scope=checkNotNull(vault.getString("$browser:scope",null))
            check(scope.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))&&
                !vault.getString("$browser:cipher",null).isNullOrBlank()&&
                vault.getString("$browser:domain",null) in allowedDomains&&
                claimed.add(scope)){"A saved upload account is incomplete or ambiguous"}
            mapped[browser]=scope
        }
        return UploadDirectory(mapped,slots.isNotEmpty()||legacy.contains(SECRET)||legacy.contains(ACCOUNT_SCOPE))
    }
    /** Foreground recovery checks saved opaque pairings only. Do not select
     * an account, access its token or finish a renewal while opening Home. */
    internal fun phoneWakeScopes(ctx:Context):Map<String,String>{
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        val accounts=com.openlocal.office.core.FgTeraboxClient.accounts(ctx)
        return accounts.mapNotNull{account->
            val browser=account.scope
            val upload=vault.getString(browser+":scope",null)?.takeIf{it.isNotBlank()}?:return@mapNotNull null
            upload to browser
        }.groupBy{it.first}.mapNotNull{(scope,bindings)->
            val browser=bindings.singleOrNull()?.second?:return@mapNotNull null
            if(!hasAccount(ctx,browser)||!com.openlocal.office.core.FgTeraboxClient.scopeActive(ctx,browser))return@mapNotNull null
            scope to browser
        }.toMap()
    }
    @Synchronized internal fun activateAccount(ctx:Context,browserScope:String):String{
        val vault=ctx.getSharedPreferences(ACCOUNT_VAULT,0)
        resolveRenewal(ctx,browserScope)
        val cipher=vault.getString(browserScope+":cipher",null)?:error("Account upload session unavailable")
        val scope=vault.getString(browserScope+":scope",null)?:error("Account identity unavailable")
        val host=vault.getString(browserScope+":domain","www.terabox.com")?:error("Account host unavailable")
        require(host in allowedDomains)
        check(ctx.getSharedPreferences(PREF,0).edit().putString(SECRET,cipher)
            .putString(ACCOUNT_SCOPE,scope).putString(DOMAIN,host).commit()){"Upload account selection failed"}
        return scope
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
    fun cookie(ctx: Context): String? {
        val encoded=ctx.getSharedPreferences(PREF,0).getString(SECRET,null) ?: return null
        return runCatching {
            val parts=encoded.split(':',limit=2)
            require(parts.size==2)
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE,key(),
                GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)))
        }.getOrNull()
    }
    @Synchronized fun clear(ctx: Context) {
        disable(ctx,true)
        NduCloudScheduler.configure(ctx,false)
    }
    fun configured(ctx: Context) = enabled(ctx) && cookie(ctx)!=null
}
