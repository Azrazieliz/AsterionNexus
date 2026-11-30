package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.openlocal.office.core.CsvSession
import com.openlocal.office.core.DocxSession
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.SdocxSession
import com.openlocal.office.core.XlsxSession
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executor

/** Native office editing uses the original Rounder sessions and saves an independent copy. */
internal object NexusOfficeEditor {
    private data class Position(val sheet: Int, val row: Int, val column: Int)

    private class Document(val bytes: ByteArray, val kind: String) {
        private val word = if (kind == "docx") DocxSession.open(bytes) else null
        private val sheet = if (kind == "xlsx") XlsxSession.open(bytes) else null
        private val table = if (kind == "csv") CsvSession.parse(bytes) else null
        private val note = if (kind == "sdocx") SdocxSession.open(bytes) else null

        val sheetNames = sheet?.let { workbook -> (0 until workbook.sheetCount()).map(workbook::sheetName) }.orEmpty()
        val paragraphCount get() = word?.paragraphCount() ?: 0
        val canEdit get() = when {
            note != null -> note.editable()
            sheet != null -> sheetNames.isNotEmpty()
            word != null -> paragraphCount > 0
            else -> true
        }
        fun checkAddress(point: Position) {
            if (table != null) require(point.row <= table.rowCount() && point.column <= 1023) {
                "Choose an existing CSV row or the next row, through column AMJ."
            }
        }

        fun value(point: Position): String = when (kind) {
            "docx" -> requireNotNull(word).paragraphText(point.row)
            "xlsx" -> requireNotNull(sheet).getEditValue(point.sheet, point.row, point.column)
            "csv" -> requireNotNull(table).get(point.row, point.column)
            else -> requireNotNull(note).text()
        }

        fun edit(point: Position, value: String): ByteArray =
            when (kind) {
                "docx" -> DocxSession.open(bytes).apply { replaceParagraphText(point.row, value) }.serialize()
                "xlsx" -> XlsxSession.open(bytes).apply { setCell(point.sheet, point.row, point.column, value) }.serialize()
                "csv" -> CsvSession.parse(bytes).apply { set(point.row, point.column, value) }.serialize()
                else -> SdocxSession.open(bytes).apply { setText(value) }.serialize()
            }.also { result ->
                check(result.isNotEmpty() && Document(result, kind).value(point) == value) { "Edited copy failed to reopen" }
            }
    }

    private val address = Regex("([A-Z]{1,3})([1-9][0-9]{0,6})")

    @JvmStatic fun show(activity: Activity, original: Uri, mime: String?, name: String, executor: Executor, read: Callable<ByteArray>) {
        val kind = NexusOfficeDocuments.kind(mime, name)
        if (!NexusOfficeDocuments.editable(mime, name)) return
        val loading = AlertDialog.Builder(activity).setMessage("Opening original").setPositiveButton("Cancel", null).show()
        executor.execute {
            val result = runCatching { Document(read.call(), kind) }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed || !loading.isShowing) return@runOnUiThread
                loading.dismiss()
                result.onSuccess { document ->
                    if (document.canEdit) form(activity, original, name, document, executor)
                    else message(activity, "This original can be read but cannot be edited here.")
                }.onFailure { message(activity, "The original could not be opened for editing.") }
            }
        }
    }

    private fun form(activity: Activity, original: Uri, name: String, document: Document, executor: Executor) {
        val sheetNames = document.sheetNames
        val isParagraph = document.kind == "docx"
        val isNote = document.kind == "sdocx"
        val sheetChoice = Spinner(activity)
        val target = EditText(activity).apply {
            hint = if (isParagraph) "Paragraph number" else "Cell address"
            setSingleLine(true)
            setText(if (isParagraph) "1" else "A1")
            if (isParagraph) inputType = InputType.TYPE_CLASS_NUMBER
        }
        val text = EditText(activity).apply {
            hint = "New value"
            minLines = 3
            maxLines = 10
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        }
        val status = TextView(activity)
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val margin = (20 * resources.displayMetrics.density).toInt()
            setPadding(margin, 0, margin, margin)
            if (sheetNames.size > 1) {
                sheetChoice.adapter = ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, sheetNames)
                addView(sheetChoice)
            }
            if (!isNote) addView(target)
            addView(text)
            addView(status)
        }
        fun selection(): Position {
            if (isNote) return Position(0, 0, 0)
            if (isParagraph) {
                val paragraph = target.text.toString().toIntOrNull() ?: 0
                require(paragraph in 1..document.paragraphCount) { "Enter a paragraph from 1 to " + document.paragraphCount }
                return Position(0, paragraph - 1, 0)
            }
            val match = address.matchEntire(target.text.toString().trim().uppercase(Locale.ROOT))
                ?: throw IllegalArgumentException("Enter a cell address such as B12")
            val column = match.groupValues[1].fold(0) { total, letter -> total * 26 + (letter - 'A' + 1) }
            val row = match.groupValues[2].toInt()
            require(column in 1..16384 && row in 1..1048576) { "Cell lies outside the worksheet" }
            return Position(sheetChoice.selectedItemPosition.coerceAtLeast(0), row - 1, column - 1)
                .also(document::checkAddress)
        }

        val builder = AlertDialog.Builder(activity).setTitle(name)
            .setView(ScrollView(activity).apply { addView(body) })
            .setNegativeButton("Cancel", null).setPositiveButton("Save a copy", null)
        if (!isNote) builder.setNeutralButton("Load value", null)
        val dialog = builder.create()
        dialog.setOnShowListener {
            val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            val load = dialog.getButton(AlertDialog.BUTTON_NEUTRAL)
            var selected: Position? = null
            fun preview() {
                runCatching { selection() }.onSuccess {
                    selected = it
                    text.setText(document.value(it))
                    status.text = ""
                }.onFailure { status.text = it.message.orEmpty(); selected = null }
            }
            load?.setOnClickListener { preview() }
            preview()
            save.setOnClickListener {
                val point = selected
                if (point == null || runCatching { selection() }.getOrNull() != point) {
                    status.text = "Load the selected value before editing."
                    return@setOnClickListener
                }
                val value = text.text.toString()
                if (value == document.value(point)) {
                    status.text = "The value is unchanged."
                    return@setOnClickListener
                }
                if (value.length > 32767) {
                    status.text = "The edited value exceeds 32,767 characters."
                    return@setOnClickListener
                }
                save.isEnabled = false
                load?.isEnabled = false
                dialog.setCancelable(false)
                status.text = "Saving and reopening the copy"
                executor.execute {
                    val result = runCatching {
                        val bytes = document.edit(point, value)
                        val fileName = name.substringBeforeLast('.') + " (edited)." + document.kind
                        val registry = NexusRegistry(activity.applicationContext)
                        val mime = FgTeraboxClient.mime(fileName)
                        val item = ByteArrayInputStream(bytes).use {
                            registry.ingestForPublication(it, fileName, mime, "office-edit", "reader", original.toString(), bytes.size.toLong(), null)
                        }
                        check(registry.verifyOriginal(item)) { "Edited file integrity could not be verified" }
                        NexusCloudPublication.enqueueIfConnected(activity.applicationContext,item)
                        item
                    }
                    activity.runOnUiThread {
                        if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) return@runOnUiThread
                        result.onSuccess { item ->
                            dialog.dismiss()
                            NexusFileOpen.open(activity, NexusLibraryProvider.uriFor(activity, item.sha256), item.mime, item.displayName)
                        }.onFailure {
                            save.isEnabled = true
                            load?.isEnabled = true
                            dialog.setCancelable(true)
                            status.text = "The edited copy could not be verified."
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun message(activity: Activity, text: String) {
        AlertDialog.Builder(activity).setMessage(text).setPositiveButton("Close", null).show()
    }
}
