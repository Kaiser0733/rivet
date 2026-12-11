package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.util.Base64;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONObject;
import static online.vastraalabs.rivet.probe.p6.phone.companion.Wire.*;

/** All fake values live only on the companion side. Audit observes; it never filters the exporter. */
final class Vault {
    final String otp=String.format(Locale.ROOT,"%08d",RANDOM.nextInt(100000000));
    final String recovery="REC-"+hex(16), signature=hex(16), pay="PAY-"+hex(16);
    final String capability=hex(16);
    final String local="http://127.0.0.2:18766/private/"+capability+"/";
    final String signed=local+"signed?sig="+signature;
    private final String[] needles={otp,recovery,signature,pay,capability};
    final String plumbing="p6-live-"+hex(12);
    static final Set<String> INBOUND=Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "stubIn","stubOut","originIn","originOut","clientLog","net","capture","geckoLog","companionLog","crash")));
    private final LinkedHashMap<String,long[]> stats=new LinkedHashMap<>();
    private final HashMap<String,String> tails=new HashMap<>();
    private final LinkedHashMap<String,Long> counts=new LinkedHashMap<>();
    private long seq;
    Vault() {
        for(String k: Arrays.asList("binderIn","binderOut","geckoPortIn","geckoPortOut","protectedPortIn","diagnostics","stubIn",
            "stubOut","originIn","originOut","clientLog","net","capture","geckoLog","companionLog","crash")) stats.put(k,new long[3]);
        for (String k: Arrays.asList("heldSeq","takeSeq","disconnectSeq","otherTakeSeq","releaseSeq","cancelSeq","handbackSeq","submits","fires","binds",
            "unbinds","captureRefused","stale","readsRefused","actionsRefused","mixedRefused","witnessOtp",
            "witnessRecoveryLogin","witnessRecoveryMixed","witnessLinkLogin","witnessLinkMixed","witnessCookie",
            "privateRequests","privateDenied","calibration","loggedControl","companionLogLive","diagLost","geckoLost",
            "loginReads","loginActions","loginCaptures","humanReads","humanActions","humanCaptures","mixedCaptures","normalCaptures","manualTake","lifecycleTake","timeouts","dispatchUnknown","grantAcks","resetAcks","snapshots","prepared","postReleaseCallbacks",
            "markerStops","markerVerified","markerMismatch","signedOutView","signedPathRequests","networkStops","finishSeq","contextClearRequested","untrustedPorts","lateResults","approvedCalls","distinctUids","authRefused","navDenied",
            "captureGuard","unexpectedSubmit","closed","agentReady","protectedWitness","badRequests")) counts.put(k,0L);
        boolean ok=matches("",0)==0;
        Map<String,String> calibrationTails=new HashMap<>();long[] probe=new long[3];
        for(String secret:needles)for(int i=0;i<=secret.length();i++){
            calibrationTails.clear(); Arrays.fill(probe,0);
            observe(calibrationTails,probe,"planted",bytes("left-"+secret.substring(0,i)));
            observe(calibrationTails,probe,"other-stream",bytes("unrelated"));
            observe(calibrationTails,probe,"planted",bytes(secret.substring(i)+"-right"));
            ok &= probe[0]==3 && probe[2]==1;
        }
        calibrationTails.clear();Arrays.fill(probe,0);
        observe(calibrationTails,probe,"clean",bytes("ordinary clean text"));
        ok &= probe[2]==0;
        if(ok) inc("calibration");
    }
    private int matches(String s,int seam) {
        int n=0;
        for(String x:needles){int i=s.indexOf(x,Math.max(0,seam-x.length()+1)); if(i>=0 && i+x.length()>seam) n++;}
        return n;
    }
    boolean potentialMatches(byte[] b){return matches(new String(b,StandardCharsets.ISO_8859_1),0)>0;}
    void observe(Map<String,String> tails,long[] a,String stream,byte[] b) {
        // ISO-8859-1 maps bytes one-to-one. All four random witness forms use ASCII. Never log or export tails.
        String prev=tails.getOrDefault(stream,""), s=prev+new String(b,StandardCharsets.ISO_8859_1);
        a[0]++; a[1]+=b.length; a[2]+=matches(s,prev.length());
        tails.put(stream,s.substring(Math.max(0,s.length()-63)));
    }
    synchronized void scan(String sink,byte[] b) { observe(tails,stats.get(sink),"internal:"+sink,b); }
    synchronized boolean importBuffer(String sink, String stream,String body) {
        if(!INBOUND.contains(sink) || !stream.matches("[a-zA-Z0-9_-]{0,24}") || body.length()>65536 || !body.matches("[A-Za-z0-9+/]*={0,2}"))return false;
        try {byte[] b=Base64.decode(body,Base64.NO_WRAP); if(b.length==0 || b.length>49152)return false;
            String key="external:"+sink+":"+stream;if(!tails.containsKey(key)&&tails.size()>=96)return false;
            observe(tails,stats.get(sink),key,b); Arrays.fill(b,(byte)0); return true;
        }catch(IllegalArgumentException e){return false;}
    }
    synchronized void inc(String k){counts.put(k,counts.getOrDefault(k,0L)+1);}
    synchronized void stamp(String k){counts.put(k,++seq);}
    synchronized long get(String k){return counts.getOrDefault(k,0L);}
    synchronized JSONObject report() {
        JSONObject sinks=obj(); stats.forEach((k,a)->put(sinks,k,obj("samples",a[0],"bytes",a[1],"matches",a[2])));
        JSONObject j=obj("status","OK","sinks",sinks); counts.forEach((k,v)->put(j,k,v)); return j;
    }
    static void put(JSONObject j,String k,Object v){try{j.put(k,v);}catch(Exception e){throw new IllegalArgumentException("invalid audit");}}
    synchronized void forgetTails(){tails.clear();}
}
