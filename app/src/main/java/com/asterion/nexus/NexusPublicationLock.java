package com.asterion.nexus;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.HashMap;
import java.util.Map;

/** One reentrant JVM + OS lock for intake, publication obligations and release.
 * The OS releases it on process death; no stale PID or expiring lease admits
 * two writers. Reentrancy lets the registry enforce the rule for every caller.
 */
public final class NexusPublicationLock {
    private NexusPublicationLock() {}
    public interface Action<T> { T run() throws IOException; }
    private static final Map<String,Object> monitors=new HashMap<>();
    private static final ThreadLocal<Map<String,Integer>> held=
            ThreadLocal.withInitial(HashMap::new);

    public static <T> T withLock(File appFiles,Action<T> action)throws IOException {
        String path=new File(appFiles,"nexus-artwork-ingress.lock").getCanonicalPath();
        final Object monitor;
        synchronized(monitors){monitor=monitors.computeIfAbsent(path,key->new Object());}
        synchronized(monitor){
            Map<String,Integer> depth=held.get();
            if(depth.containsKey(path))return action.run();
            try(RandomAccessFile file=new RandomAccessFile(path,"rw");
                FileLock ignored=file.getChannel().lock()){
                depth.put(path,1);
                try{return action.run();}
                finally{depth.remove(path);if(depth.isEmpty())held.remove();}
            }
        }
    }
}
