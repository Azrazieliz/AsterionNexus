package com.asterion.nexus

/** Modality routing hints describe actual filename/MIME, not decoded
 * semantics. A PNG is not declared a Koikatsu card until its format is
 * independently parsed. Unknown packages remain available for inspection. */
internal object NexusCorpusMedia {
    fun modality(name:String,mime:String):String {
        val ext=name.substringAfterLast('.',"").lowercase(java.util.Locale.ROOT)
        return when {
            ext=="gif"||mime=="image/gif"->"gif"
            ext=="ugoira"||mime.contains("ugoira",ignoreCase=true)->"ugoira-container"
            ext in setOf("kkcard","koikatsu","kk","kkp","kkex")->"koikatsu-container"
            ext in setOf("gltf","glb","fbx","obj","dae","stl","ply","vrm","pmx","pmd","blend","usd","usda","usdc","usdz","3mf","x3d")||mime.startsWith("model/")->"3d"
            ext in setOf("vmd","bvh","anim","motion")->"motion"
            mime.startsWith("image/")->"image-including-uninspected-card-candidates"
            mime.startsWith("video/")->"video-or-animation"
            mime.startsWith("audio/")->"audio-including-voice-and-music"
            mime.startsWith("text/")||ext in setOf("txt","md","json","xml","html","epub","pdf","doc","docx","sdocx","odt","rtf","csv","xlsx","xls","cbz","cbr")->"text-or-document"
            ext in setOf("zip","rar","7z","tar","gz")->"archive-or-compound-evidence"
            else->"other-uninspected-original"
        }
    }
}
