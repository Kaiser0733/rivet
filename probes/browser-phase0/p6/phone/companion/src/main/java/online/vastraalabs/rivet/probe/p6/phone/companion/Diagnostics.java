package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class Diagnostics implements AutoCloseable {
    final Vault v;
    volatile boolean closed;
    volatile Process log;
    Diagnostics(Vault v) {
        this.v=v;
        Thread t=new Thread(this::read,"P6-own-diagnostics"); t.setDaemon(true);t.start();
    }
    void read() {
        try {
            // Android's log reader is unprivileged. Ask only for this process, never a device dump.
            log=new ProcessBuilder("/system/bin/logcat","--pid="+android.os.Process.myPid(),"-b","main","-b","crash",
                "-T","1","-v","brief").redirectErrorStream(true).start();
            Handler h=new Handler(Looper.getMainLooper());
            for(int i=1;i<=5;i++) h.postDelayed(()->{if(!closed&&v.get("companionLogLive")==0){
                v.inc("loggedControl");Log.i("P6Probe",v.plumbing);}},i*700L);
            InputStream in=log.getInputStream(); int n;byte[] b=new byte[4096];String tail="";
            while(!closed&&(n=in.read(b))>=0){
                byte[] exact=Arrays.copyOf(b,n);v.scan("companionLog",exact);
                String s=tail+new String(exact,StandardCharsets.ISO_8859_1);
                if(s.contains(v.plumbing)&&v.get("companionLogLive")==0)v.inc("companionLogLive");
                tail=s.substring(Math.max(0,s.length()-64));
                Arrays.fill(exact,(byte)0);
            }
            if(!closed)v.inc("diagLost");
        }catch(Exception e){if(!closed)v.inc("diagLost");}
    }
    public void close(){closed=true;Process p=log;if(p!=null)p.destroy();}
}
