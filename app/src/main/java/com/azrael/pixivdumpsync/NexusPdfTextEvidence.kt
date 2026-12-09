package com.azrael.pixivdumpsync

import com.asterion.nexus.NexusBookOcr
import org.json.JSONArray
import org.json.JSONObject

/** A scanned-page text layer is secondary evidence, not the original
 * document or a verified logical reading order. Never discard the raster. */
internal object NexusPdfTextEvidence {
    data class Layer(val text:List<String>,val method:String,val reflow:Boolean,val evidence:JSONObject)
    fun native(reading:NexusPdfReadingOrder.Result)=Layer(reading.text,reading.method,reading.reflow,
        JSONObject().put("kind",if(reading.text.isEmpty())"raster-only" else "native-pdf-text")
            .put("ocrAttempted",false).put("logicalOrderVerified",false))
    fun unavailable(reason:String)=Layer(emptyList(),"source-layout-only",false,
        JSONObject().put("kind","raster-only").put("ocrAttempted",true).put("ocrOutcome",reason)
            .put("logicalOrderVerified",false))
    fun recognized(result:NexusBookOcr.Result):Layer{
        require(result.modelId.isNotBlank()&&result.modelVersion.isNotBlank())
        require(result.boxesDetected>=0&&result.linesRecognized in 0..result.boxesDetected)
        require(result.text.length<=2_000_000){"OCR text exceeds page budget"}
        require(result.regions.size<=result.linesRecognized){"OCR region receipt exceeds recognized line count"}
        val regions=JSONArray()
        for(region in result.regions){
            require(listOf(region.x,region.y,region.width,region.height,region.confidence).all{it.isFinite()})
            require(region.x>=0&&region.y>=0&&region.width>0&&region.height>0&&
                region.x+region.width<=1.000001&&region.y+region.height<=1.000001&&region.confidence in 0.0..1.0)
            regions.put(JSONObject().put("x",region.x).put("y",region.y).put("width",region.width)
                .put("height",region.height).put("confidence",region.confidence))
        }
        // Preserve the model's actual text, including newlines, rather than
        // discard text whose geometric region receipt was unavailable.
        val text=if(result.text.isBlank())emptyList() else listOf(result.text)
        val evidence=JSONObject().put("kind",if(text.isEmpty())"raster-only" else "offline-ocr")
            .put("ocrAttempted",true).put("ocrOutcome",if(text.isEmpty())"no-recognized-text" else "recognized-unreviewed")
            .put("modelId",result.modelId).put("modelVersion",result.modelVersion)
            .put("boxesDetected",result.boxesDetected).put("linesRecognized",result.linesRecognized)
            .put("inputWidth",result.sourceWidth).put("inputHeight",result.sourceHeight)
            .put("regions",regions).put("regionReceiptComplete",result.sourceWidth>0&&result.sourceHeight>0&&regions.length()==result.linesRecognized)
            .put("logicalOrderVerified",false)
        return Layer(text,if(text.isEmpty())"source-layout-only" else "ocr-native-order-unverified",false,evidence)
    }
}
