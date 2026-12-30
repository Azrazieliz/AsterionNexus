package com.asterion.nexus

import android.text.Html
import com.openlocal.office.core.LegacyOfficeReader
import com.openlocal.office.core.SdocxSession
import com.openlocal.office.core.UniversalReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal object NexusOfficeDocuments {
    private val kindsByMime = mapOf(
        "application/msword" to "doc",
        "application/vnd.ms-excel" to "xls",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" to "docx",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" to "xlsx",
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" to "pptx",
        "application/vnd.oasis.opendocument.text" to "odt",
        "application/vnd.oasis.opendocument.spreadsheet" to "ods",
        "application/vnd.oasis.opendocument.presentation" to "odp",
        "application/x-sdocx" to "sdocx",
        "application/x-fictionbook+xml" to "fb2",
        "application/x-fictionbook" to "fb2",
        "application/fb2+xml" to "fb2",
        "application/x-mobipocket-ebook" to "mobi",
        "application/x-mobi" to "mobi",
        "application/vnd.amazon.ebook" to "mobi",
        "application/rtf" to "rtf",
        "text/rtf" to "rtf",
        "text/html" to "html",
        "application/xhtml+xml" to "xhtml",
        "text/markdown" to "md",
        "text/csv" to "csv"
    )
    private val textKinds = setOf("doc", "xls", "pptx", "odt", "ods", "odp", "sdocx", "rtf", "html", "htm", "xhtml", "md", "markdown", "txt", "fb2", "mobi")
    private val editableKinds = setOf("docx", "xlsx", "sdocx", "csv")

    fun kind(mime: String?, name: String?) = kindsByMime[mime]
        ?: name.orEmpty().substringAfterLast('.', "").lowercase(Locale.ROOT).let{if(it=="azw"||it=="azw3") "mobi" else it}

    @JvmStatic fun readable(mime: String?, name: String?) = kind(mime, name) in textKinds
    @JvmStatic fun editable(mime: String?, name: String?) = kind(mime, name) in editableKinds

    @JvmStatic fun text(bytes: ByteArray, mime: String?, name: String?): String =
        when (val kind = kind(mime, name)) {
            "doc", "xls" -> LegacyOfficeReader.read(bytes, kind)
            "pptx", "odt", "ods", "odp" -> UniversalReader.extractDocument(bytes, kind)
            "sdocx" -> SdocxSession.open(bytes).text()
            "rtf" -> UniversalReader.plainRtf(utf8(bytes))
            "html", "htm", "xhtml" -> Html.fromHtml(utf8(bytes), Html.FROM_HTML_MODE_COMPACT).toString()
            else -> utf8(bytes)
        }

    private fun utf8(bytes: ByteArray) = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
}
