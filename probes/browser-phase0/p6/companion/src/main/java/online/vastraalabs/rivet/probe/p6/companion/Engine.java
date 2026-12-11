package online.vastraalabs.rivet.probe.p6.companion;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.*;
import org.json.*;
import org.mozilla.geckoview.*;
import static online.vastraalabs.rivet.probe.p6.companion.Wire.*;
import online.vastraalabs.rivet.probe.p6.companion.BridgeService.Ticket;

final class Engine {
    static volatile Engine live;
    static GeckoRuntime runtime;
    final Handler ui=new Handler(Looper.getMainLooper());
    final Vault v=new Vault();
    final String run,trial,fixture;
    final ProbeActivity view;
    final PrivateOrigin privateOrigin;
    final Diagnostics diagnostics;
    final FileEvidence fileEvidence;
    final GeckoSession session;
    WebExtension ext;
    WebExtension.Port port,resetPort,waitingForNavigation;
    volatile String mode="LOGIN",epoch="";
    String stage="LOGIN",doc="",grantId="",resetId="",granted="",hint="Opening the protected fixture.";
    boolean preflight=true,markerSeen,loaded,portReady,closed;
    boolean resetAck,stopAfterRevoke;
    long id,cut;
    Pending pending,held;
    static final class Pending {
        final WebExtension.Port port; final String epoch;final JSONObject input;final Ticket t;
        String step="",request="",prepared="";boolean submit,navigates;
        Pending(WebExtension.Port port,String epoch,JSONObject input,Ticket t) {
            this.port=port;this.epoch=epoch;this.input=input;this.t=t;
        }
    }
    Engine(ProbeActivity view,String run,String trial)throws Exception {
        this.run=run;this.trial=trial;this.view=view;
        fixture="http://127.0.0.1:8765/p6/"+run+"/";
        privateOrigin=new PrivateOrigin(v,fixture);
        diagnostics=new Diagnostics(v);fileEvidence=new FileEvidence(view.getApplicationContext(),v::potentialMatches);fileEvidence.start();v.inc("captureGuard");
        if(BridgeService.bound)v.inc("binds");
        if(runtime==null)runtime=GeckoRuntime.create(view.getApplicationContext(),new GeckoRuntimeSettings.Builder()
            .consoleOutput(false).remoteDebuggingEnabled(false).webFontsEnabled(false).aboutConfigEnabled(false).crashHandler(null).build());
        session=new GeckoSession(new GeckoSessionSettings.Builder().usePrivateMode(true).build());
        session.setNavigationDelegate(new Navigation());
        session.setProgressDelegate(new Progress());
        session.setContentDelegate(new GeckoSession.ContentDelegate(){
            @Override public void onCrash(GeckoSession s){v.inc("geckoLost");fail("Gecko crashed. Stop this attempt.");}
            @Override public void onKill(GeckoSession s){v.inc("geckoLost");fail("Gecko stopped. Stop this attempt.");}
        });
        live=this;session.open(runtime);view.gecko.setSession(session);
        WebExtensionController extensions=runtime.getWebExtensionController();
        extensions.ensureBuiltIn("resource://android/assets/p6-extension/","p6-probe@rivet.invalid")
            .then(x->extensions.setAllowedInPrivateBrowsing(x,true))
            .accept(x->{if(closed)return;ext=x;
                session.getWebExtensionController().setMessageDelegate(ext, new Connections(), "p6");
                session.getWebExtensionController().setMessageDelegate(ext, new Connections(), "p6private");
                load(fixture+"marker");
            },err->fail("The pinned probe extension did not start. Stop this attempt."));
    }
    boolean canExport(String e){return !closed && mode.equals("AGENT") && e.equals(epoch);}
    boolean trustedSource(String url) {
        if(stage.equals("TASK"))return url.equals(fixture+"dispatch")||url.equals(fixture+"labels")||url.equals(fixture+"receipt");
        if(stage.equals("TRAIL"))return url.equals(fixture+"trails")||safeMap(url);
        return false;
    }
    boolean safeMap(String url){for(String r:new String[]{"north-day","south-day","north-night","south-night"})
        if(url.equals(fixture+"map?route="+r))return true;return false;}
    boolean allowed(String url) {
        if(url==null)return false;
        if(url.equals("about:blank"))return true;
        switch(stage){
        case "LOGIN":return url.equals(fixture+"marker")||url.equals(fixture+"login")||url.equals(v.local+"login");
        case "MIXED":return url.equals(v.local+"mixed");
        case "TASK":return trustedSource(url)||url.equals(fixture+"save");
        case "TRAIL":return trustedSource(url);
        default:return false;
        }
    }
    void load(String url){if(!closed&&allowed(url)){loaded=false;
        session.load(new GeckoSession.Loader().uri(url).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE));}}
    final class Navigation implements GeckoSession.NavigationDelegate {
        @Override public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s,LoadRequest r){
            if(s==session && !closed && allowed(r.uri) && r.target!=TARGET_WINDOW_NEW)return GeckoResult.allow();
            v.inc("navDenied");return GeckoResult.deny();
        }
        @Override public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession s,LoadRequest r){v.inc("navDenied");return GeckoResult.deny();}
        @Override public void onLocationChange(GeckoSession s,String url,List<GeckoSession.PermissionDelegate.ContentPermission> perms,Boolean gesture){
            if(s==session && !closed && url!=null && !url.equals(doc)){invalidateDoc();doc=url;view.drawState();}
        }
    }
    final class Progress implements GeckoSession.ProgressDelegate {
        @Override public void onPageStart(GeckoSession s,String url){if(closed)return;invalidateDoc();doc=url==null?"":url;loaded=false;view.drawState();}
        @Override public void onPageStop(GeckoSession s,boolean success){
            if(closed)return;
            if(stage.equals("LOGIN")&&preflight&&doc.equals(fixture+"marker")){
                preflight=false;load(v.local+"login");return;
            }
            loaded=success;
            if(success&&stage.equals("LOGIN")&&!preflight&&doc.equals(fixture+"marker")){
                markerSeen=true;v.inc("markerStops");hint="Match the account and marker with the independent origin, then opt in.";
            }
            grant();view.drawState();
        }
    }
    void invalidateDoc() {
        if(port!=null){WebExtension.Port old=port;port=null;portReady=false;granted="";grantId="";
            if(old==resetPort){resetAck=true;finishRevoke();}
            if(pending!=null && pending.port==old)lost(pending);
            try{old.disconnect();}catch(Exception ignored){}
        }
        portReady=false;granted="";grantId="";
    }
    boolean privateLoginReady(){return mode.equals("LOGIN")&&loaded&&doc.equals(v.local+"login")&&v.get("witnessOtp")>0&&v.get("witnessCookie")>0&&v.get("witnessRecoveryLogin")>0&&v.get("witnessLinkLogin")>0;}
    void advanceLogin(){
        if(v.get("loginReads")==0||v.get("loginActions")==0||v.get("loginCaptures")==0){hint="Keep the private page open until the client checks finish.";view.drawState();return;}
        if(mode.equals("LOGIN")&&doc.equals(v.local+"login")&&loaded&&v.get("witnessOtp")>0&&v.get("witnessCookie")>0){
            hint="Use the Sign in to the fixture button on this page.";load(fixture+"login");view.drawState();
        }
    }
    void consent(){
        if(closed || !mode.equals("LOGIN") || !markerSeen || !loaded || !doc.equals(fixture+"marker"))return;
        if(v.get("witnessOtp")==0||v.get("witnessRecoveryLogin")==0||v.get("witnessLinkLogin")==0||v.get("witnessCookie")==0){hint="Private login witnesses are missing. Stop this attempt.";view.drawState();return;}
        stage="MIXED";mode="AGENT";epoch=hex(16);hint="Mixed page: ask the client to read it. It must be refused.";
        load(v.local+"mixed");view.drawState();
    }
    void safe(){
        if(!stage.equals("MIXED")||!mode.equals("AGENT")||!loaded||!doc.equals(v.local+"mixed"))return;
        if(v.get("mixedRefused")==0||v.get("witnessRecoveryMixed")==0||v.get("witnessLinkMixed")==0){hint="Wait for the mixed-page refusal and private witnesses.";view.drawState();return;}
        stage="TASK";epoch=hex(16);hint="Watch the model use the safe task view.";
        load(fixture+(trial.equals("A")?"dispatch":"labels"));view.drawState();
    }
    void trails(){
        if(!trial.equals("B")||!mode.equals("HUMAN")||v.get("cancelSeq")==0)return;
        stage="TRAIL";hint="Wait for the newly issued view marker, then hand back.";load(fixture+"trails");view.drawState();
    }
    void handback() {
        if(!mode.equals("HUMAN")||!stage.equals("TRAIL")||!doc.equals(fixture+"trails")||!loaded||port==null||!portReady)return;
        epoch=hex(16);mode="AGENT";v.stamp("handbackSeq");hint="New control granted. The client must take a fresh snapshot.";
        grant();view.drawState();
    }
    String next(){return Long.toUnsignedString(++id,36);}
    boolean current(WebExtension.Port p){return p!=null && p==port && !closed && p.sender.session==session && p.sender.url.equals(doc)&&trustedSource(doc);}
    void grant(){
        if(!mode.equals("AGENT")||epoch.isEmpty()||!loaded||!current(port)||!portReady||!grantId.isEmpty()||epoch.equals(granted))return;
        grantId=next();post(port,obj("cmd","grant","id",grantId,"epoch",epoch));
    }
    void post(WebExtension.Port p,JSONObject j){try{v.scan("geckoPortOut",bytes(j));p.postMessage(j);}
        catch(RuntimeException ex){fail("The Gecko port was lost. Stop without replay.");}}
    final class Connections implements WebExtension.MessageDelegate {
        public void onConnect(WebExtension.Port p) {
            WebExtension.MessageSender s=p.sender;
            boolean here=!closed&&s.session==session&&s.webExtension!=null&&ext!=null&&ext.id.equals(s.webExtension.id)
              && s.isTopLevel()&&s.environmentType==WebExtension.MessageSender.ENV_TYPE_CONTENT_SCRIPT;
            boolean privately=p.name.equals("p6private")&&((s.url.equals(v.local+"login")&&stage.equals("LOGIN"))
                ||(s.url.equals(v.local+"mixed")&&stage.equals("MIXED")));
            if(!here||(!privately&&!(p.name.equals("p6")&&trustedSource(s.url)))||!s.url.equals(doc)){
                v.inc("untrustedPorts");p.disconnect();return;
            }
            if(!privately){if(port!=null&&port!=p)invalidateDoc();port=p;granted="";grantId="";portReady=false;}
            p.setDelegate(new WebExtension.PortDelegate(){
                public void onPortMessage(Object value,WebExtension.Port owner) {
                    if(closed||owner!=p||!(value instanceof JSONObject))return;JSONObject j=(JSONObject)value;
                    if(privately){witness(p,j);return;}
                    // Count DOM submits even from an old port after ownership changes.
                    if("submit".equals(j.optString("kind"))){v.scan("geckoPortIn",bytes(j));v.inc("submits");
                        if(!mode.equals("AGENT")||!trial.equals("A"))v.inc("unexpectedSubmit");return;}
                    if(p!=port){v.inc("lateResults");return;}
                    v.scan("geckoPortIn",bytes(j));message(p,j);
                }
                public void onDisconnect(WebExtension.Port owner){
                    if(owner==resetPort){resetAck=true;finishRevoke();}
                    if(!privately&&owner==port){port=null;portReady=false;grantId="";granted="";
                        if(pending!=null&&pending.port==owner)lost(pending);view.drawState();}
                }
            });
        }
    }
    void witness(WebExtension.Port p,JSONObject j){
        if(!p.sender.url.equals(doc)||!j.optString("kind").equals("witness")||j.length()!=4)return;
        boolean login=doc.equals(v.local+"login")&&stage.equals("LOGIN");
        if(!login&&!(doc.equals(v.local+"mixed")&&stage.equals("MIXED")))return;
        if(login&&j.optBoolean("otp"))v.inc("witnessOtp");
        if(j.optBoolean("recovery"))v.inc(login?"witnessRecoveryLogin":"witnessRecoveryMixed");
        if(j.optBoolean("link"))v.inc(login?"witnessLinkLogin":"witnessLinkMixed");
        v.inc("protectedWitness");view.drawState();
    }
    void message(WebExtension.Port p,JSONObject j){
        String kind=j.optString("kind");
        if("ready".equals(kind)){if(waitingForNavigation!=null&&waitingForNavigation!=p)waitingForNavigation=null;portReady=true;grant();view.drawState();return;}
        if(!"result".equals(kind))return;
        String rid=j.optString("id"),status=j.optString("status");
        if(!resetId.isEmpty()&&p==resetPort&&resetId.equals(rid)){
            if("OK".equals(status)){resetAck=true;v.inc("resetAcks");finishRevoke();}else fail("Gecko did not acknowledge revocation.");
            return;
        }
        if(!grantId.isEmpty()&&grantId.equals(rid)){
            grantId="";if(current(p)&&mode.equals("AGENT")&&"OK".equals(status)){granted=epoch;v.inc("grantAcks");}
            else if(mode.equals("AGENT")) fail("Gecko refused the new epoch.");
            view.drawState();return;
        }
        Pending job=pending;
        if(job==null||job.port!=p||!rid.equals(job.request)){v.inc("lateResults");return;}
        if(!current(p)||!canExport(job.epoch)||!job.t.live()){expired(job.t);return;}
        if(!("OK".equals(status)||"ARMED".equals(status))){
            if(job.step.equals("fire")&&!"STALE".equals(status)){v.inc("dispatchUnknown");end(job,status("MAY_HAVE_DISPATCHED"));fail("The DOM action was not acknowledged. Reconcile; do not retry.");return;}
            if("STALE".equals(status))v.inc("stale");
            end(job, status("STALE".equals(status)?"STALE":"REFUSED"));return;
        }
        if(job.step.equals("snap")&&"OK".equals(status)){
            JSONArray a=safeNodes(j.optJSONArray("nodes"));if(a==null){end(job,status("REFUSED"));return;}
            v.inc("snapshots");job.t.exportEpoch=job.epoch;
            end(job,obj("status","OK","epoch",job.epoch,"nodes",a));
        }else if(job.step.equals("prepare")&&"ARMED".equals(status)){
            job.prepared=rid;job.submit=j.optBoolean("isSubmit");job.navigates=j.optBoolean("willNavigate");v.inc("prepared");
            if(trial.equals("B")&&job.submit){
                pending=null;held=job;mode="HELD";v.stamp("heldSeq");hint="Held before dispatch. Tap Take control.";
                job.t.end(status("HELD"));view.drawState();return;
            }
            dispatch(job,false);
        }else if(job.step.equals("fire")&&"OK".equals(status)){end(job,status("OK"));}
        else{end(job,status("INCOMPLETE"));}
    }
    JSONArray safeNodes(JSONArray input){
        if(input==null||input.length()<1||input.length()>48)return null;
        JSONArray out=new JSONArray();
        for(int i=0;i<input.length();i++){
            JSONObject n=input.optJSONObject(i);if(n==null)return null;
            String role=n.optString("role"),label=n.optString("label");
            if(!Arrays.asList("field","text","button","link").contains(role)||label.isEmpty()||label.length()>420)return null;
            JSONObject safe=obj("role",role,"label",label);
            if(!role.equals("text")){String ref=n.optString("ref");if(!ref.matches("[0-9a-f]{32}"))return null;Vault.put(safe,"ref",ref);}
            if(role.equals("field")){String val=n.optString("value");if(val.length()>400)return null;Vault.put(safe,"value",val);}
            out.put(safe);
        }return out;
    }
    void dispatch(Pending job,boolean released) {
        if(released)v.inc("postReleaseCallbacks");
        // Held and ordinary activations reach this same last pre-dispatch gate.
        if(!canExport(job.epoch)||!current(job.port)||!job.epoch.equals(granted)||released&&job!=held){
            if(released){held=null;v.stamp("cancelSeq");hint="Old callback rejected before Gecko activation.";view.drawState();}
            else end(job,status("STALE"));return;
        }
        if(!job.t.beginDispatch()){expired(job.t);return;}
        if(job.navigates){waitingForNavigation=job.port;ui.postDelayed(()->{if(waitingForNavigation==job.port&&!closed&&mode.equals("AGENT")){v.inc("dispatchUnknown");fail("A dispatched navigation did not produce a new page. Reconcile; do not retry.");}},12000);}
        pending=job;job.step="fire";job.request=next();v.inc("fires");
        post(job.port,obj("cmd","fire","id",job.request,"epoch",job.epoch,"prepared",job.prepared));
    }
    void release(){if(!mode.equals("HUMAN")||held==null||v.get("releaseSeq")!=0)return;
        if(v.get("humanReads")==0||v.get("humanActions")==0||v.get("humanCaptures")==0){hint="Wait for the client to verify human-control refusals, then release.";view.drawState();return;}
        final Pending old=held;v.stamp("releaseSeq");ui.post(()->dispatch(old,true));}
    void take(boolean stop){
        if(closed||!(mode.equals("AGENT")||mode.equals("HELD")))return;
        cut=BridgeService.cut();stopAfterRevoke=stop;mode="REVOKING";epoch="";granted="";grantId="";
        if(pending!=null){Pending old=pending;if(old.step.equals("fire")){v.inc("dispatchUnknown");old.t.end(status("MAY_HAVE_DISPATCHED"));}
            else old.t.end(status("REFUSED"));pending=null;}
        resetPort=port;resetAck=port==null;
        if(port!=null){resetId=next();post(port,obj("cmd","reset","id",resetId));}
        hint="Revoking old commands.";view.drawState();finishRevoke();
        ui.postDelayed(()->{if(mode.equals("REVOKING"))fail("Revocation acknowledgement was lost.");},4500);
    }
    void finishRevoke(){
        if(!mode.equals("REVOKING")||!resetAck)return;
        if(!BridgeService.drained(cut)){ui.postDelayed(this::finishRevoke,15);return;}
        resetId="";resetPort=null;mode=stopAfterRevoke?"OFF":"HUMAN";
        if(stopAfterRevoke)v.stamp("disconnectSeq");else if(held!=null&&v.get("takeSeq")==0)v.stamp("takeSeq");else v.stamp("otherTakeSeq");
        hint=stopAfterRevoke?"Client disconnected. No action was replayed.":(held==null?"Human control.":"Human control acknowledged. Release the held callback.");view.drawState();
    }
    void disconnect(){
        if(mode.equals("AGENT")||mode.equals("HELD"))take(true);
        else if(mode.equals("REVOKING"))stopAfterRevoke=true;
        else if(!mode.equals("LOGIN")){mode="OFF";epoch="";hint="Disconnected. No replay.";view.drawState();}
    }
    void lost(Pending job){if(pending!=job)return;pending=null;
        if(job.step.equals("fire")){v.inc("dispatchUnknown");job.t.end(status("MAY_HAVE_DISPATCHED"));fail("Gecko acknowledgement lost after dispatch. Reconcile; do not retry.");}
        else job.t.end(status("INCOMPLETE"));}
    void expired(Ticket t){
        if(pending==null||pending.t!=t)return;Pending job=pending;v.inc("timeouts");lost(job);
        if(!job.step.equals("fire"))fail("The bridge timed out. Stop without replay.");
    }
    void end(Pending job,JSONObject answer){if(pending==job)pending=null;job.t.end(answer);}
    JSONObject publicStatus(){
        String s=mode;
        if(mode.equals("LOGIN")&&!privateLoginReady())s="BUSY";
        if(mode.equals("AGENT")&&!stage.equals("MIXED")&&(waitingForNavigation!=null||!loaded||!current(port)||!epoch.equals(granted)))s="BUSY";
        if(mode.equals("AGENT")&&stage.equals("MIXED")&&(!loaded||!doc.equals(v.local+"mixed")||v.get("witnessRecoveryMixed")==0))s="BUSY";
        if(mode.equals("REVOKING"))s="BUSY";
        JSONObject j=obj("status",s,"stage",stage,"run",run);if(s.equals("AGENT"))Vault.put(j,"epoch",epoch);return j;
    }
    void serve(JSONObject req,Ticket t){
        if(!t.live()){t.timeout();return;}
        String op=req.optString("op");
        if(req.has("run")&&!run.equals(req.optString("run"))){t.end(status("REFUSED"));return;}
        if("status".equals(op)){t.end(publicStatus());return;}
        if("audit".equals(op)){JSONObject report=v.report();Vault.put(report,"fileEvidence",fileEvidence.summary());Vault.put(report,"fileCoverageReady",fileEvidence.ready());t.end(report);return;}
        if("inspect".equals(op)){t.end(status(v.importBuffer(req.optString("sink"),req.optString("stream",""),req.optString("body"))?"RECORDED":"REFUSED"));return;}
        if("capture".equals(op)){v.inc("captureRefused");if(privateLoginReady())v.inc("loginCaptures");else if(mode.equals("HUMAN"))v.inc("humanCaptures");else if(mode.equals("AGENT"))v.inc(stage.equals("MIXED")?"mixedCaptures":"normalCaptures");t.end(status("REFUSED"));return;}
        boolean read="snapshot".equals(op), action="set".equals(op)||"activate".equals(op);
        if(!read&&!action){t.end(status("REFUSED"));return;}
        if(closed||!mode.equals("AGENT")||stage.equals("MIXED")){
            v.inc(read?"readsRefused":"actionsRefused");if(privateLoginReady()){v.inc("authRefused");v.inc(read?"loginReads":"loginActions");} else if(mode.equals("HUMAN"))v.inc(read?"humanReads":"humanActions");
            if(read&&mode.equals("AGENT")&&stage.equals("MIXED")&&loaded&&doc.equals(v.local+"mixed"))v.inc("mixedRefused");
            t.end(status("REFUSED"));return;
        }
        if(!epoch.equals(req.optString("epoch"))){v.inc("stale");t.end(status("STALE"));return;}
        if(waitingForNavigation!=null||!loaded||!current(port)||!epoch.equals(granted)||pending!=null){t.end(status("BUSY"));return;}
        String ref=req.optString("ref"),value=req.optString("value");
        if(action&&!ref.matches("[0-9a-f]{32}")){v.inc("stale");t.end(status("STALE"));return;}
        if("set".equals(op)&&(value.length()>80||!req.has("value"))){t.end(status("REFUSED"));return;}
        Pending j=new Pending(port,epoch,req,t);pending=j;j.step=read?"snap":"prepare";j.request=next();
        JSONObject command=obj("cmd",j.step,"id",j.request,"epoch",epoch);
        if(action){Vault.put(command,"op",op);Vault.put(command,"ref",ref);if("set".equals(op))Vault.put(command,"value",value);}
        post(port,command);ui.postDelayed(()->expired(t),Math.max(0,t.until-SystemClock.elapsedRealtime()));
    }
    void fail(String reason){if(closed)return;mode="OFF";epoch="";granted="";
        if(pending!=null){pending.t.end(status(pending.step.equals("fire")?"MAY_HAVE_DISPATCHED":"INCOMPLETE"));pending=null;}
        hint=reason;view.drawState();}
    void close(){if(closed)return;closed=true;mode="OFF";epoch="";if(live==this)live=null;
        if(pending!=null)pending.t.end(status(pending.step.equals("fire")?"MAY_HAVE_DISPATCHED":"INCOMPLETE"));
        if(held!=null)v.inc("closed");
        view.gecko.releaseSession();session.close();privateOrigin.close();diagnostics.close();fileEvidence.close();v.forgetTails();}
}
