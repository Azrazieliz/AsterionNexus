package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class NexusPublicationLockProcessTest {
    public static final class Probe {
        public static void main(String[] args)throws Exception{
            System.out.println("WAITING");System.out.flush();
            File root=new File(args[0]);
            NexusPublicationLock.withLock(root,()->{
                Files.write(new File(root,"child-acquired.txt").toPath(),"acquired".getBytes(StandardCharsets.UTF_8));
                return null;
            });
        }
    }
    @Test public void operatingSystemLockExcludesAnIndependentProcess()throws Exception{
        File root=Files.createTempDirectory("artwork-process-lock").toFile();
        String java=new File(System.getProperty("java.home"),"bin/"+(File.separatorChar=='\\'?"java.exe":"java")).getPath();
        String classes=new File(Probe.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        String production=new File(NexusPublicationLock.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        final Process[] process=new Process[1];
        try{
            NexusPublicationLock.withLock(root,()->{
                process[0]=new ProcessBuilder(java,"-cp",classes+File.pathSeparator+production,
                        Probe.class.getName(),root.getPath()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                BufferedReader lines=new BufferedReader(new InputStreamReader(process[0].getInputStream(),StandardCharsets.UTF_8));
                while(!lines.ready()&&process[0].isAlive()&&System.nanoTime()<deadline){
                    try{Thread.sleep(10);}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException(e);}
                }
                assertTrue("Child JVM did not start",lines.ready());
                assertEquals("WAITING",lines.readLine());
                try{assertFalse("Other process acquired a held lock",process[0].waitFor(200,TimeUnit.MILLISECONDS));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new IOException(e);}
                assertFalse(new File(root,"child-acquired.txt").exists());
                return null;
            });
            assertTrue(process[0].waitFor(5,TimeUnit.SECONDS));
            assertEquals(0,process[0].exitValue());
            assertEquals("acquired",new String(Files.readAllBytes(new File(root,"child-acquired.txt").toPath()),StandardCharsets.UTF_8));
        }finally{if(process[0]!=null&&process[0].isAlive())process[0].destroyForcibly();}
    }
}
