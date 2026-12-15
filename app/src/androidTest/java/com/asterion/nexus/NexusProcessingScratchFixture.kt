package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import java.io.File
import java.util.function.BooleanSupplier

/** Isolated fixture: no real Library data, account or provider I/O. */
internal object NexusProcessingScratchFixture {
    fun checkLeases(base:Context){
        val area=File.createTempFile("processing-fixture-",".tmp",base.cacheDir)
        check(area.delete()&&area.mkdir())
        try {
            val cache=File(area,"cache").apply{check(mkdir())}
            val files=File(area,"files").apply{check(mkdir())}
            val app=object:ContextWrapper(base){
                override fun getCacheDir()=cache
                override fun getFilesDir()=files
            }
            val stop=BooleanSupplier{false}
            val root=File(cache,"nexus-processing-v2").apply{check(mkdir())}
            val dead=File(root,"media-"+"1".repeat(32)).apply{check(mkdir())}
            File(dead,"lease").writeText("")
            File(dead,"source.part").writeText("abandoned")
            val outside=File(root,"reader-source").apply{writeText("untouched")}
            NexusProcessingScratch.obtain(app,stop){}.use{held->
                check(!dead.exists()&&outside.readText()=="untouched")
                held.file.writeText("open")
                NexusProcessingScratch.obtain(app,stop){}.use{other->
                    check(held.file!=other.file&&held.file.readText()=="open")
                    other.file.writeText("other")
                }
                check(held.file.isFile)
            }
            check(root.listFiles()?.toList()==listOf(outside))
        }finally{area.deleteRecursively()}
    }
}
