package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.ailm.android.MainActivity

/** Retain the old private activity address only for interrupted/saved
 * navigation. There is one Automation interface, and E08 owns recognition. */
class NexusCoreActivity : Activity() {
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        startActivity(Intent(this,NexusPremiumHomeActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_AUTOMATION)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
    }
}
