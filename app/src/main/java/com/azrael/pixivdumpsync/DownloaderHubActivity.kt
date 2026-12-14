package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/** Retains navigation compatibility for notifications created by older builds. */
class DownloaderHubActivity:Activity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this,com.asterion.nexus.NexusPremiumHomeActivity::class.java)
            .setAction(com.asterion.nexus.NexusDownloadNotice.ACTION_OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
