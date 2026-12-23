package com.asterion.videoflow

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadRequirement
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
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
        return if(site.isBlank())null else configuredSnapshot(context,site).route
    }
    private data class RouteSnapshot(val route:Route,val generation:String?)
    private fun configuredSnapshot(context:Context,site:String):RouteSnapshot{
        // Atomic route files, not process-cached preferences, are the
        // authority once a route has been saved by the owner.
        val file=routeFile(context,site)
        try{
            java.nio.file.Files.newInputStream(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS).use{input->
                val bytes=ByteArray(16_385)
                var count=0
                while(count<bytes.size){
                    val amount=input.read(bytes,count,bytes.size-count)
                    if(amount<0)break
                    check(amount!=0)
                    count+=amount
                }
                check(count in 1 until bytes.size)
                val obj=org.json.JSONObject(String(bytes,0,count,Charsets.UTF_8))
                val generation=obj.optString("generation","").ifBlank{null}
                check(!obj.has("generation")||generation!=null&&java.util.UUID.fromString(generation).toString()==generation)
                return RouteSnapshot(validatedRoute(obj.getString("mode"),obj.optString("host",""),obj.optInt("port",0)),
                    generation)
            }
        }catch(failure:java.nio.file.NoSuchFileException){
            if(file.parentFile?.isDirectory!=true)
                throw IllegalStateException("Stored network route is invalid; repair the site route",failure)
        }catch(failure:Exception){
            // An unreadable or damaged current route cannot return to direct
            // browsing, or borrow a different application's VPN/proxy.
            throw IllegalStateException("Stored network route is invalid; repair the site route",failure)
        }
        val pref=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        return RouteSnapshot(validatedRoute(pref.getString(site+":mode","direct")?:"direct",
            pref.getString(site+":host","").orEmpty(),pref.getInt(site+":port",0)),null)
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
                    put("generation",java.util.UUID.randomUUID().toString())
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
        return validatedRoute(saved.mode,saved.host,saved.port)
    }
    private fun publisherExit(context:Context,url:String,requested:Route?):VerifiedExit {
        val choice=acquisitionSelection(context,url,url)
        val saved=choice.snapshot.route
        diagnosticRoute(saved,requested)
        val binding=bindSelected(context,url,url,choice)
        val exit=probeCountry(binding,android.os.SystemClock.elapsedRealtime())
        binding.checkCurrent()
        check(configured(context,url)==saved){"Saved route changed. Check again."}
        return exit
    }

    /** Direct restores the Download engine's ordinary Android route. An
     * explicit publisher or selected CDN override never falls back to it. */
    private data class AcquisitionSelection(val site:String,val snapshot:RouteSnapshot)
    private fun acquisitionSelection(context:Context,publisher:String,selected:String):AcquisitionSelection{
        val owner=siteKey(publisher)
        val target=siteKey(selected)
        require(owner.isNotBlank()&&target.isNotBlank()){"Invalid acquisition source"}
        return try{
            val targetConfig=configuredSnapshot(context,target)
            val chosen=siteKey(selectedRouteSite(publisher,selected,targetConfig.route.mode))
            AcquisitionSelection(chosen,if(chosen==target)targetConfig else configuredSnapshot(context,owner))
        }catch(e:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,e)}
    }
    private fun requestedAcquisitionRoute(context:Context,publisher:String,selected:String):Route =
        acquisitionSelection(context,publisher,selected).snapshot.route

    fun acquisitionRoute(context:Context,publisher:String,selected:String=publisher):Route{
        val requested=requestedAcquisitionRoute(context,publisher,selected)
        if(requested.mode in setOf("direct","vpn"))routeNetwork(context,requested)
        return requested
    }
    private fun routeNetwork(context:Context,route:Route):Network{
        require(route.mode=="direct"||route.mode=="vpn")
        val requirement=if(route.mode=="vpn")NexusDownloadRequirement.VPN else NexusDownloadRequirement.ROUTE
        val cm=context.getSystemService(ConnectivityManager::class.java)
            ?:throw NexusDownloadBlocked(requirement)
        val network=cm.activeNetwork?:throw NexusDownloadBlocked(requirement)
        val capabilities=cm.getNetworkCapabilities(network)?:throw NexusDownloadBlocked(requirement)
        if(route.mode=="vpn"&&!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
            throw NexusDownloadBlocked(requirement)
        return network
    }
    fun activeVpnNetwork(context:Context):Network=routeNetwork(context,Route("vpn"))

    internal fun requireSystemTransport(route:Route){
        // Some engines can only bind Android's network. Never start them
        // on the ordinary network while an explicit site proxy is selected.
        if(route.mode !in setOf("direct","vpn"))
            throw NexusDownloadBlocked(NexusDownloadRequirement.VPN_ONLY_TRANSPORT)
    }
    fun acquisitionSystemNetwork(context:Context,publisher:String,selected:String=publisher):Network =
        bindSystemAcquisition(context,publisher,selected).systemNetwork()

    internal fun bindSystemAcquisition(context:Context,publisher:String,selected:String):AcquisitionBinding{
        val app=context.applicationContext
        val choice=acquisitionSelection(app,publisher,selected)
        requireSystemTransport(choice.snapshot.route)
        return bindSelected(app,publisher,selected,choice)
    }
    /** A multi-request original transfer owns one concrete route. Redirects,
     * ranges and fragments must not select a newly available ordinary network.
     * A configuration/VPN transition stops the attempt; existing verified
     * staging receipts remain available for the next authorized attempt. */
    class AcquisitionBinding internal constructor(private val context:Context,
            private val publisher:String,private val selected:String,
            private val route:Route,private val network:Network?,
            private val exactConfiguration:(()->Boolean)?=null){
        fun checkCurrent(){
            if(exactConfiguration?.invoke()==false||requestedAcquisitionRoute(context,publisher,selected)!=route)
                throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
            if(network!=null){
                val now=try{routeNetwork(context,route)}catch(lost:NexusDownloadBlocked){
                    throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED,lost)
                }
                if(now!=network)throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
            }
        }
        fun requireSameRoute(address:String){
            checkCurrent()
            if(requestedAcquisitionRoute(context,publisher,address)!=route)
                throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
        }
        fun systemNetwork():Network{
            requireSystemTransport(route)
            checkCurrent()
            return checkNotNull(network)
        }
        fun open(address:String):HttpURLConnection{
            checkCurrent()
            return openOnAcquisitionRoute(context,route,URL(address),network)
        }
        private val anonymous by lazy{PublicVideoConnection.onNetwork(checkNotNull(network))}
        internal fun openAnonymous(address:String):HttpURLConnection{
            checkCurrent()
            require(network!=null&&PublicVideoConnection.samePublicOrigin(selected,address)){
                "Anonymous video redirect outside the selected HTTPS origin"}
            return PublicVideoConnection(anonymous,URL(address))
        }
        fun extractorProxy():String?{
            checkCurrent()
            return if(network!=null)null else
                (if(route.mode=="socks5")"socks5h" else "http")+"://"+route.host+":"+route.port
        }
    }
    fun bindAcquisition(context:Context,publisher:String,selected:String=publisher):AcquisitionBinding{
        val app=context.applicationContext
        return bindSelected(app,publisher,selected,acquisitionSelection(app,publisher,selected))
    }
    private fun bindSelected(app:Context,publisher:String,selected:String,choice:AcquisitionSelection):AcquisitionBinding{
        val route=choice.snapshot.route
        val network=if(route.mode in setOf("direct","vpn"))routeNetwork(app,route)else null
        return AcquisitionBinding(app,publisher,selected,route,network){
            acquisitionSelection(app,publisher,selected)==choice
        }.also{it.checkCurrent()}
    }
    /** The public direct lane must not join work prepared on another VPN
     * or proxy generation, or silently resume through a changed exit. */
    internal fun bindSharedPublic(context:Context,address:String):Pair<String,AcquisitionBinding>{
        val app=context.applicationContext
        val site=siteKey(address)
        require(site.isNotBlank())
        val configured=try{configuredSnapshot(app,site)}
            catch(problem:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,problem)}
        val desired=configured.route
        if(desired.mode !in setOf("direct","vpn"))throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
        val route=desired
        val network=routeNetwork(app,route)
        val boot=android.provider.Settings.Global.getInt(app.contentResolver,"boot_count",-1)
        if(boot<0)throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE)
        val witness=DirectRangeJournal.digest(listOf("shared-egress/1",site,desired.mode,desired.host,
            desired.port,configured.generation.orEmpty(),boot,network.networkHandle).joinToString("\n"))
        return witness to AcquisitionBinding(app,address,address,route,network){configuredSnapshot(app,site)==configured}
            .also{it.checkCurrent()}
    }
    fun acquisitionConnection(context:Context,publisher:String,selected:String):HttpURLConnection =
        bindAcquisition(context,publisher,selected).open(selected)

    /** Authenticated metadata is not file acquisition. The existing
     * browsing mode uses the admitted Android network (including its OS
     * proxy and VPN); an explicit app VPN or proxy is never optional.
     * Keep a single route, network and exact HTTPS origin for this attempt. */
    class MetadataBinding internal constructor(private val context:Context,private val origin:URI,
            private val configured:Route,private val generation:String?,private val network:Network){
        fun checkCurrent(){
            val current=metadataConfiguration(context,origin)
            val manager=networkManager(context)
            val capabilities=manager.getNetworkCapabilities(network)
            if(current.route!=configured||current.generation!=generation||
                manager.activeNetwork!=network||capabilities==null)
                throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE_CHANGED)
            if(configured.mode=="vpn"&&!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                throw NexusDownloadBlocked(NexusDownloadRequirement.VPN)
        }
        fun open(target:URI):HttpURLConnection{
            require(exactMetadataOrigin(origin,target)){"Account request is outside the authorized HTTPS origin"}
            checkCurrent()
            return when(configured.mode){
                "direct"->network.openConnection(target.toURL()) as HttpURLConnection
                "vpn"->network.openConnection(target.toURL(),Proxy.NO_PROXY) as HttpURLConnection
                else->network.openConnection(target.toURL(),proxyFor(configured)) as HttpURLConnection
            }
        }
    }
    internal fun exactMetadataOrigin(origin:URI,target:URI):Boolean =
        target.scheme.equals("https",true)&&target.host!=null&&target.host.equals(origin.host,true)&&
            target.rawUserInfo==null&&target.rawFragment==null&&(target.port==-1||target.port==443)

    private fun networkManager(context:Context):ConnectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
            ?:throw NoRouteToHostException("Android network unavailable")

    private fun metadataConfiguration(context:Context,origin:URI):RouteSnapshot=try{
        configuredSnapshot(context,siteKey(origin.toString()))
    }catch(failure:Exception){throw NexusDownloadBlocked(NexusDownloadRequirement.ROUTE,failure)}

    fun bindMetadata(context:Context,origin:URI):MetadataBinding{
        require(exactMetadataOrigin(origin,origin))
        val app=context.applicationContext
        val chosen=metadataConfiguration(app,origin)
        val network=networkManager(app).activeNetwork?:throw NoRouteToHostException("Android network unavailable")
        return MetadataBinding(app,origin,chosen.route,chosen.generation,network).also{it.checkCurrent()}
    }

    private fun proxyFor(route:Route):Proxy{
        require(route.mode=="http"||route.mode=="socks5")
        return Proxy(if(route.mode=="http")Proxy.Type.HTTP else Proxy.Type.SOCKS,
            InetSocketAddress.createUnresolved(route.host,route.port))
    }

    private fun openOnAcquisitionRoute(context:Context,route:Route,target:URL,
                                      network:android.net.Network?=null):HttpURLConnection{
        require(target.protocol in setOf("https","http")){"Unsupported acquisition URL"}
        return when(route.mode){
            "direct"->(network?:routeNetwork(context,route)).openConnection(target) as HttpURLConnection
            "vpn"->(network?:routeNetwork(context,route)).openConnection(target,Proxy.NO_PROXY) as HttpURLConnection
            else->target.openConnection(proxyFor(route)) as HttpURLConnection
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
