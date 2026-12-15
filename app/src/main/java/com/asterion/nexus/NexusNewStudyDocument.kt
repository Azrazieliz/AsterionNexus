package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract

/** The system picker names one prospective local original. Its result does
 * not retain access or authorize writing by itself. Each caller must verify
 * the actual local provider, reject aliases and reopen the saved bytes. */
internal class NexusNewStudyDocument(private val mime: String) : ActivityResultContract<String, Uri?>() {
    override fun createIntent(context: Context, input: String): Intent =
        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(mime).putExtra(Intent.EXTRA_TITLE, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        return if (resultCode == Activity.RESULT_OK && intent != null && (intent.flags and grants) == grants)
            intent.data else null
    }
}
