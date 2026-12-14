package com.asterion.nexus
import android.content.Context
import java.io.File
import java.util.ArrayDeque

/** Authored for a later authorized engineering run; no OCR or model needed. */
object NexusPdfReflowFixture {
    fun verify(context:Context){
        val file=File.createTempFile("pdf-words-", ".xhtml", context.cacheDir)
        try{
            val source=NexusPdfReflow.Capture("雨\r\n\n雪","pdf_text")
            val proof=NexusPdfReflow.write(file,5,256,320,source,{if(it=="雨")"Rain & mist" else "Snow"},{false})
            val html=file.readText()
            fun read(markup:String){
                val words=ArrayDeque(listOf("Rain & mist","Snow"))
                NexusPdfReflow.readback(markup,proof,{words.pollFirst()},{false})
            }
            read(html)
            check(runCatching{read(html.replace("Snow","Wrong"))}.isFailure)
            check(runCatching{read(html.replace("data-next=\"3\"","data-next=\"2\""))}.isFailure)
            check(runCatching{read(html.replace("data-pdf-page=\"5\"","data-pdf-page=\"6\""))}.isFailure)
        }finally{file.delete()}
    }
}
