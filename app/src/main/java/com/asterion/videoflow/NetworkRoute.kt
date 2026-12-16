package com.asterion.videoflow

import android.content.Context
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URL
import java.util.Locale

/** Per-provider network route. This does not fabricate exit addresses or
 * silently install, rent or activate VPN/proxy services. System VPNs are
 * already honored by ordinary Android HTTP connections.
 */
internal object NetworkRoute {
    private const val PREFS="asterion_network_routes_v1"
    data class Route(val mode:String,val host:String="",val port:Int=0)
    internal fun validatedRoute(mode:String,host:String,port:Int):Route{
        require(mode in setOf("direct","http","socks5","vpn")){"Unknown configured network route"}
        if(mode=="direct"||mode=="vpn")return Route(mode)
        require(host.matches(Regex("[A-Za-z0-9.-]{1,253}"))&&port in 1..65535){
            "Configured proxy is invalid; correct the route before connecting"
        }
        return Route(mode,host,port)
    }
    fun siteKey(site:String):String {
        val input=site.trim()
        val address=if("://" in input)input else "https://"+input
        return runCatching{
            var host=URI(address).host.orEmpty().lowercase(Locale.ROOT)
            // VideoSiteProfiles already treats www/m/fr/en variants as one
            // publisher. Network exits must follow the SAME identity or an
            // HTTP redirect to fr.pornhub.com silently loses the VPN route.
            while(listOf("www.","m.","fr.","en.").any{host.startsWith(it)}){
                val prefix=listOf("www.","m.","fr.","en.")
                    .first{host.startsWith(it)}
                host=host.removePrefix(prefix)
            }
            when(host){
                "javideo.si"->"javideo.net"
                "dsav.app"->"dsysav.com"
                else->host
            }
        }.getOrDefault("")
    }
    fun configured(context:Context?,url:String):Route? {
        if(context==null)return null
        val site=siteKey(url)
        if(site.isBlank())return null
        // Foreground, video-primary, video-secondary and GalleryFlow run in
        // separate Android processes. SharedPreferences is process-cached:
        // relying on it can silently leave a newly chosen exit route DIRECT.
        // Each configuration is also stored in one atomically replaced file.
        routeFile(context,site).takeIf{it.isFile}?.let{file->
            return try{
                require(file.length() in 1L..16_384L){"Invalid route metadata extent"}
                val obj=org.json.JSONObject(file.readText())
                validatedRoute(obj.getString("mode"),obj.optString("host",""),obj.optInt("port",0))
            }catch(failure:Exception){
                // Corrupt settings are not permission to choose another
                // route, including an unrelated Android VPN.
                throw IllegalStateException("Stored network route is invalid; repair the site route",failure)
            }
        }
        val pref=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return validatedRoute(pref.getString(site+":mode","direct")?:"direct",
            pref.getString(site+":host","").orEmpty(),pref.getInt(site+":port",0))
    }
    fun save(context:Context,url:String,mode:String,host:String,port:Int) {
        val site=siteKey(url)
        require(site.isNotBlank()){"Enter a valid site domain"}
        val route=validatedRoute(mode,host,port)
        val file=routeFile(context,site)
        // Unique writer files and atomic replacement: no interval in which
        // another acquisition process sees a missing route and falls back
        // to an old preference/default. An unsuccessful save keeps the old
        // committed configuration.
        val temporary=java.io.File.createTempFile(file.name+".",".tmp",file.parentFile)
        try{
            temporary.outputStream().use{output->
                output.write(org.json.JSONObject().apply{
                    put("mode",route.mode);put("host",route.host);put("port",route.port)
                }.toString().toByteArray(Charsets.UTF_8))
                output.fd.sync()
            }
            java.nio.file.Files.move(temporary.toPath(),file.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        }finally{temporary.delete()}
        // Keep the historical preference mirror only for legacy readers.
        // Every NetworkRoute reader prefers the atomic file above.
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
            .putString(site+":mode",route.mode)
            .putString(site+":host",route.host)
            .putInt(site+":port",route.port).apply()
    }
    private fun routeFile(context:Context,site:String):java.io.File {
        val digest=java.security.MessageDigest.getInstance("SHA-256")
            .digest(site.toByteArray(Charsets.UTF_8)).take(12)
            .joinToString(""){"%02x".format(it)}
        val directory=java.io.File(context.filesDir,"asterion-network-routes")
            .apply{mkdirs()}
        return java.io.File(directory,digest+".json")
    }
    /** Preserve the publisher's configured route for third-party players,
     * but honor an independently configured HTTP/SOCKS/VPN route of the
     * EXACT selected player/CDN. An unconfigured child defaults to direct;
     * that default must NEVER silently bypass the publisher's proxy.
     * No DNS bypass, invented exit or new proxy is ever installed.
     */
    internal fun selectedRouteSite(
        publisher:String,selected:String,selectedMode:String?
    ):String {
        val owner=siteKey(publisher)
        val source=siteKey(selected)
        return if(owner.isNotBlank() && source.isNotBlank() &&
            owner!=source && selectedMode.orEmpty() in setOf("http","socks5","vpn"))
            selected else publisher
    }
    fun javaProxyForSelected(
        context:Context?,publisher:String,selected:String
    ):Proxy? {
        val mode=configured(context,selected)?.mode
        return javaProxy(context,selectedRouteSite(publisher,selected,mode))
    }
    fun extractorProxyForSelected(
        context:Context?,publisher:String,selected:String
    ):String? {
        val mode=configured(context,selected)?.mode
        return extractorProxy(context,selectedRouteSite(publisher,selected,mode))
    }

    fun javaProxy(context:Context?,url:String):Proxy? {
        val r=configured(context,url)?:return null
        if(r.mode=="vpn"){
            requireVpn(context,url)
            return null
        }
        if(r.mode=="direct")return null
        check(r.mode in setOf("http","socks5")){"Invalid selected proxy"}
        return Proxy(if(r.mode=="http")Proxy.Type.HTTP else Proxy.Type.SOCKS,
            InetSocketAddress.createUnresolved(r.host,r.port))
    }
    fun extractorProxy(context:Context?,url:String):String? {
        val r=configured(context,url)?:return null
        if(r.mode=="vpn"){
            requireVpn(context,url)
            return null
        }
        if(r.mode=="direct")return null
        check(r.mode in setOf("http","socks5")){"Invalid selected proxy"}
        val protocol=if(r.mode=="socks5")"socks5h" else "http"
        return protocol+"://"+r.host+":"+r.port
    }
    /** A real remote VPN exit is supplied by the Android VPN connection.
     * The downloader does not spoof IP addresses or run Tor.
     */
    fun isVpnActive(context:Context?):Boolean {
        if(context==null)return false
        val cm=context.getSystemService(android.net.ConnectivityManager::class.java)
            ?:return false
        val active=cm.activeNetwork?:return false
        return cm.getNetworkCapabilities(active)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)==true
    }
    fun requireVpn(context:Context?,url:String) {
        if(configured(context,url)?.mode=="vpn")
            check(isVpnActive(context)){
                "Active Android VPN required for this site; connect a remote VPN exit"
            }
    }
    /** A diagnostic IP/country observation does not establish access to a
     * source. Source availability is determined by the authorized provider
     * response; there is no hard-coded acceptable or forbidden country. */
    private data class VerifiedExit(val ip:String,val country:String,
                                    val checkedAt:Long)

    /** Explicitly observe the same admitted egress that acquisitions use.
     * The diagnostic must not test an ordinary connection when a selected
     * VPN disconnects, nor use a different site's route for the probe host. */
    private fun probeCountry(binding:AcquisitionBinding,now:Long):VerifiedExit {
        val conn=binding.open("https://ipwho.is/")
        conn.instanceFollowRedirects=false
        conn.connectTimeout=8000
        conn.readTimeout=8000
        try {
            require(conn.responseCode==200){
                "Selected public exit country check HTTP "+conn.responseCode
            }
            val data=org.json.JSONObject(conn.inputStream.bufferedReader().use{
                val chars=CharArray(4001)
                var count=0
                while(count<chars.size){
                    val n=it.read(chars,count,chars.size-count)
                    if(n<0)break
                    if(n==0)throw java.io.IOException("Empty route diagnostic read")
                    count+=n
                }
                require(count<=4000){"Route diagnostic response exceeded limit"}
                String(chars,0,count)})
            require(data.optBoolean("success",false)){
                "Selected public exit country could not be verified"
            }
            val country=data.optString("country_code").uppercase(Locale.ROOT)
            val ip=data.optString("ip").trim()
            require(country.matches(Regex("[A-Z]{2}")) &&
                ip.length in 3..64 && ip.matches(Regex("[0-9a-fA-F:.]+"))){
                "Selected public exit returned invalid IP/country"
            }
            return VerifiedExit(ip,country,now)
        }finally{conn.disconnect()}
    }
    /** Never probe a different saved proxy for an unsaved draft. Capture
     * the admitted exit so a concurrent edit cannot redirect the diagnostic. */
    internal fun diagnosticRoute(saved:Route,requested:Route?):Route{
        check(requested==null||requested==saved){"Route changed. Save or load the source route before checking."}
        return if(acquisitionMode(saved.mode)=="vpn")Route("vpn") else validatedRoute(saved.mode,saved.host,saved.port)
    }
    private fun publisherExit(context:Context,url:String,requested:Route?):VerifiedExit {
        val saved=checkNotNull(configured(context,url)){"Enter a valid source domain"}
        val route=diagnosticRoute(saved,requested)
        val binding=bindRoute(context,url,url,route)
        val exit=probeCountry(binding,android.os.SystemClock.elapsedRealtime())
        binding.checkCurrent()
        check(configured(context,url)==saved){"Saved route changed. Check again."}
        return exit
    }

    /** Acquisition must use a real alternate egress, not the owner's
     * ordinary unconfigured connection. Historical direct selections mean
     * Android's VPN route for acquisitions; browsing settings are unchanged.
     * The owner chooses an authorized exit; we never guess a country, create
     * a relay, or interpret a public IP as permission to access content. */
    internal fun acquisitionMode(mode:String):String=if(mode=="direct")"vpn" else mode

    private fun requestedAcquisitionRoute(context:Context,publisher:String,selected:String):Route{
        require(siteKey(publisher).isNotBlank()&&siteKey(selected).isNotBlank()){"Invalid acquisition source"}
        return try{
            val chosen=selectedRouteSite(publisher,selected,configured(context,selected)?.mode)
            val requested=checkNotNull(configured(context,chosen))
            if(acquisitionMode(requested.mode)=="vpn")Route("vpn") else requested
        }catch(e:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,e)}
    }
    fun acquisitionRoute(context:Context,publisher:String,selected:String=publisher):Route{
        val requested=requestedAcquisitionRoute(context,publisher,selected)
        if(requested.mode=="vpn")activeVpnNetwork(context,NexusDownloadRequirement.ROUTE)
        return requested
    }
    fun activeVpnNetwork(context:Context):android.net.Network=activeVpnNetwork(context,NexusDownloadRequirement.VPN)
    private fun activeVpnNetwork(context:Context,requirement:NexusDownloadRequirement):android.net.Network{
        val cm=context.getSystemService(android.net.ConnectivityManager::class.java)
            ?:throw NexusDownloadBlocked(requirement)
        val network=cm.activeNetwork?:throw NexusDownloadBlocked(requirement)
        if(cm.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)!=true)
            throw NexusDownloadBlocked(requirement)
        return network
    }
    fun acquisitionVpn(context:Context,publisher:String,selected:String=publisher):android.net.Network{
        if(requestedAcquisitionRoute(context,publisher,selected).mode!="vpn")
            throw NexusDownloadBlocked(NexusDownloadRequirement.VPN)
        return activeVpnNetwork(context)
    }
    /** A multi-request original transfer owns one concrete route. Redirects,
     * ranges and fragments must not select a newly available ordinary network.
     * A configuration/VPN transition stops the attempt; existing verified
     * staging receipts remain available for the next authorized attempt. */
    class AcquisitionBinding internal constructor(private val context:Context,
            private val publisher:String,private val selected:String,
            private val route:Route,private val vpn:android.net.Network?){
        fun checkCurrent(){
            if(acquisitionRoute(context,publisher,selected)!=route||
                vpn!=null&&activeVpnNetwork(context)!=vpn)
                throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
        }
        fun open(address:String):HttpURLConnection{
            checkCurrent()
            return openOnAcquisitionRoute(context,route,URL(address),vpn)
        }
        fun extractorProxy():String?{
            checkCurrent()
            return if(route.mode=="vpn")null else
                (if(route.mode=="socks5")"socks5h" else "http")+"://"+route.host+":"+route.port
        }
    }
    fun bindAcquisition(context:Context,publisher:String,selected:String=publisher):AcquisitionBinding{
        val app=context.applicationContext
        return bindRoute(app,publisher,selected,acquisitionRoute(app,publisher,selected))
    }
    private fun bindRoute(app:Context,publisher:String,selected:String,route:Route):AcquisitionBinding{
        val network=if(route.mode=="vpn")activeVpnNetwork(app)else null
        return AcquisitionBinding(app,publisher,selected,route,network).also{it.checkCurrent()}
    }
    fun acquisitionConnection(context:Context,publisher:String,selected:String):HttpURLConnection =
        bindAcquisition(context,publisher,selected).open(selected)

    private fun openOnAcquisitionRoute(context:Context,route:Route,target:URL,
                                      network:android.net.Network?=null):HttpURLConnection{
        require(target.protocol in setOf("https","http")){"Unsupported acquisition URL"}
        check(route.mode in setOf("vpn","http","socks5")){"Ordinary connection is not an acquisition route"}
        return if(route.mode=="vpn")
            (network?:activeVpnNetwork(context)).openConnection(target,Proxy.NO_PROXY) as HttpURLConnection
        else{
            val proxy=Proxy(if(route.mode=="http")Proxy.Type.HTTP else Proxy.Type.SOCKS,
                InetSocketAddress.createUnresolved(route.host,route.port))
            target.openConnection(proxy) as HttpURLConnection
        }
    }

    /** Validate the source's configured route before execution. Native
     * subprocesses follow Android's network; Android VPN lockdown is needed
     * to prevent fallback during a process/connection transition. */
    fun requirePublisherExit(context:Context,url:String) {
        acquisitionRoute(context,url)
    }

    /** Explicit diagnostic; region information is descriptive only. */
    fun verifyVpnExit(context:Context,url:String,requested:Route?=null):String {
        val exit=publisherExit(context,url,requested)
        return "Observed public exit: "+exit.ip+" · "+exit.country+
            " · source access not tested"
    }
    /** Legacy diagnostic entry point: only inspect the admitted acquisition
     * egress. Comparing with a direct probe would intentionally expose the
     * owner's ordinary address and still would not establish availability. */
    fun compareExitIp(context:Context,url:String):String=verifyVpnExit(context,url)

    private fun probeExitIp(context:Context,route:Route):String {
        val conn=openOnAcquisitionRoute(context,route,URL("https://api.ipify.org"))
        conn.instanceFollowRedirects=false
        conn.connectTimeout=8000
        conn.readTimeout=8000
        try{
            require(conn.responseCode==200){"Route test HTTP "+conn.responseCode}
            val value=conn.inputStream.bufferedReader().use{reader->
                val chars=CharArray(129)
                var count=0
                while(count<chars.size){
                    val n=reader.read(chars,count,chars.size-count)
                    if(n<0)break
                    if(n==0)throw java.io.IOException("Empty route diagnostic read")
                    count+=n
                }
                require(count<=128){"IP diagnostic response exceeded limit"}
                String(chars,0,count).trim()
            }
            require(value.length in 3..64 &&
                value.matches(Regex("""[0-9a-fA-F:.]+"""))){
                "IP check returned an invalid response"
            }
            return value
        }finally{conn.disconnect()}
    }
    /** Test performed only when the user presses the test control. */
    fun checkExitIp(context:Context,url:String):String {
        require(siteKey(url).isNotBlank()){"Enter the site to test"}
        return probeExitIp(context,acquisitionRoute(context,url))
    }
}
