package com.asterion.nexus

/** Only a user-selected finished media/text output is eligible. The
 * generated-content provider still verifies the actual digest during intake;
 * this allowlist never exports qualification JSON, learning or Knowledge. */
internal object NexusGeneratedPublication {
    private val allowed=mapOf(
        "E01" to mapOf("png" to "image/png"),
        "E02" to mapOf("png" to "image/png"),
        "E03" to mapOf("glb" to "model/gltf-binary"),
        "E04" to mapOf("apng" to "image/apng"),
        "E05" to mapOf("wav" to "audio/wav","flac" to "audio/flac"),
        "E06" to mapOf("wav" to "audio/wav"),
        "E07" to mapOf("txt" to "text/plain"))
    private val fileName=Regex("output-[0-9]+[.][a-z]+")
    fun name(saved:NexusIntegratedResults.Saved):String?{
        if(!fileName.matches(saved.file)||saved.bytes<=0L||!NexusCorpusProtocol.sha.matches(saved.sha)
            ||saved.name.isBlank())return null
        val extension=saved.file.substringAfterLast('.')
        val expected=allowed[saved.profile]?.get(extension)?:return null
        if(saved.mime!=expected&&!(expected=="audio/wav"&&saved.mime=="audio/x-wav")&&!(expected=="audio/flac"&&saved.mime=="audio/x-flac"))return null
        return if(saved.name.endsWith("."+extension,ignoreCase=true))saved.name else saved.name+"."+extension
    }
}
