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

/**
 * Cloud destination is opt-in. OAuth access tokens are encrypted with the Android
 * Keystore and are never written to the source tree, Logcat or unencrypted prefs.
 * TeraBox grants Open Platform credentials to approved applications separately.
 */
object TeraboxSettings {
    private const val PREFS = "kuroha_terabox"
    private const val KEY_ALIAS = "kuroha-terabox-oauth-v1"
    private const val TOKEN_KEY = "encrypted_oauth_access_token"
    private const val DIRECTORY_KEY = "remote_directory"
    private const val ENABLED_KEY = "cloud_enabled"
    private const val SCOPE_KEY = "publication_scope"

    internal class Session(val scope:String,val token:String,val directory:String){
        override fun toString()="Open Platform session"
    }
    private fun change(context:Context,edit:(android.content.SharedPreferences)->Unit){
        CloudUploadQueue(context).use{queue->queue.changeAuthorization{
            val prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            edit(prefs)
            queue.recordAuthorization(prefs.getString(SCOPE_KEY,"").orEmpty(),
                prefs.getString(DIRECTORY_KEY,"").orEmpty(),prefs.getBoolean(ENABLED_KEY,false))
        }}
    }
    @Synchronized internal fun session(context:Context):Session?{
        val prefs=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        if(prefs.getString(SCOPE_KEY,"").isNullOrBlank()&&prefs.contains(TOKEN_KEY))change(context){
            check(it.edit().putString(SCOPE_KEY,java.util.UUID.randomUUID().toString()).commit()){"Open Platform account binding could not be saved"}
        }
        // A single preference snapshot keeps the encrypted token and its
        // opaque identity together while another screen replaces credentials.
        val values=prefs.all
        if(values[ENABLED_KEY]!=true)return null
        val scope=values[SCOPE_KEY] as? String?:return null
        val folder=values[DIRECTORY_KEY] as? String?:return null
        if(!validDirectory(folder))return null
        val token=decrypt(values[TOKEN_KEY] as? String?:return null)?:return null
        CloudUploadQueue(context).use{it.recordAuthorization(scope,folder,true,onlyIfAbsent=true)}
        return Session(scope,token,folder).takeIf{stillAuthorized(context,it)}
    }
    internal fun stillAuthorized(context:Context,session:Session):Boolean=
        AppPower.enabled(context)&&CloudUploadQueue(context).use{it.authorized(session.scope,session.directory)}

    fun enabled(context: Context): Boolean =
        NduSettings.cloudOnly(context) &&
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(ENABLED_KEY, false)

    @Synchronized fun setEnabled(context: Context, enabled: Boolean) {
        change(context){check(it.edit().putBoolean(ENABLED_KEY,enabled).commit()){"Open Platform setting could not be saved"}}
    }

    fun remoteDirectory(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(DIRECTORY_KEY, "").orEmpty()

    @Synchronized fun setRemoteDirectory(context: Context, directory: String) {
        require(validDirectory(directory)) {
            "Use your full TeraBox Open Platform application folder."
        }
        change(context){check(it.edit().putString(DIRECTORY_KEY,directory.trim().trimEnd('/')).commit()){"Open Platform destination could not be saved"}}
    }

    fun validDirectory(directory: String): Boolean {
        val s = directory.trim().trimEnd('/')
        return s.startsWith("/") && s.length > 2 && !s.contains("..") &&
            !s.contains('?') && !s.contains('#') && !s.contains('\\') &&
            !s.contains('\r') && !s.contains('\n') &&
            s != "/" && java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                .startsWith("/From:", ignoreCase = true)
    }

    fun isConfigured(context: Context): Boolean =
        accessToken(context) != null && validDirectory(remoteDirectory(context))

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore")
        store.load(null)
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
            }.generateKey()
    }

    @Synchronized fun saveAccessToken(context: Context, token: String) {
        val value = token.trim()
        require(value.isNotEmpty()) { "Access token is empty" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
        val ciphertext = Base64.encodeToString(
            cipher.doFinal(value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP
        )
        change(context){prefs->
            val scope=if(decrypt(prefs.getString(TOKEN_KEY,null).orEmpty())==value)
                prefs.getString(SCOPE_KEY,null)?:java.util.UUID.randomUUID().toString()
            else java.util.UUID.randomUUID().toString()
            check(prefs.edit().putString(TOKEN_KEY,"$iv:$ciphertext").putString(SCOPE_KEY,scope).commit()){"Open Platform credentials could not be saved"}
        }
    }

    @Synchronized fun clearAccessToken(context: Context) {
        change(context){check(it.edit().remove(TOKEN_KEY).remove(SCOPE_KEY).putBoolean(ENABLED_KEY,false).commit()){"Open Platform logout could not be saved"}}
    }

    fun accessToken(context: Context): String? {
        val encoded = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(TOKEN_KEY, null) ?: return null
        return decrypt(encoded)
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
