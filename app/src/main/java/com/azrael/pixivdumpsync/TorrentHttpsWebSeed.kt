package com.azrael.pixivdumpsync

import android.content.Context
import com.asterion.nexus.NexusPhoneBudget
import com.asterion.nexus.NexusDownloadRecovery
import com.asterion.videoflow.NetworkRoute
import java.io.File
import java.io.IOException

/** Android adapter: every web seed request uses the exact current authenticated
 * Control route and the existing public-DNS, credential-free HTTPS client. */
internal object TorrentHttpsWebSeed {
    fun retrieve(c:Context,authority:BencodedTorrentManifest.WebSeedAuthority,stage:File,stop:()->Boolean):File=
        TorrentWebSeedTransfer.retrieve(authority,stage,stop,NexusPhoneBudget::spendable,{NexusDownloadRecovery.requirement(it)!=null}){url->
            val route=NetworkRoute.bindSystemAcquisition(c,url,url)
            object:TorrentWebSeedTransfer.Route{
                override fun checkCurrent()=route.checkCurrent()
                override fun open(address:String,offset:Long)=response(address,"bytes=$offset-")
                override fun openBounded(address:String,offset:Long,endInclusive:Long)=response(address,"bytes=$offset-$endInclusive")
                private fun response(address:String,range:String):TorrentWebSeedTransfer.Response{
                    val headers=mapOf("Accept-Encoding" to "identity","Accept" to "application/octet-stream,*/*;q=0.8","Range" to range)
                    val response=route.renderedResource(address,headers)
                    return object:TorrentWebSeedTransfer.Response{
                        override val code=response.code
                        override fun header(name:String)=response.header(name)
                        override fun length()=response.body?.contentLength()?:-1L
                        override fun stream()=response.body?.byteStream()?:throw IOException("Web seed body absent")
                        override fun close()=response.close()
                    }
                }
            }
        }
}
