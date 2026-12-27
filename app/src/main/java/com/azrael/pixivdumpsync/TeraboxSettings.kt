package com.azrael.pixivdumpsync

import android.content.Context
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Read-only compatibility for previously approved Open Platform sandbox
 * jobs. No enrollment, selection, authorization creation or new requests. */
object TeraboxSettings {
    private const val PREFS = "kuroha_terabox"
    private const val KEY_ALIAS = "kuroha-terabox-oauth-v1"
    private const val TOKEN_KEY = "encrypted_oauth_access_token"
    private const val DIRECTORY_KEY = "remote_directory"
    private const val ENABLED_KEY = "cloud_enabled"
    private const val SCOPE_KEY = "publication_scope"

    internal class Session(val scope:String,val token:String,val directory:String,val generation:String=""){
        internal var domains:TeraboxUploader.Domains?=null
        override fun toString()="Retained sandbox transfer"
    }
    internal class Target(val scope:String,val directory:String,val generation:String)
    internal fun retainedTarget(context:Context):Target?{
        val owner=com.openlocal.office.core.FgPermanentStorage.current(context)?:return null
        if(owner.expired||owner.paused)return null
        val values=context.getSharedPreferences(PREFS,0).all
        if(values[ENABLED_KEY]!=true)return null
        val scope=values[SCOPE_KEY] as? String?:return null
        val folder=values[DIRECTORY_KEY] as? String?:return null
        if(!validDirectory(folder))return null
        return Target(scope,folder,owner.generation)
    }
    internal fun session(context:Context):Session?{
        val target=retainedTarget(context)?:return null
        if(!CloudUploadQueue(context).use{it.hasDue(target,System.currentTimeMillis())})return null
        val encoded=context.getSharedPreferences(PREFS,0).getString(TOKEN_KEY,null)?:return null
        val token=decrypt(encoded)?:return null
        return Session(target.scope,token,target.directory,target.generation).takeIf{stillAuthorized(context,it)}
    }
    internal fun stillAuthorized(context:Context,session:Session):Boolean=
        AppPower.enabled(context)&&NduSettings.configured(context)&&
            com.openlocal.office.core.FgPermanentStorage.current(context)?.generation==session.generation&&
            CloudUploadQueue(context).use{it.authorized(session.scope,session.directory)}

    fun validDirectory(directory: String): Boolean {
        val s = directory.trim().trimEnd('/')
        return s.startsWith("/") && s.length > 2 && !s.contains("..") &&
            !s.contains('?') && !s.contains('#') && !s.contains('\\') &&
            !s.contains('\r') && !s.contains('\n') &&
            s != "/" && java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                .startsWith("/From:", ignoreCase = true)
    }

    private fun secretKey():SecretKey{
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        return store.getKey(KEY_ALIAS,null) as SecretKey
    }
    private fun decrypt(encoded:String):String? = runCatching {
            val parts = encoded.split(':', limit = 2)
            require(parts.size == 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
}
