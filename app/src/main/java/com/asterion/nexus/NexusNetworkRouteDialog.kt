package com.asterion.nexus

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import com.asterion.videoflow.NetworkRoute

/** The normal Downloads workspace exposes the existing authorized route
 * settings. Neither an available VPN nor a diagnostic country is access
 * authorization or a guarantee of availability. */
internal object NexusNetworkRouteDialog{
    fun show(activity:Activity){
        val padding=(16*activity.resources.displayMetrics.density).toInt()
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL;setPadding(padding,0,padding,padding)
        }
        body.addView(TextView(activity).apply{
            text="Use an authorized exit in a region where this source is available. Downloads use Android VPN by default; supported clients can use an explicit site proxy. Enable Android's always-on VPN and block connections without VPN to protect across reconnects."
        })
        val site=EditText(activity).apply{hint="Source URL or domain";isSingleLine=true}
        val mode=Spinner(activity).apply{adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,
            listOf("Android VPN for acquisitions","Android VPN for all site requests","HTTP proxy","SOCKS5 proxy"))}
        val host=EditText(activity).apply{hint="Proxy host";isSingleLine=true}
        val port=EditText(activity).apply{hint="Proxy port";inputType=android.text.InputType.TYPE_CLASS_NUMBER}
        val status=TextView(activity)
        listOf(site,mode,host,port,status).forEach{body.addView(it,LinearLayout.LayoutParams(-1,-2))}
        val load=android.widget.Button(activity).apply{text="Load source route"}
        val androidVpn=android.widget.Button(activity).apply{text="Android VPN settings"}
        val checkExit=android.widget.Button(activity).apply{text="Check saved acquisition exit"}
        body.addView(load);body.addView(androidVpn);body.addView(checkExit)
        load.setOnClickListener{
            runCatching{
                require(NetworkRoute.siteKey(site.text.toString()).isNotBlank()){"Enter a source domain"}
                NetworkRoute.configured(activity,site.text.toString())
            }.onSuccess{r->
                mode.setSelection(when(r?.mode){"vpn"->1;"http"->2;"socks5"->3;else->0})
                host.setText(r?.host.orEmpty());port.setText(r?.port?.takeIf{it>0}?.toString().orEmpty())
                status.text="Stored route loaded"
            }.onFailure{status.text=it.message?:"Stored route unavailable"}
        }
        androidVpn.setOnClickListener{
            runCatching{activity.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))}
                .onFailure{status.text="Open Android Settings > Connections > VPN"}
        }
        val dialog=AlertDialog.Builder(activity).setTitle("Source network route")
            .setView(body).setNegativeButton("Close",null).setPositiveButton("Save",null).create()
        checkExit.setOnClickListener{
            val address=site.text.toString().trim()
            if(NetworkRoute.siteKey(address).isBlank()){
                status.text="Enter a source domain first"
                return@setOnClickListener
            }
            checkExit.isEnabled=false
            status.text="Checking the saved route through the configured egress…"
            kotlin.concurrent.thread(name="nexus-acquisition-exit-check"){
                val result=runCatching{NetworkRoute.verifyVpnExit(activity.applicationContext,address)}
                activity.runOnUiThread{
                    if(dialog.isShowing&&!activity.isFinishing&&!activity.isDestroyed){
                        checkExit.isEnabled=true
                        status.text=result.getOrElse{it.message?:"Saved acquisition exit unavailable"}
                    }
                }
            }
        }
        dialog.setOnShowListener{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                runCatching{
                    val selected=listOf("direct","vpn","http","socks5")[mode.selectedItemPosition]
                    NetworkRoute.save(activity,site.text.toString(),selected,host.text.toString().trim(),
                        port.text.toString().toIntOrNull()?:0)
                }.onSuccess{status.text="Route saved. Source access has not been tested."}
                    .onFailure{status.text=it.message?:"Route could not be saved"}
            }
        }
        dialog.show()
    }
}
