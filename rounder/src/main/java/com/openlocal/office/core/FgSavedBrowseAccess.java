package com.openlocal.office.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/** Process-local observation of the exact saved account. Losing network or
 * reading retained rows does not establish that the account disconnected. */
public final class FgSavedBrowseAccess {
    public enum State { CONNECTED, DISCONNECTED }
    public static final class Observation {
        public final State state;
        public final long renewal;
        private Observation(State state,long renewal){
            this.state=state;
            this.renewal=renewal;
        }
    }
    private static final AtomicLong sequence=new AtomicLong();
    private static final Map<String,Observation> accounts=new HashMap<>();
    private static final Map<String,Long> applied=new HashMap<>();
    private static final Set<String> initialChecks=new HashSet<>();
    private static final Set<String> renewals=new HashSet<>();
    private static final CopyOnWriteArrayList<Runnable> listeners=new CopyOnWriteArrayList<>();
    private FgSavedBrowseAccess(){}
    static long beginRead(){return sequence.incrementAndGet();}
    static void root(String scope,long observed,boolean rejected){
        set(scope,observed,rejected?State.DISCONNECTED:State.CONNECTED,false);
    }
    public static void restoreExpired(String scope){
        long observation=beginRead();
        synchronized(FgSavedBrowseAccess.class){if(accounts.containsKey(scope))return;}
        root(scope,observation,true);
    }
    static void renewed(String scope){set(scope,beginRead(),State.CONNECTED,true);}
    private static void set(String scope,long number,State state,boolean renewed){
        synchronized(FgSavedBrowseAccess.class){
            if(number<=applied.getOrDefault(scope,0L))return;
            applied.put(scope,number);
            Observation old=accounts.get(scope);
            if(!renewed&&old!=null&&old.state==state)return;
            accounts.put(scope,new Observation(state,renewed?number:old==null?0L:old.renewal));
        }
        for(Runnable listener:listeners)listener.run();
    }
    public static synchronized Map<String,Observation> snapshot(){return new HashMap<>(accounts);}
    public static synchronized boolean claimInitialCheck(String scope){
        return !accounts.containsKey(scope)&&initialChecks.add(scope);
    }
    public static synchronized boolean beginRenewal(String scope){return renewals.add(scope);}
    public static synchronized void endRenewal(String scope){renewals.remove(scope);}
    public static void addListener(Runnable listener){listeners.add(listener);}
    public static void removeListener(Runnable listener){listeners.remove(listener);}
}
