package com.asterion.nexus

import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager

/** Intensive independent work may wait for charging and actual idle phone
 * use. Ordinary evidence, accounting and explicit owner actions don't share
 * this gate. Android stop signals and actual memory/thermal checks still
 * govern every producer. */
internal object NexusInitiativePower {
    fun permitsIntensive(interactive:Boolean?,charging:Boolean?)=interactive==false&&charging==true
    fun intensiveReady(c:Context)=permitsIntensive(
        c.getSystemService(PowerManager::class.java)?.isInteractive,
        c.getSystemService(BatteryManager::class.java)?.isCharging)
}
