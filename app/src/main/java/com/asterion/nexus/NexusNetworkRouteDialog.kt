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
    fun show(activity:Activity,sourceSite:String?=null){
        val padding=(16*activity.resources.displayMetrics.density).toInt()
        val body=LinearLayout(activity).apply{
            orientation=LinearLayout.VERTICAL;setPadding(padding,0,padding,padding)
        }
        body.addView(TextView(activity).apply{
            text="Use an authorized exit in a region where this source is available. Downloads use Android VPN by default; supported clients can use an explicit site proxy. Enable Android's always-on VPN and block connections without VPN to protect across reconnects."
        })
        val site=EditText(activity).apply{
            hint="Source URL or domain";isSingleLine=true
            setText(NetworkRoute.siteKey(sourceSite.orEmpty()))
        }
        val mode=Spinner(activity).apply{adapter=ArrayAdapter(activity,android.R.layout.simple_spinner_dropdown_item,
            listOf("Android VPN for acquisitions","Android VPN for all site requests","HTTP proxy","SOCKS5 proxy"))}
        val host=EditText(activity).apply{hint="Proxy host";isSingleLine=true}
        val port=EditText(activity).apply{hint="Proxy port";inputType=android.text.InputType.TYPE_CLASS_NUMBER}
        val status=TextView(activity).apply {
            accessibilityLiveRegion=android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // A delayed diagnostic must not overwrite a later save or report
        // a different publisher, mode or proxy after an edit, even A → B → A.
        var revision=0L
        fun invalidateStatus(){revision++;status.text=""}
        val modes=listOf("direct","vpn","http","socks5")
        fun draft()=NetworkRoute.validatedRoute(modes[mode.selectedItemPosition],
            host.text.toString().trim(),port.text.toString().toIntOrNull()?:0)
        var displayedMode=mode.selectedItemPosition
        fun displayMode(position:Int){
            displayedMode=position
            mode.setSelection(position)
        }
        mode.onItemSelectedListener=object:android.widget.AdapterView.OnItemSelectedListener{
            override fun onItemSelected(parent:android.widget.AdapterView<*>?,view:android.view.View?,position:Int,id:Long){
                if(displayedMode!=position){
                    displayedMode=position
                    invalidateStatus()
                }
            }
            override fun onNothingSelected(parent:android.widget.AdapterView<*>?){invalidateStatus()}
        }
        val proxyWatcher=object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:android.text.Editable?){invalidateStatus()}
        }
        host.addTextChangedListener(proxyWatcher)
        port.addTextChangedListener(proxyWatcher)
        site.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){}
            override fun afterTextChanged(s:android.text.Editable?){
                invalidateStatus()
                displayMode(0);host.setText("");port.setText("")
            }
        })
        listOf(site,mode,host,port,status).forEach{body.addView(it,LinearLayout.LayoutParams(-1,-2))}
        val load=android.widget.Button(activity).apply{text="Load source route"}
        val androidVpn=android.widget.Button(activity).apply{text="Android VPN settings"}
        val checkExit=android.widget.Button(activity).apply{text="Check saved acquisition exit"}
        body.addView(load);body.addView(androidVpn);body.addView(checkExit)
        load.setOnClickListener{
            invalidateStatus()
            runCatching{
                require(NetworkRoute.siteKey(site.text.toString()).isNotBlank()){"Enter a source domain"}
                NetworkRoute.configured(activity,site.text.toString())
            }.onSuccess{r->
                displayMode(modes.indexOf(r?.mode).coerceAtLeast(0))
                host.setText(r?.host.orEmpty());port.setText(r?.port?.takeIf{it>0}?.toString().orEmpty())
                status.text="Stored route loaded"
            }.onFailure{status.text=it.message?:"Stored route unavailable"}
        }
        androidVpn.setOnClickListener{
            invalidateStatus()
            runCatching{activity.startActivity(Intent(android.provider.Settings.ACTION_VPN_SETTINGS))}
                .onFailure{status.text="Open Android Settings > Connections > VPN"}
        }
        val dialog=AlertDialog.Builder(activity).setTitle("Source network route")
            .setView(android.widget.ScrollView(activity).apply{addView(body)})
            .setNegativeButton("Close",null).setPositiveButton("Save",null).create()
        checkExit.setOnClickListener{
            val address=NetworkRoute.siteKey(site.text.toString())
            if(address.isBlank()){
                status.text="Enter a source domain first"
                return@setOnClickListener
            }
            val requested=runCatching{draft()}.getOrElse{
                status.text="Enter a valid route and save it before checking."
                return@setOnClickListener
            }
            val checkedRevision=revision
            checkExit.isEnabled=false
            status.text="Checking the saved route for $address…"
            kotlin.concurrent.thread(name="nexus-acquisition-exit-check"){
                val result=runCatching{
                    val app=activity.applicationContext
                    val message=NetworkRoute.verifyVpnExit(app,address,requested)
                    "$address · $message"
                }
                activity.runOnUiThread{
                    if(dialog.isShowing&&!activity.isFinishing&&!activity.isDestroyed){
                        checkExit.isEnabled=true
                        if(checkedRevision==revision){
                            if(runCatching{draft()}.getOrNull()==requested)
                                status.text=result.getOrElse{it.message?:"Saved acquisition exit unavailable"}
                            else invalidateStatus()
                        }
                    }
                }
            }
        }
        dialog.setOnShowListener{
            // Read only. Neither opening settings nor saving initiates a
            // network diagnostic, provider request or transfer retry.
            if(site.text.isNotBlank())load.performClick()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener{
                invalidateStatus()
                runCatching{
                    val selected=draft()
                    NetworkRoute.save(activity,site.text.toString(),selected.mode,selected.host,selected.port)
                }.onSuccess{status.text="Route saved. Source access has not been tested. Retry separately."}
                    .onFailure{status.text=it.message?:"Route could not be saved"}
            }
        }
        dialog.show()
    }
}
