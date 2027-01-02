package com.asterion.nexus

import com.azrael.pixivdumpsync.NexusPdfHybridReading

/** Gallery reading is not publication qualification. Preserve supported
 * source text when the visual observation fails, but never label a partial
 * native text layer as complete or concatenate conflicting OCR wording. */
internal object NexusPdfDocumentEvidence {
    data class Observation(val text:String,val coverage:String)
    fun reconciled(result:NexusPdfHybridReading.Result):Observation {
        val text=result.parts.joinToString("\n"){it.text}
        return Observation(text,when{
            result.parts.isEmpty()->"ocr_no_text"
            result.parts.any{it.nativeIndices.isEmpty()}->"ocr_reconciled"
            else->"native_text"
        })
    }
    fun fallback(native:String,observed:String?,boxes:Int?,recognized:Int?):Observation? {
        if(native.isNotBlank())return Observation(native,"native_text_unreconciled_visual")
        if(observed==null)return null
        return Observation(observed,when{
            observed.isBlank()->"ocr_no_text"
            boxes==null||recognized==null||recognized<boxes->"ocr_partial_regions"
            else->"ocr_unvalidated"
        })
    }
}
