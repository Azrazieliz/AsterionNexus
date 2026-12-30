package com.asterion.nexus

import android.content.Context
import android.os.ParcelFileDescriptor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.security.KeyPairGenerator
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Single app-private, unnumbered signed .asterion conclusion authority.
 * The evidence clock/owner authority remain Nexus's database, not the package
 * signer; the signer is the existing protected local owner authority, never an evaluator.
 * No caller-supplied path, raw observation, or Executable dependency. */
internal object NexusOwnerKnowledgeNative {
    const val SCHEMA="asterion.owner-conclusions.native/1"
    @JvmStatic private external fun request0(path:String,key:String,publicKey:String,request:String):String
    private fun path(c:Context,id:String):File {
        require(UUID.fromString(id).toString()==id)
        val root=File(c.noBackupFilesDir.canonicalFile,"nexus-owner-knowledge").also{
            require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()||it.isDirectory))
        }
        return File(root,"$id.asterion").also{require(it.canonicalFile==it)}
    }
    private fun call(c:Context,id:String,revision:Long,rows:List<JSONObject>,write:Boolean):JSONObject{
        require(revision>=0&&rows.size<=100)
        System.loadLibrary("asterion_store")
        val file=path(c,id)
        val q=JSONObject().put("schema",SCHEMA).put("authority",id).put("revision",revision)
            .put("operation",if(write)"issue"else"read").put("rows",JSONArray(rows))
        val publicKey=OwnerKeys.publicKey(file,id,write)
            ?:return JSONObject().also{require(!file.exists()){"Existing native Knowledge owner key unavailable"}}.put("schema",SCHEMA).put("authority",id).put("revision",revision)
                .put("nativeRevision",JSONObject.NULL).put("rows",JSONArray(rows.map{JSONObject.NULL}))
        val raw=if(write)OwnerKeys.withSigner(file,id){key->request0(file.path,key.path,publicKey,q.toString())}
            else request0(file.path,"",publicKey,q.toString())
        return JSONObject(raw).also{r->
            require(r.getString("schema")==SCHEMA&&r.getString("authority")==id&&r.getLong("revision")==revision&&r.getJSONArray("rows").length()==rows.size)
            if(write||!r.isNull("nativeRevision"))require(NexusCorpusProtocol.sha.matches(r.getString("nativeRevision")))
            for(i in rows.indices){
                val supplied=rows[i];val observed=r.getJSONArray("rows").optJSONObject(i)
                if(observed==null){require(!write);continue}
                require(observed.getString("authority")==id&&observed.getString("domain")==supplied.getString("domain")&&
                    observed.getString("scope")==supplied.getString("scope")&&observed.getString("term")==supplied.getString("term")&&
                    observed.getLong("dependency")==supplied.getLong("dependency")&&observed.getLong("issuedRevision")<=revision)
                if(write)require(observed.getLong("issuedRevision")==supplied.getLong("issuedRevision")&&
                    (if(supplied.isNull("conclusion"))observed.isNull("conclusion") else !observed.isNull("conclusion")&&NexusCorpusProtocol.same(observed.getJSONObject("conclusion"),supplied.getJSONObject("conclusion"))))
            }
        }
    }
    /** One separate, scope-specific local signer: no dependence on the
     * specialist operator key. Only AES-GCM wrapped seed survives the process;
     * native signing receives the seed by an unlinked scratch descriptor. */
    private object OwnerKeys {
        private val p=NexusCorpusProtocol
        private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        private fun alias(id:String)="nexus.personal-knowledge.v1.$id"
        private fun decode(hex:String):ByteArray{
            require(hex.length%2==0&&hex.length<=2048&&hex.all{it in "0123456789abcdef"})
            return ByteArray(hex.length/2){hex.substring(it*2,it*2+2).toInt(16).toByte()}
        }
        private fun wrapper(id:String,create:Boolean):SecretKey {
            val name=alias(id);val store=store()
            if(!store.containsAlias(name)){
                check(create){"The original personal Knowledge key is unavailable"}
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
                    init(KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());generateKey()
                }
            }
            return store.getKey(name,null) as SecretKey
        }
        private fun record(file:File)=AtomicFile(File(file.parentFile,file.nameWithoutExtension+".signer.json"))
        private fun existing(file:File)=record(file).let{it.baseFile.exists()||File(it.baseFile.path+".bak").exists()}
        private fun initial(file:File)=AtomicFile(File(file.parentFile,file.nameWithoutExtension+".signer-initializing"))
        private fun syncDirectory(file:File){
            val directory=Os.open(file.parentFile!!.path,OsConstants.O_RDONLY,0)
            try{Os.fsync(directory)}finally{Os.close(directory)}
        }
        /** Persist a new-authority transaction before creating its wrapping
         * key. Losing power after AndroidKeyStore commits that key no longer
         * strands an otherwise unissued owner Knowledge forever. An old
         * unexplained key without this transaction remains non-replaceable. */
        private fun beginInitial(file:File,id:String){
            check(!file.exists()){"Preserve the existing personal Knowledge identity"}
            val marker=initial(file)
            if(marker.baseFile.exists()||File(marker.baseFile.path+".bak").exists()){
                val text=marker.openRead().use{require(it.channel.size() in 1..128);it.readBytes().toString(Charsets.UTF_8)}
                check(text=="nexus-personal-knowledge-initial:1:"+id)
                return
            }
            check(!store().containsAlias(alias(id))){"Preserve the existing personal Knowledge identity"}
            val out=marker.startWrite()
            try{out.write(p.utf8("nexus-personal-knowledge-initial:1:"+id));marker.finishWrite(out)}
            catch(error:Throwable){marker.failWrite(out);throw error}
            syncDirectory(file)
        }
        private fun endInitial(file:File){
            val marker=initial(file)
            if(marker.baseFile.exists()||File(marker.baseFile.path+".bak").exists()){
                marker.delete();syncDirectory(file)
            }
        }
        @Synchronized private fun seed(file:File,id:String,create:Boolean):Pair<String,ByteArray>?{
            val record=record(file)
            if(existing(file)){
                val row=record.openRead().use{require(it.channel.size() in 1..4096);JSONObject(it.readBytes().toString(Charsets.UTF_8))}
                require(row.getString("schema")=="nexus.personal-knowledge-signer/1"&&row.getString("authority")==id)
                val public=row.getString("publicKey");require(p.sha.matches(public))
                val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE,wrapper(id,false),GCMParameterSpec(128,decode(row.getString("nonce"))))
                cipher.updateAAD(p.utf8(id+":"+public))
                val key=cipher.doFinal(decode(row.getString("encryptedSeed"))).also{require(it.size==32)}
                try{endInitial(file);return public to key}catch(error:Throwable){key.fill(0);throw error}
            }
            if(!create)return null
            // Never replace an authority using a new key after loss of the
            // original protection. Legacy mode can still re-evaluate evidence.
            beginInitial(file,id)
            val pair=KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
            val encoded=pair.private.encoded;val pub=pair.public.encoded
            require(encoded.size==48&&p.hex(encoded.copyOfRange(0,16))=="302e020100300506032b657004220420"&&
                pub.size==44&&p.hex(pub.copyOfRange(0,12))=="302a300506032b6570032100")
            val raw=encoded.copyOfRange(16,48);encoded.fill(0)
            try{
                val public=p.hex(pub.copyOfRange(12,44));val cipher=Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE,wrapper(id,true));cipher.updateAAD(p.utf8(id+":"+public))
                val row=JSONObject().put("schema","nexus.personal-knowledge-signer/1").put("authority",id).put("publicKey",public)
                    .put("nonce",p.hex(cipher.iv)).put("encryptedSeed",p.hex(cipher.doFinal(raw)))
                val out=record.startWrite();try{out.write(p.utf8(row.toString()));record.finishWrite(out)}catch(error:Throwable){record.failWrite(out);throw error}
                syncDirectory(file);endInitial(file)
                return public to raw.clone()
            }finally{raw.fill(0)}
        }
        fun publicKey(file:File,id:String,create:Boolean):String?=seed(file,id,create)?.let{(pub,raw)->raw.fill(0);pub}
        fun <T> withSigner(file:File,id:String,action:(File)->T):T {
            val raw=checkNotNull(seed(file,id,false)).second
            try{
                val path=File(file.parentFile,"owner-descriptor-"+UUID.randomUUID())
                val fd=Os.open(path.path,OsConstants.O_CREAT or OsConstants.O_EXCL or OsConstants.O_RDWR or OsConstants.O_CLOEXEC,384)
                try{
                    Os.remove(path.path);var offset=0
                    while(offset<raw.size)offset+=Os.write(fd,raw,offset,raw.size-offset).also{require(it>0)}
                    Os.lseek(fd,0,OsConstants.SEEK_SET)
                    return ParcelFileDescriptor.dup(fd).use{action(File("/proc/self/fd/"+it.fd))}
                }finally{Os.close(fd);path.delete()}
            }finally{raw.fill(0)}
        }
    }
    fun read(c:Context,id:String,revision:Long,rows:List<JSONObject>)=call(c,id,revision,rows,false)
    fun issue(c:Context,id:String,revision:Long,rows:List<JSONObject>)=call(c,id,revision,rows,true)
}
