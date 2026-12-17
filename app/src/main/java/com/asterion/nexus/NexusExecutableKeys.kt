package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Host cryptographic identity, not a user-visible Executable artifact. The
 * native writer consumes its existing 32-byte Ed25519 seed ABI through an
 * unlinked descriptor. Only Keystore-encrypted material survives a process. */
internal object NexusExecutableKeys {
    private const val OPERATOR = "nexus.integrated.operator.v1"
    private const val WRAPPING = "nexus.integrated.signer.v1"
    private val p = NexusCorpusProtocol
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    /** Read a previously enrolled verifier without creating signing authority. */
    @Synchronized fun existingOperator(): PublicKey? = store().getCertificate(OPERATOR)?.publicKey

    @Synchronized fun operator(): PublicKey {
        if (!store().containsAlias(OPERATOR)) {
            val spec = KeyGenParameterSpec.Builder(OPERATOR, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256).build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
                initialize(spec); generateKeyPair()
            }
        }
        return checkNotNull(store().getCertificate(OPERATOR)).publicKey
    }
    internal fun existingOperator():PublicKey =
        store().getCertificate(OPERATOR)?.publicKey ?: error("The existing operator proof key is unavailable")

    fun sign(bytes: ByteArray): ByteArray {
        operator()
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(store().getKey(OPERATOR, null) as PrivateKey); update(bytes); sign()
        }
    }
    private fun wrapping(create: Boolean, alias:String): SecretKey {
        if (!store().containsAlias(alias)) {
            check(create) { "Original device signing key is unavailable" }
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        }
        return store().getKey(alias, null) as SecretKey
    }
    private fun decode(hex: String): ByteArray {
        require(hex.length % 2 == 0 && hex.length <= 2048 && hex.all { it in "0123456789abcdef" })
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
    private fun root(c:Context,create:Boolean=true)=File(c.noBackupFilesDir.canonicalFile,"nexus-integrated-keys").also {
        require(it.canonicalFile==it && (it.isDirectory || create&&(it.mkdirs()||it.isDirectory)))
    }
    @Synchronized private fun seed(c:Context,independent:Boolean=false,create:Boolean=true):Pair<String,ByteArray> {
        val alias=if(independent)"nexus.independent.wrapper.v1" else WRAPPING
        val file=AtomicFile(File(root(c,create),if(independent)"independent.json" else "signer.json"))
        fun readRetained(handle:FileInputStream):JSONObject=handle.use {
            require(it.channel.size() in 1..4096)
            JSONObject(it.readBytes().toString(Charsets.UTF_8))
        }
        if(file.baseFile.exists()||File(file.baseFile.path+".bak").exists()) {
            val primary=file.baseFile
            val row=if(create)readRetained(file.openRead()) else {
                require(primary.canonicalFile==primary && Files.isRegularFile(primary.toPath(),LinkOption.NOFOLLOW_LINKS) &&
                    listOf(".bak",".new").none { File(primary.path+it).exists() })
                readRetained(FileInputStream(primary))
            }
            val public = row.getString("publicKey")
            require(row.getString("schema") == "nexus.integrated-signer/1" && p.sha.matches(public))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapping(false,alias), GCMParameterSpec(128, decode(row.getString("nonce"))))
            cipher.updateAAD(p.utf8(public))
            return public to cipher.doFinal(decode(row.getString("encryptedSeed"))).also { require(it.size == 32) }
        }
        check(create&&!store().containsAlias(alias)){"Protected signing material is missing; existing identities were preserved"}
        val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val encoded = pair.private.encoded
        val public = pair.public.encoded
        require(encoded.size == 48 && p.hex(encoded.copyOfRange(0, 16)) == "302e020100300506032b657004220420" &&
            public.size == 44 && p.hex(public.copyOfRange(0, 12)) == "302a300506032b6570032100") {
            "Native Ed25519 seed serialization is unavailable on this installation"
        }
        val raw = encoded.copyOfRange(16, 48)
        encoded.fill(0)
        try {
            val key = p.hex(public.copyOfRange(12, 44))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrapping(true,alias)); cipher.updateAAD(p.utf8(key))
            val row = JSONObject().put("schema", "nexus.integrated-signer/1").put("publicKey", key)
                .put("nonce", p.hex(cipher.iv)).put("encryptedSeed", p.hex(cipher.doFinal(raw)))
            val out = file.startWrite()
            try { out.write(p.utf8(row.toString())); file.finishWrite(out) }
            catch (failure: Throwable) { file.failWrite(out); throw failure }
            val fd=Os.open(root(c).path,OsConstants.O_RDONLY,0)
            try{Os.fsync(fd)}finally{Os.close(fd)}
            return key to raw.clone()
        } finally { raw.fill(0) }
    }
    fun publicKey(c: Context): String = seed(c).let { (public, raw) -> raw.fill(0); public }
    fun <T> withSigner(c: Context, action: (File) -> T): T = withKey(c,false,action)
    fun evaluatorKey(c:Context):String=seed(c,true).let{(key,raw)->raw.fill(0);require(key!=publicKey(c));key}
    /** Read-only identity confirmation. No provider, signer port, key
     * enrollment or AtomicFile recovery. Private bytes never leave this scope. */
    internal fun existingEvaluatorKey(c:Context):String {
        val review=seed(c,true,create=false).let { (key,raw)->raw.fill(0);key }
        val producer=seed(c,false,create=false).let { (key,raw)->raw.fill(0);key }
        require(review!=producer) {"A producer cannot be the independent evaluator"}
        return review
    }
    // The evaluator has no arbitrary sign operation or caller-supplied callback.
    fun observe(c:Context,request:JSONObject,signal:android.os.CancellationSignal):JSONObject{
        require(request.getString("operation")=="phoneReview")
        return withKey(c,true){fd->
            try{NexusFirstFiles.reviewLocal(request.put("signingKeyFile",fd.path).toString(),signal)}
            finally{request.remove("signingKeyFile")}
        }
    }
    private fun <T> withKey(c:Context,independent:Boolean,action:(File)->T):T {
        val (_, raw) = seed(c,independent)
        try {
            val path = File(root(c), "descriptor-" + java.util.UUID.randomUUID())
            val fd = Os.open(path.path, OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_RDWR or OsConstants.O_CLOEXEC, 384)
            try {
                // The public Android Os API exposes remove, not unlink. The
                // exclusively created entry is a regular file; remove unlinks it.
                Os.remove(path.path)
                var offset = 0
                while (offset < raw.size) offset += Os.write(fd, raw, offset, raw.size - offset)
                Os.lseek(fd, 0, OsConstants.SEEK_SET)
                return ParcelFileDescriptor.dup(fd).use { action(File("/proc/self/fd/" + it.fd)) }
            } finally { Os.close(fd); path.delete() }
        } finally { raw.fill(0) }
    }
}
