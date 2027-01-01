package com.openlocal.office.core;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/** Download-only exact Android VPN lease. Public Android APIs cannot attest
 * which other application owns the VPN. Full dual-stack route coverage is
 * observable; Control ownership requires separate authenticated peer evidence.
 * Gallery and ordinary cloud clients remain unaffected outside this scope. */
public final class FgDownloadNetwork {
    private FgDownloadNetwork() {}
    private static final ThreadLocal<Lease> CURRENT=new ThreadLocal<>();
    /** The application installs the authenticated Control receipt authority in
     * every acquisition process. Absence of the authority is fail-closed. */
    public interface ControlAuthority {
        String currentEpoch(Context context,Network expected);
    }
    private static volatile ControlAuthority authority;
    public static void installControlAuthority(ControlAuthority verifier){
        authority=java.util.Objects.requireNonNull(verifier);
    }
    private static String controlEpoch(Context context,Network expected){
        ControlAuthority verifier=authority;
        if(verifier==null)return null;
        try{
            String epoch=verifier.currentEpoch(context,expected);
            return epoch==null||epoch.isEmpty()?null:epoch;
        }catch(RuntimeException failure){return null;}
    }
    private static final java.util.concurrent.ScheduledExecutorService WATCH=
        java.util.concurrent.Executors.newScheduledThreadPool(2,r->{
            Thread t=new Thread(r,"nexus-download-route-guard");t.setDaemon(true);return t;
        });

    private static InterruptedIOException unavailable(){
        return new InterruptedIOException("Download requires the current authenticated Control full-tunnel route; retained work can continue when it returns.");
    }
    private static ConnectivityManager manager(Context context)throws IOException{
        ConnectivityManager cm=context.getApplicationContext().getSystemService(ConnectivityManager.class);
        if(cm==null)throw unavailable();
        return cm;
    }
    private static final class Prefix {
        Prefix zero,one;
        boolean terminal;
        void add(byte[] address,int length,int at){
            if(terminal)return;
            if(at==length){terminal=true;zero=null;one=null;return;}
            boolean bit=(address[at/8]&(1<<(7-at%8)))!=0;
            Prefix child=bit?one:zero;
            if(child==null){child=new Prefix();if(bit)one=child;else zero=child;}
            child.add(address,length,at+1);
        }
        boolean covered(){return terminal||(zero!=null&&one!=null&&zero.covered()&&one.covered());}
    }
    /** Explicit exclusions are incompatible with full-tunnel acquisition.
     * Complementary routes (for example 0/1 + 128/1) are valid coverage.
     * Both address families must be concealed; do not infer IPv6 safety
     * from an IPv4 exit or a site-specific proxy. */
    static boolean fullTunnelRoutes(List<RouteInfo> routes){
        List<byte[]> addresses=new ArrayList<>();
        List<Integer> lengths=new ArrayList<>();
        for(RouteInfo route:routes){
            // RTN_UNREACHABLE terminates routing safely (for example
            // an intentionally disabled IPv6 family). RTN_THROW permits
            // fallback to another route table and must never be accepted.
            if(Build.VERSION.SDK_INT>=33&&route.getType()!=RouteInfo.RTN_UNICAST
                &&route.getType()!=RouteInfo.RTN_UNREACHABLE)return false;
            IpPrefix prefix=route.getDestination();
            if(prefix==null)return false;
            addresses.add(prefix.getAddress().getAddress());
            lengths.add(prefix.getPrefixLength());
        }
        return fullTunnelPrefixes(addresses,lengths);
    }
    static boolean fullTunnelPrefixes(List<byte[]> addresses,List<Integer> lengths){
        if(addresses.size()!=lengths.size())return false;
        Prefix ipv4=new Prefix(),ipv6=new Prefix();
        for(int i=0;i<addresses.size();i++){
            byte[] address=addresses.get(i);
            int length=lengths.get(i);
            if(length<0||length>address.length*8)return false;
            if(address.length==4)ipv4.add(address,length,0);
            else if(address.length==16)ipv6.add(address,length,0);
            else return false;
        }
        return ipv4.covered()&&ipv6.covered();
    }
    private static boolean admitted(ConnectivityManager cm,Network network){
        if(network==null||!network.equals(cm.getActiveNetwork()))return false;
        NetworkCapabilities caps=cm.getNetworkCapabilities(network);
        LinkProperties properties=cm.getLinkProperties(network);
        return vpnCapabilities(caps)&&properties!=null&&!properties.getDnsServers().isEmpty()&&fullTunnelRoutes(properties.getRoutes());
    }
    private static boolean vpnCapabilities(NetworkCapabilities caps){
        return caps!=null&&caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            &&!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            &&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
    /** Transport observation is deliberately separate from authorization:
     * it is used only while validating an authenticated peer receipt. */
    public static Network observedFullTunnel(Context context)throws IOException{
        ConnectivityManager cm=manager(context);
        Network network=cm.getActiveNetwork();
        if(!admitted(cm,network))throw unavailable();
        return network;
    }
    public static Network requiredNetwork(Context context)throws IOException{
        Network network=observedFullTunnel(context);
        if(controlEpoch(context,network)==null)throw unavailable();
        return network;
    }
    public static void checkNetwork(Context context,Network expected)throws IOException{
        requireControlEpoch(context,expected);
    }
    /** Capture an attested activation, rather than only the OS handle. A
     * heartbeat retains this epoch; a loss or expired lease changes it. */
    public static String requireControlEpoch(Context context,Network expected)throws IOException{
        if(!admitted(manager(context),expected))throw unavailable();
        String epoch=controlEpoch(context,expected);
        if(epoch==null)throw unavailable();
        return epoch;
    }
    public static void checkControlEpoch(Context context,Network expected,String epoch)throws IOException{
        if(!epoch.equals(requireControlEpoch(context,expected)))throw unavailable();
    }

    private static final class Lease {
        final Context context;
        final ConnectivityManager cm;
        final Network network;
        final String epoch;
        java.util.concurrent.ScheduledFuture<?> watcher;
        final WeakHashMap<HttpURLConnection,Boolean> connections=new WeakHashMap<>();
        volatile boolean invalid=false;
        boolean registered=false;
        final ConnectivityManager.NetworkCallback callback=new ConnectivityManager.NetworkCallback(){
            @Override public void onLost(Network n){if(network.equals(n))invalidate();}
            @Override public void onCapabilitiesChanged(Network n,NetworkCapabilities caps){if(network.equals(n)&&!vpnCapabilities(caps))invalidate();}
            @Override public void onLinkPropertiesChanged(Network n,LinkProperties props){if(network.equals(n)&&(props.getDnsServers().isEmpty()||!fullTunnelRoutes(props.getRoutes())))invalidate();}
            @Override public void onAvailable(Network n){if(!network.equals(n))invalidate();}
        };
        Lease(Context context)throws IOException{
            this.context=context.getApplicationContext();
            cm=manager(this.context);network=requiredNetwork(this.context);epoch=requireControlEpoch(this.context,network);
            try{
                cm.registerDefaultNetworkCallback(callback);
                registered=true;
                check();
                // Peer expiry, loss, or revocation can occur without an Android
                // network callback. Abort current sockets even during a blocked
                // response; a fresh proof can resume the durable job.
                watcher=WATCH.scheduleWithFixedDelay(()->{
                    try{check();}catch(IOException ignored){}
                },1,1,java.util.concurrent.TimeUnit.SECONDS);
            }catch(RuntimeException|IOException failure){
                close();
                if(failure instanceof IOException)throw (IOException)failure;
                IOException error=unavailable();error.initCause(failure);throw error;
            }
        }
        synchronized void check()throws InterruptedIOException {
            if(invalid||!admitted(cm,network)||!epoch.equals(controlEpoch(context,network))){
                invalidate();throw unavailable();
            }
        }
        void invalidate(){
            List<HttpURLConnection> detached;
            synchronized(this){
                if(invalid)return;
                invalid=true;
                detached=new ArrayList<>(connections.keySet());connections.clear();
            }
            for(HttpURLConnection connection:detached){if(connection!=null)try{connection.disconnect();}catch(RuntimeException ignored){}}
        }
        HttpURLConnection open(URL url)throws IOException{
            check();
            HttpURLConnection connection=(HttpURLConnection)network.openConnection(url);
            synchronized(this){
                if(invalid||!admitted(cm,network)||!epoch.equals(controlEpoch(context,network))){
                    connection.disconnect();invalidate();throw unavailable();
                }
                connections.put(connection,Boolean.TRUE);
            }
            return connection;
        }
        void close(){
            invalidate();
            if(watcher!=null)watcher.cancel(false);
            if(registered){registered=false;try{cm.unregisterNetworkCallback(callback);}catch(RuntimeException ignored){}}
        }
    }

    /** Nested synchronous publication helpers retain the exact outer lease,
     * never select a newly available ordinary network or a different VPN. */
    public static final class Scope implements AutoCloseable {
        private final Lease lease;
        private final boolean owner;
        private boolean closed;
        private Scope(Lease lease,boolean owner){this.lease=lease;this.owner=owner;}
        public void checkCurrent()throws IOException{if(closed)throw unavailable();lease.check();}
        @Override public void close(){
            if(closed)return;
            closed=true;
            if(owner){
                if(CURRENT.get()==lease)CURRENT.remove();
                lease.close();
            }
        }
    }
    public static Scope begin(Context context)throws IOException{
        Lease existing=CURRENT.get();
        if(existing!=null){existing.check();return new Scope(existing,false);}
        Lease lease=new Lease(context);
        CURRENT.set(lease);
        return new Scope(lease,true);
    }
    /** Only callers inside explicit Download publication/retirement scope
     * are pinned. Generic Library reading and account maintenance retain
     * their ordinary authorized transport. */
    public static HttpURLConnection open(Context context,URL url)throws IOException{
        Lease lease=CURRENT.get();
        return lease==null?(HttpURLConnection)url.openConnection():lease.open(url);
    }
    public static void checkCurrentIfScoped()throws InterruptedIOException{
        Lease lease=CURRENT.get();
        if(lease!=null)lease.check();
    }
    /** Callback invalidation is observed between body chunks without a Binder
     * capability/route scan for every 128 KiB of a large original. */
    public static void checkLiveIfScoped()throws InterruptedIOException{
        Lease lease=CURRENT.get();
        if(lease!=null&&lease.invalid)throw unavailable();
    }
}
