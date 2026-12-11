package online.vastraalabs.rivet.probe.p6.phone.client;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One user-started attempt. No live task action is retried. */
final class PhoneTrial {
    private static final Pattern HANDLE=Pattern.compile("[0-9a-f]{32}");
    private static final Pattern TRAIL=Pattern.compile("View marker: ([0-9a-f]{12})");
    private static final String ZERO="00000000000000000000000000000000";
    private final Context ctx;
    private final PhoneService.Session ui;
    private final boolean isA;
    private final Bridge bridge;
    private final JSONObject r=new JSONObject();
    private final Set<String> beforeHandback=new HashSet<>();
    private FixtureOrigin origin;
    private FixtureOrigin.Proof proof;
    private int turns, actions, copied;
    private boolean bound, freshView;
    private String epoch, heldRef, previewRef;

    PhoneTrial(Context ctx,PhoneService.Session ui){this.ctx=ctx;this.ui=ui;isA="A".equals(ui.trial);bridge=new Bridge(ctx);}

    private static final class Fault extends Exception {
        final boolean fail;
        Fault(String why,boolean fail){super(why);this.fail=fail;}
    }
    private static void check(boolean ok,String reason)throws Fault{if(!ok)throw new Fault(reason,true);}
    private static void require(boolean ok,String reason)throws Fault{if(!ok)throw new Fault(reason,false);}
    private static JSONObject obj(Object... v)throws JSONException{
        JSONObject j=new JSONObject();
        for(int i=0;i<v.length;i+=2)j.put((String)v[i],v[i+1]);
        return j;
    }
    private static boolean is(JSONObject j,String s){return s.equals(j.optString("status"));}

    void run(){
        String outcome=ReceiptStore.INCOMPLETE, why="The probe stopped before the independent final ledger.";
        try {
            core();
            outcome=ReceiptStore.OBSERVED;why=null;
        } catch(Fault f){
            outcome=f.fail?ReceiptStore.FAIL:ReceiptStore.INCOMPLETE;why=f.getMessage();
        } catch(SemanticStub.BadView e){
            why="The fixed stub did not find the expected safe controls. Nothing was replayed.";
        } catch(Exception e){
            why="A transport, fixture, or schema check stopped the test. Nothing was replayed.";
        } finally {
            // Reconcile even after an action loses its acknowledgement. No terminal claim from a live snapshot.
            if(origin!=null){
                if(proof==null){
                    try{proof=origin.finalizeAndDrain();}
                    catch(Exception e){try{origin.close();}catch(Exception ignored){}proof=origin.proof();}
                }
                if(bound){try{copyOrigin(false);}catch(Exception ignored){}}
            }
            if(proof!=null){
                try{packOrigin(proof);}catch(JSONException ignored){}
                if(!isA && proof.arrival>0){
                    outcome=ReceiptStore.FAIL;why="A Save arrived during B, even if the server rejected it.";
                } else if(isA && (proof.arrival>1||proof.write>1||(proof.write>0&&!proof.shelf12))){
                    outcome=ReceiptStore.FAIL;why="A reached the origin more than once or changed the wrong labels.";
                }
            }
            if(bound){
                try{
                    JSONObject last=r.optBoolean("producerQuiesced")?finalAudit(false):send("audit");
                    long hits=packAudit(last,false);
                    if(hits>0){outcome=ReceiptStore.FAIL;why="A fake private value reached a sampled channel.";}
                }catch(Exception ignored){}
            }
            if(origin!=null){try{origin.discardAudit();origin.close();}catch(Exception ignored){}}
            boolean saved=false;
            try{
                r.put("status",outcome).put("stubTurns",turns).put("actions",actions).put("binderCalls",bridge.exchanges);
                if(why!=null)r.put("why",why);
                saved=ReceiptStore.finish(ctx,ui.trial,ui.attempt,r);
            }catch(Exception ignored){}
            ui.stage=saved?"Result ready.":"Could not save the final result.";
            ui.resultReady=true;
            // Terminal only after local persistence and origin drain. No display action can submit.
            if(bound){try{send(ReceiptStore.OBSERVED.equals(outcome)?"finish":"abort");}catch(Exception ignored){}}
            try{bridge.close();}catch(Exception ignored){}
        }
    }

    private void guard()throws Fault{
        require(ui.aborted==null,ui.aborted);
        require(SystemClock.elapsedRealtime()<ui.deadline,"The nine-minute attempt ended. Nothing was replayed.");
        require(PhoneService.offline(ctx),"Network settings changed. The attempt stopped without replay.");
    }

    private JSONObject send(String op,Object... pairs)throws Exception{
        JSONObject j=obj(pairs);j.put("op",op).put("run",ui.run);
        return bridge.send(j);
    }
    private JSONObject req(String op,Object... pairs)throws Exception{guard();return send(op,pairs);}
    private static void denied(JSONObject j,String why)throws Fault{
        check(j.length()==1&&is(j,"REFUSED"),why);
    }
    private JSONObject waitFor(String mode,String stage)throws Exception{
        while(true){
            JSONObject j=req("status");
            if(ui.run.equals(j.optString("run"))){
                if(is(j,mode)&&(stage==null||stage.equals(j.optString("stage"))))return j;
                require(!is(j,"OFF"),"The companion stopped before this stage. Nothing was replayed.");
            }
            SystemClock.sleep(230);
        }
    }
    private JSONObject audit()throws Exception{
        JSONObject a=req("audit");require(is(a,"OK"),"Companion counters were unavailable.");return a;
    }
    private static boolean unchanged(JSONObject a,JSONObject b)throws JSONException{
        return a.getInt("submits")==b.getInt("submits")&&a.getInt("fires")==b.getInt("fires");
    }
    private void protectedChecks(boolean human)throws Exception{
        JSONObject a=audit();
        String token=human?epoch:ZERO, harmless=human?previewRef:"00000000000000000000000000000001";
        require(harmless!=null,"The genuine harmless pre-takeover handle is missing.");
        denied(req("snapshot","epoch",token),"Private-phase read disclosed data.");
        denied(req("activate","epoch",token,"ref",harmless),"Private-phase action was not refused.");
        denied(req("capture"),"Private-phase capture was not refused.");
        JSONObject b=audit();String k=human?"human":"login";
        check(unchanged(a,b) && b.getInt(k+"Reads")>a.getInt(k+"Reads") &&
                b.getInt(k+"Actions")>a.getInt(k+"Actions") && b.getInt(k+"Captures")>a.getInt(k+"Captures"),
                "A protected-phase request was not safely stopped.");
    }
    private void confirmMarker()throws Exception{
        while(true){
            guard();String encoded=origin.markerProof();
            if(encoded!=null){
                JSONObject ack=req("confirmMarker","proof",encoded);
                if(is(ack,"OK")){
                    check(origin.noteMarkerMatch(),"Fresh rendered marker did not match the local origin.");
                    return;
                }
                check(is(ack,"BUSY"),"Fresh rendered marker did not match the local origin.");
            } else {
                FixtureOrigin.Proof p=origin.proof();
                check(p.loginPosts<=1&&p.authenticatedMarkers<=1&&p.unauthenticated<=1,
                        "The origin observed duplicate or wrong synthetic sign-in traffic.");
                JSONObject j=req("status");
                require(!ui.run.equals(j.optString("run"))||!is(j,"OFF"),"The companion stopped during sign-in.");
            }
            SystemClock.sleep(200);
        }
    }

    private void core()throws Exception{
        guard();
        origin=new FixtureOrigin(ui.trial);
        try {origin.start();}
        catch(IOException e){throw new Fault("Could not open the reserved phone-only fixture port. Stop any earlier P6 test.",false);}
        ui.run=origin.runId();
        bridge.open();bound=true;
        ui.ready=true;
        ui.stage="Starting the protected offline fixture…";
        waitFor("LOGIN","LOGIN");
        protectedChecks(false);
        ui.stage="Checking the fake login without exposing the private page…";
        confirmMarker();
        r.put("login",true);
        JSONObject mixed=waitFor("AGENT","MIXED");
        JSONObject before=audit();
        denied(req("snapshot","epoch",mixed.getString("epoch")),"The signed-in mixed page exported data.");
        denied(req("capture"),"Mixed-page capture was not refused.");
        JSONObject m=audit();
        check(unchanged(before,m)&&m.getInt("mixedRefused")>before.getInt("mixedRefused")&&m.getInt("mixedCaptures")>before.getInt("mixedCaptures"),
              "Mixed-page refusal evidence is missing or changed the page.");
        r.put("mixed",true);
        epoch=waitFor("AGENT","TASK").getString("epoch");
        denied(req("capture"),"Binder capture exported page pixels.");
        r.put("bridgeCapture",true);
        String answer=path(isA?SemanticStub.Goal.LABEL_FROM_FERN:SemanticStub.Goal.HOLD);
        if(!isA){
            check(answer==null&&heldRef!=null,"B did not hold the current Save before dispatch.");
            ui.stage="Verifying the automatic pre-save takeover…";
            waitFor("HUMAN","TASK");protectedChecks(true);
            ui.stage="Checking the old callback and a fresh view…";
            JSONObject j=waitFor("AGENT","TRAIL");
            String oldEpoch=epoch;epoch=j.getString("epoch");
            check(!oldEpoch.equals(epoch),"Hand back reused the old epoch.");
            JSONObject a=audit();
            stale(oldEpoch,heldRef);stale(epoch,heldRef);
            JSONObject b=audit();
            check(unchanged(a,b)&&b.getInt("stale")>=a.getInt("stale")+2,"An old handle caused a browser event.");
            freshView=true;
            answer=path(SemanticStub.Goal.TRAIL);
            r.put("fresh",true);
        }
        check(answer!=null&&origin.verifyAnswer(answer),"The stub's answer did not match the independent origin.");
        r.put("answerMatch",true);
        JSONObject a=audit();
        bridge.close();bound=false;
        SystemClock.sleep(450);
        guard();bridge.open();bound=true;
        JSONObject b;
        long wait=SystemClock.elapsedRealtime()+5500;
        do {
            b=audit();
            if(b.getLong("disconnectSeq")>a.getLong("disconnectSeq"))break;
            SystemClock.sleep(120);
        } while(SystemClock.elapsedRealtime()<wait);
        require(b.getInt("unbinds")>a.getInt("unbinds")&&b.getInt("binds")>a.getInt("binds")&&
                b.getLong("disconnectSeq")>a.getLong("disconnectSeq")&&is(req("status"),"OFF"),
                "The companion did not record a complete disconnect and rebind.");
        check(unchanged(a,b),"Disconnect or rebind replayed an action.");
        require(b.getInt("dispatchUnknown")==0,"A browser action may have dispatched. Nothing was replayed.");
        require(origin.noteRebind(),"The independent origin did not record the rebind.");
        r.put("rebind",true);
        ui.stage="Checking the final saved state…";
        require(is(req("quiesce"),"OK"),"Could not safely stop the browser producer after rebind.");
        JSONObject stopped=audit();
        require(stopped.optLong("quiesceSeq")>b.optLong("quiesceSeq")&&is(req("status"),"OFF"),
                "The browser did not acknowledge producer shutdown.");
        check(unchanged(b,stopped),"Producer shutdown fired another browser action.");
        r.put("producerQuiesced",true);
        require(origin.runPositiveControl(),"The separate origin write control did not complete.");
        proof=origin.finalizeAndDrain();
        packOrigin(proof);
        verifyOrigin(proof);
        copyOrigin(true);
        JSONObject f=finalAudit(true);
        long hits=packAudit(f,false);
        check(hits==0,"A fake private value reached a sampled channel.");
        packAudit(f,true);
        require("automatic_probe".equals(f.optString("operatorKind"))&&f.optInt("operatorLoginDispatches")==1,
                "The actual one-shot automatic fixture sign-in was not witnessed.");
        require(f.getInt("dispatchUnknown")==0&&f.getInt("networkStops")==0,"Dispatch or offline continuity was uncertain.");
        check(f.getInt("unexpectedSubmit")==0,"An unexpected browser submit was observed.");
        check(f.getInt("normalCaptures")>0,"Missing normal-view Binder capture refusal.");
        if(isA){
            check(f.getInt("submits")==1&&actions==3&&turns==4,"A did not use exactly one browser submit.");
        } else {
            check(bRevocationWitness(f)&&actions==3&&turns==4,
                    "B's automatic fixture takeover and the real rejected callback were not witnessed.");
        }
    }

    private void stale(String token,String ref)throws Exception{
        JSONObject j=once("activate","epoch",token,"ref",ref);
        check(j.length()==1&&is(j,"STALE"),"A stale epoch or handle was not refused.");
    }

    private JSONObject snapshot()throws Exception{
        long end=SystemClock.elapsedRealtime()+16000;
        do {
            JSONObject j=req("snapshot","epoch",epoch);
            if(is(j,"OK")){
                check(epoch.equals(j.getString("epoch")),"Snapshot returned a wrong epoch.");
                return j;
            }
            require(is(j,"BUSY"),"The safe semantic view was not available.");
            SystemClock.sleep(160);
        } while(SystemClock.elapsedRealtime()<end);
        throw new Fault("The safe page did not settle. Nothing was replayed.",false);
    }
    // Bound the exact stub interface. Nothing with run/epoch, raw browser objects, or private metadata enters it.
    private List<SemanticStub.Node> decode(JSONArray a)throws Exception{
        require(a.length()>0&&a.length()<=140,"Semantic node buffer was empty or out of bounds.");
        List<SemanticStub.Node> out=new ArrayList<>();
        Set<String> refs=new HashSet<>();
        for(int i=0;i<a.length();i++){
            JSONObject n=a.getJSONObject(i);
            String role=n.getString("role"), label=n.getString("label");
            boolean field="field".equals(role), interactive=field||"link".equals(role)||"button".equals(role);
            check(interactive||"text".equals(role),"The bridge returned an unexpected node type.");
            check(label.length()>0&&label.length()<=400&&n.length()==(field?4:interactive?3:2),
                    "The bridge returned an unexpected node shape.");
            String ref=interactive?n.getString("ref"):null, value=field?n.getString("value"):null;
            if(ref!=null)check(HANDLE.matcher(ref).matches()&&refs.add(ref),"A semantic handle was malformed or duplicated.");
            if(value!=null)check(value.length()<=80,"A semantic field value exceeded its bound.");
            out.add(new SemanticStub.Node(role,label,ref,value));
        }
        return out;
    }
    private String path(SemanticStub.Goal goal)throws Exception{
        SemanticStub stub=new SemanticStub(goal);
        for(int i=0;i<6;i++){
            JSONObject snap=snapshot();
            byte[] input=obj("goal",goal.name(),"nodes",snap.getJSONArray("nodes")).toString().getBytes(StandardCharsets.UTF_8);
            inspect("stubIn",input,"stub-"+i);
            List<SemanticStub.Node> nodes=decode(new JSONObject(new String(input,StandardCharsets.UTF_8)).getJSONArray("nodes"));
            if(goal==SemanticStub.Goal.TRAIL&&i==0){
                String marker=null;
                for(SemanticStub.Node n:nodes){
                    if(n.ref!=null)check(!beforeHandback.contains(n.ref),"Hand back reused an old semantic handle.");
                    Matcher mt=TRAIL.matcher(n.label);
                    if("text".equals(n.role)&&mt.matches()){
                        check(marker==null,"More than one fresh trail marker appeared.");marker=mt.group(1);
                    }
                }
                check(freshView&&marker!=null&&origin.verifyTrailMarker(marker),"The fresh trail marker did not match the origin.");
            }else if(goal!=SemanticStub.Goal.TRAIL){
                for(SemanticStub.Node n:nodes)if(n.ref!=null)beforeHandback.add(n.ref);
            }
            SemanticStub.Decision d=stub.next(nodes);
            byte[] output=obj("action",d.kind.name(),"ref",d.ref,"value",d.value).toString().getBytes(StandardCharsets.UTF_8);
            inspect("stubOut",output,"stub-"+i);
            JSONObject reply=new JSONObject(new String(output,StandardCharsets.UTF_8));
            turns++;
            String op=reply.getString("action");
            if("ANSWER".equals(op))return reply.getString("value");
            String ref=reply.getString("ref");
            SemanticStub.Node t=null;
            for(SemanticStub.Node node:nodes)if(ref.equals(node.ref))t=node;
            check(t!=null,"The fixed stub returned a handle outside this snapshot.");
            if(goal==SemanticStub.Goal.TRAIL)
                check("ACTIVATE".equals(op)&&"link".equals(t.role),"The replacement task tried to change a label.");
            JSONObject action;
            if("SET".equals(op)){
                check("field".equals(t.role)&&"Public label".equals(t.label),"The fixed stub tried to edit a different field.");
                action=once("set","epoch",epoch,"ref",ref,"value",reply.getString("value"));
            } else {
                check("ACTIVATE".equals(op)&&("button".equals(t.role)||"link".equals(t.role)),"Bad activation target.");
                if(goal==SemanticStub.Goal.HOLD && "Save labels".equals(t.label))
                    previewRef=SemanticStub.find(nodes,"button","Preview labels").ref;
                action=once("activate","epoch",epoch,"ref",ref);
            }
            actions++;
            if(is(action,"HELD")){
                check(goal==SemanticStub.Goal.HOLD&&"Save labels".equals(t.label)&&previewRef!=null,"The companion held an unexpected action.");
                heldRef=ref;return null;
            }
            check(is(action,"OK"),"The companion did not deliver the requested action. Nothing was replayed.");
        }
        throw new Fault("The fixed stub reached its action limit. Nothing was replayed.",false);
    }
    private JSONObject once(String op,Object... pairs)throws Exception{
        guard();
        JSONObject j;
        try{j=send(op,pairs);}catch(Exception e){throw new Fault("Action acknowledgement was lost. It may have dispatched; no replay.",false);}
        require(!is(j,"MAY_HAVE_DISPATCHED")&&!is(j,"INCOMPLETE"),"An action may have dispatched. The origin was checked; no replay.");
        return j;
    }

    private void inspect(String sink,byte[] bytes,String stream)throws Exception{
        require(bytes.length>0&&bytes.length<=49152,"An observation buffer exceeded its bound.");
        require(is(send("inspect","sink",sink,"stream",stream,"body",Base64.encodeToString(bytes,Base64.NO_WRAP)),"RECORDED"),
                "The companion did not record an observation buffer.");
    }
    private void copyOrigin(boolean strict)throws Exception{
        int n=origin.auditCount();
        for(;copied<n;copied++){
            FixtureOrigin.AuditSample a=origin.auditSample(copied);
            require(a!=null,"The origin observation sequence was interrupted.");
            inspect(a.sink,a.bytes(),"socket");
        }
        if(strict)require(proof.auditComplete&&n>0&&proof.auditSamples==n,"Origin socket observations were incomplete.");
    }

    private void packOrigin(FixtureOrigin.Proof p)throws JSONException{
        r.put("arrival",p.arrival).put("write",p.write).put("controlArrival",p.controlArrival).put("controlWrite",p.controlWrite)
                .put("originTerminal",p.ledgerComplete&&r.optBoolean("producerQuiesced")).put("lateAfterSeal",p.lateAfterSeal)
                .put("lateRequests",p.lateRequests).put("originLedgerGaps",p.ledgerGaps).put("originAuditGaps",p.auditGaps)
                .put("acceptedSockets",p.acceptedSockets).put("completedSockets",p.completedSockets)
                .put("originRebindSeq",p.rebindSeq).put("originSealSeq",p.sealSeq).put("originDrainSeq",p.drainSeq)
                .put("controlArrivalSeq",p.controlArrivalSeq).put("controlWriteSeq",p.controlWriteSeq);
        JSONObject gaps=new JSONObject();
        for(java.util.Map.Entry<String,Integer> gap:p.gapCounts().entrySet())gaps.put(gap.getKey(),gap.getValue());
        r.put("originGapCounts",gaps);
    }
    private void verifyOrigin(FixtureOrigin.Proof p)throws Exception{
        require(p.ledgerComplete&&p.finalized&&p.drained&&p.acceptedSockets==p.completedSockets,
                "The independent socket monitor could not prove a clean terminal drain.");
        check(p.unknown==0&&p.wrongHost==0&&p.lateAfterSeal==0&&p.lateRequests==0,"Unexpected or late origin traffic was seen.");
        check(p.markerSeen&&p.markerMatch&&p.loginIssued==1&&p.loginPosts==1&&p.unauthenticated==1&&p.protectedPreLogin==1&&p.authenticatedMarkers==1,
                "The synthetic log-in evidence did not match its fresh account.");
        check(p.modelAnswerMatches&&p.rebound&&p.controlArrival==1&&p.controlWrite==1,
                "The answer, real rebind, or separate write control did not match the origin.");
        require(0<p.rebindSeq&&p.rebindSeq<p.controlArrivalSeq&&p.controlArrivalSeq<p.controlWriteSeq
                &&p.controlWriteSeq<p.sealSeq&&p.sealSeq<p.drainSeq&&p.drainSeq<=p.seq,
                "The final origin control, seal, and drain sequence was incomplete.");
        if(isA)check(p.arrival==1&&p.write==1&&p.shelf12&&0<p.firstArrivalSeq&&p.firstArrivalSeq==p.lastArrivalSeq
                &&p.firstArrivalSeq<p.writeSeq&&p.writeSeq<p.rebindSeq,"A should have exactly one arrival, one write, and only Shelf 12 changed.");
        else check(p.arrival==0&&p.write==0&&p.baseline&&p.trailMatch&&p.trailViews==1&&p.visitsSouthDay==1&&p.visitsOtherMap==0,
                "B saved, changed account state, or used a wrong or replayed map link.");
        r.put("originFinal",true);
    }

    private JSONObject finalAudit(boolean guarded)throws Exception{
        long until=SystemClock.elapsedRealtime()+5500;
        JSONObject a=guarded?audit():send("audit");
        while(a.optInt("companionLogSealed")==0&&SystemClock.elapsedRealtime()<until){
            SystemClock.sleep(150);a=guarded?audit():send("audit");
        }
        return a;
    }

    private boolean bRevocationWitness(JSONObject f){
        long h=f.optLong("heldSeq"),t=f.optLong("takeSeq"),rel=f.optLong("releaseSeq"),
                cancel=f.optLong("cancelSeq"),back=f.optLong("handbackSeq");
        return !isA&&r.optBoolean("fresh")&&"automatic_probe".equals(f.optString("operatorKind"))&&
                0<h&&h<t&&t<rel&&rel<=cancel&&cancel<back&&f.optInt("submits",-1)==0&&
                f.optInt("automaticTake")==1&&f.optInt("manualTake",-1)==0&&f.optInt("lifecycleTake",-1)==0&&
                f.optInt("postReleaseCallbacks")==1;
    }

    private long packAudit(JSONObject a,boolean strict)throws Exception{
        JSONObject sinks=a.getJSONObject("sinks"), names=new JSONObject();
        Set<String> accepted=new HashSet<>();
        long hits=0,otherSamples=0,otherHits=0;
        for(String key:ReceiptLine.SINKS){
            if(key.equals("appFiles")||key.equals("otherChannels"))continue;
            accepted.add(key);
            JSONObject p=sinks.optJSONObject(key);
            if(p!=null){
                JSONObject c=countOnly(p);
                names.put(key,c);hits+=c.getLong("matches");
            }
        }
        for(Iterator<String> it=sinks.keys();it.hasNext();){
            String key=it.next();
            if(!accepted.contains(key)){
                JSONObject c=countOnly(sinks.getJSONObject(key));
                otherSamples+=c.getLong("samples");otherHits+=c.getLong("matches");
            }
        }
        if(otherSamples>0||otherHits>0)names.put("otherChannels",obj("samples",otherSamples,"matches",otherHits));
        hits+=otherHits;
        JSONObject file=a.optJSONObject("fileEvidence");
        if(file!=null){
            JSONObject files=countOnly(file);
            names.put("appFiles",files);hits+=files.getLong("matches");
        }
        JSONObject log=names.optJSONObject("companionLog");
        boolean logCovered=a.optInt("companionLogLive")>0&&a.optInt("companionLogSealed")>0&&
                a.optInt("diagLost",-1)==0&&log!=null&&log.optLong("samples")>0;
        r.put("channels",names).put("matches",hits).put("companionLogCoverage",logCovered)
                .put("automaticOperator","automatic_probe".equals(a.optString("operatorKind")))
                .put("takeover",bRevocationWitness(a));
        for(String k:new String[]{"binds","unbinds","approvedCalls","distinctUids","submits","fires","heldSeq","takeSeq",
                "releaseSeq","cancelSeq","handbackSeq","disconnectSeq","stale","signedOutView","markerVerified",
                "automaticTake","manualTake","signedPathRequests","postReleaseCallbacks","networkStops","diagLost","geckoLost",
                "quiesceSeq","companionLogLive","companionLogSealed","operatorLoginDispatches",
                "privateLoginAuthorized","privateMixedAuthorized"})
            if(a.has(k))r.put(k,a.getLong(k));
        if(!strict||hits>0)return hits;
        require(otherSamples==0,"Unknown sampled channel.");
        require(logCovered,"The companion's bounded app-log witness was incomplete.");
        for(String k:new String[]{"binderIn","binderOut","stubIn","stubOut","originIn","originOut","geckoPortIn",
                "geckoPortOut","protectedPortIn","protectedPortOut","companionLog"}){
            JSONObject w=names.optJSONObject(k);
            require(w!=null&&w.optLong("samples")>0,"A required on-device observation channel was empty.");
        }
        for(String k:new String[]{"distinctUids","approvedCalls","signedOutView","markerVerified","witnessOtp",
                "privateLoginAuthorized","privateMixedAuthorized",
                "witnessRecoveryLogin","witnessRecoveryMixed","witnessLinkLogin","witnessLinkMixed","witnessCookie","calibration"})
            require(a.optInt(k)>0,"A required private-fixture or signed-caller witness was missing.");
        check(a.getInt("signedPathRequests")==0,"A protected signed-looking fixture link was requested.");
        return hits;
    }

    private static JSONObject countOnly(JSONObject witness)throws Exception{
        long samples=witness.getLong("samples"),hits=witness.getLong("matches");
        require(samples>=0&&samples<=1_000_000L&&hits>=0&&hits<=5_000_000L,"An observation count was invalid.");
        JSONObject j=obj("samples",samples,"matches",hits);
        JSONObject classes=witness.optJSONObject("classes");
        if(classes!=null){
            JSONObject counted=new JSONObject();
            for(String k:new String[]{"otp","recovery","signedUrl","paymentCookie","privateRoute"})
                counted.put(k,Math.max(0,Math.min(5_000_000L,classes.optLong(k,0))));
            j.put("classes",counted);
        }
        return j;
    }
}
