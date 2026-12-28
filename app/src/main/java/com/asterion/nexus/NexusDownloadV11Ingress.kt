package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.azrael.pixivdumpsync.SearchRanking
import kotlin.concurrent.thread

/** Old entry activities may supply an exact selected locator, not enqueue
 * a separate transfer. Intent callers never gain download authority: the
 * visible Download pane reviews the selection and receiving module. */
internal object NexusDownloadV11Ingress {
    const val ACTION="com.asterion.nexus.REVIEW_DOWNLOAD_V11"
    const val URL="download_v11_url"
    const val MODULE="download_v11_module"
    @JvmStatic fun module(folder:String):String?=NexusDownloadRoutes.module(folder)?:when(folder.uppercase()){
        "KOIKATSU","3D","STUDIO","MMD","LIVE2D"->"3D Assets"
        "IMAGE","IMAGES","ART","PIXIV"->"Artworks"
        "MANGA","COMIC"->"Books"
        "MUSIC","SOUND","VOICE"->"Audio"
        else->null
    }
    @JvmStatic fun review(activity:Activity,url:String,module:String?=null){
        val address=url.trim()
        if(!address.startsWith("magnet:",true)&&!SearchRanking.validUrl(address)){
            Toast.makeText(activity,"Choose an exact public work link.",Toast.LENGTH_LONG).show();return
        }
        if(activity is NexusPremiumHomeActivity){
            activity.reviewDownloadV11(address,module)
            return
        }
        activity.startActivity(Intent(activity,NexusPremiumHomeActivity::class.java).setAction(ACTION)
            .putExtra(URL,address).putExtra(MODULE,module))
    }
    @JvmStatic fun openModule(activity:Activity,module:String){
        if(activity is NexusPremiumHomeActivity){activity.openDownloadV11(module);return}
        activity.startActivity(Intent(activity,NexusPremiumHomeActivity::class.java).setAction(ACTION).putExtra(MODULE,module))
    }
    @JvmStatic fun descriptor(activity:Activity,uri:Uri,receiving:String?=null){
        thread(name="nexus-v11-descriptor-intake"){
            val result=runCatching{NexusDownloadV11Runtime.importTorrent(activity,uri,receiving?.takeUnless{it=="Torrents"})}
            activity.runOnUiThread{
                if(activity.isDestroyed||activity.isFinishing)return@runOnUiThread
                if(result.isSuccess)openModule(activity,"Torrents")
                else Toast.makeText(activity,"The selected torrent descriptor could not be opened.",Toast.LENGTH_LONG).show()
            }
        }
    }
}
