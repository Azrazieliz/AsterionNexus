package com.asterion.nexus

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Callable synthetic fixture; authored without running device operations. */
internal object NexusTranslationPageRecoveryFixture{
    fun checkRecovery(context:Context){
        val root=File(context.cacheDir,"translation-proof-fixture-"+UUID.randomUUID())
        check(root.mkdirs())
        try{
            val data=File(root,"page.png")
            data.writeBytes(byteArrayOf(1,2,3,4))
            val digest=data.inputStream().use{NexusTranslationCheckpoint.sha(it){false}}
            val receipt=File(root,"page.json")
            receipt.writeText(JSONObject().put("source","fixture").put("revision","r1")
                .put("page",7).put("sha256",digest).toString())
            fun retained(revision:String="r1",stop:()->Boolean={false})=
                NexusTranslationCheckpoint.retainedPage(receipt,65536,stop,{j->
                    j.getString("source")=="fixture"&&j.getString("revision")==revision&&j.getInt("page")==7
                },mapOf("sha256" to data))
            check(retained()!=null)
            check(retained("r2")==null)
            data.writeBytes(byteArrayOf(1,2,3,5))
            check(retained()==null)
            data.writeBytes(byteArrayOf(1,2,3,4))
            check(retained()!=null)
            check(runCatching{retained(stop={true})}.exceptionOrNull() is InterruptedException)
            receipt.delete()
            check(retained()==null)
        }finally{root.deleteRecursively()}
    }
}
