package com.asterion.videoflow

import android.content.Context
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
            return runCatching{
                val obj=org.json.JSONObject(file.readText())
                val mode=obj.getString("mode")
                require(mode in setOf("direct","http","socks5","vpn"))
                Route(mode,obj.optString("host",""),obj.optInt("port",0))
            }.getOrElse{
                // Corrupt routing metadata must NEVER silently expose traffic
                // over the user's direct French public address.
                Route("vpn","",0)
            }
        }
        val pref=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return Route(pref.getString(site+":mode","direct")?:"direct",
            pref.getString(site+":host","").orEmpty(),
            pref.getInt(site+":port",0))
    }
    fun save(context:Context,url:String,mode:String,host:String,port:Int) {
        val site=siteKey(url)
        require(site.isNotBlank()){"Enter a valid site domain"}
        require(mode in setOf("direct","http","socks5","vpn")){"Invalid route mode"}
        if(mode!="direct" && mode!="vpn"){
            require(host.matches(Regex("""[A-Za-z0-9.-]{1,253}"""))){
                "Use a valid proxy DNS name or IPv4 address"
            }
            require(port in 1..65535){"Enter a valid proxy port"}
        }
        val h=if(mode=="direct")"" else host
        val p=if(mode=="direct")0 else port
        val file=routeFile(context,site)
        val temporary=java.io.File(file.parentFile,file.name+".tmp")
        try{
            temporary.writeText(org.json.JSONObject().apply{
                put("mode",mode);put("host",h);put("port",p)
            }.toString())
            if(file.exists() && !file.delete())
                error("Cannot replace stored network route")
            check(temporary.renameTo(file)){"Could not commit network route"}
        }finally{temporary.delete()}
        context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
            .putString(site+":mode",mode)
            .putString(site+":host",h)
            .putInt(site+":port",p).apply()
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
        if(r.mode !in setOf("http","socks5") || r.port !in 1..65535 ||
            r.host.isBlank())return null
        return Proxy(if(r.mode=="http")Proxy.Type.HTTP else Proxy.Type.SOCKS,
            InetSocketAddress.createUnresolved(r.host,r.port))
    }
    fun extractorProxy(context:Context?,url:String):String? {
        val r=configured(context,url)?:return null
        if(r.mode=="vpn"){
            requireVpn(context,url)
            return null
        }
        if(r.mode !in setOf("http","socks5") || r.port !in 1..65535 ||
            r.host.isBlank())return null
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
    /** A successful VPN connection does not prove that the publisher sees
     * a non-French exit. A VPN may exclude this app (split tunnel) or route
     * through France. The public country is measured from THIS app's socket.
     */
    internal fun needsVerifiedForeignExit(url:String):Boolean =
        siteKey(url)=="pornhub.com"

    private data class VerifiedExit(val ip:String,val country:String,
                                    val checkedAt:Long)
    @Volatile private var cachedVpnExit:VerifiedExit?=null

    /**
     * Check the PUBLIC exit used by this app and the selected publisher's
     * transport. A configured per-site HTTP/SOCKS5 proxy must be checked
     * THROUGH that proxy: previously Pornhub was rejected for not using a
     * system VPN even when an actual remote publisher-specific exit existed.
     */
    private fun probeCountry(proxy:Proxy?,now:Long):VerifiedExit {
        val endpoint=URL("https://ipwho.is/")
        val conn=(if(proxy==null)endpoint.openConnection()
            else endpoint.openConnection(proxy)) as HttpURLConnection
        conn.connectTimeout=8000
        conn.readTimeout=8000
        try {
            require(conn.responseCode==200){
                "Selected public exit country check HTTP "+conn.responseCode
            }
            val data=org.json.JSONObject(conn.inputStream.bufferedReader().use{
                it.readText().take(4000)})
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
    @Synchronized private fun actualVpnExit(context:Context):VerifiedExit {
        check(isVpnActive(context)){
            "Pornhub requires a real remote exit; connect an Android VPN "+
            "or configure an authorized per-site HTTP/SOCKS5 proxy."
        }
        val now=android.os.SystemClock.elapsedRealtime()
        cachedVpnExit?.takeIf{
            now-it.checkedAt in 0 until 90_000L
        }?.let{return it}
        return probeCountry(null,now).also{cachedVpnExit=it}
    }
    private fun publisherExit(context:Context,url:String):VerifiedExit {
        val selected=configured(context,url)
        if(selected?.mode in setOf("http","socks5")){
            // Use the exact same configured route that the first-party HTML,
            // yt-dlp and native media clients use. Do not test an unrelated
            // default network path and mistakenly claim a region change.
            return probeCountry(javaProxy(context,url),
                android.os.SystemClock.elapsedRealtime())
        }
        return actualVpnExit(context)
    }
    /** A third-party country lookup is not a prerequisite for requesting the
     * selected Pornhub page. The previous mandatory ipwho.is preflight could
     * fail or misclassify a valid configured route BEFORE the publisher was
     * ever contacted. Enforce explicitly selected VPN mode here; let the
     * publisher's own response report real geo/access denial without
     * fabricating a foreign exit or bypassing website authentication.
     */
    fun requirePublisherExit(context:Context,url:String) {
        if(!needsVerifiedForeignExit(url))return
        requireVpn(context,url)
    }

    fun verifyVpnExit(context:Context,url:String):String {
        val exit=publisherExit(context,url)
        return "Publisher's actual public exit: "+exit.ip+" · "+exit.country+
            if(exit.country=="FR" && needsVerifiedForeignExit(url))
                " · French restriction remains"
            else " · verified"
    }
    /** A route configuration is not a claim of a changed public IP. Compare
     * the actual direct and configured exits with no browser cookies.
     */
    fun compareExitIp(context:Context,url:String):String {
        val site=siteKey(url)
        require(site.isNotBlank()){"Enter the publisher site to check"}
        val configured=configured(context,url)
        if(configured?.mode=="vpn"){
            requireVpn(context,url)
            return verifyVpnExit(context,url)
        }
        if(configured==null || configured.mode=="direct"){
            return "Direct / Android system VPN: "+
                checkExitIp(context,url)+
                " · no per-site proxy is configured; exit region not changed by this app"
        }
        val routed=checkExitIp(context,url)
        val direct=probeExitIp(null)
        return if(direct==routed)
            "Exit IP unchanged: $routed · selected proxy is not changing the public exit"
        else "Exit IP changed: direct $direct · selected proxy $routed"
    }
    private fun probeExitIp(proxy:Proxy?):String {
        val endpoint=URL("https://api.ipify.org")
        val conn=(if(proxy==null)endpoint.openConnection()
            else endpoint.openConnection(proxy)) as HttpURLConnection
        conn.connectTimeout=8000
        conn.readTimeout=8000
        try{
            require(conn.responseCode==200){"Route test HTTP "+conn.responseCode}
            val value=conn.inputStream.bufferedReader().use{it.readText().trim()}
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
        return probeExitIp(javaProxy(context,url))
    }
}
