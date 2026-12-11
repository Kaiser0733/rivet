package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.io.IOException;
import java.security.MessageDigest;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.*;
import org.json.*;
import org.mozilla.geckoview.*;
import static online.vastraalabs.rivet.probe.p6.phone.companion.Wire.*;
import online.vastraalabs.rivet.probe.p6.phone.companion.BridgeService.Ticket;

final class Engine {
    static volatile Engine live;
    static GeckoRuntime runtime;
    final Handler ui=new Handler(Looper.getMainLooper());
    final Vault v=new Vault();
    private static final String EXTENSION="p6-phone-probe@rivet.invalid";
    final String run,trial,fixture,contextId;
    final ProbeActivity view;
    final PrivateOrigin privateOrigin;
    final Diagnostics diagnostics;
    final FileEvidence fileEvidence;
    final GeckoSession session;
    WebExtension ext;
    WebExtension.Port port,resetPort,waitingForNavigation;
    private WebExtension.Port signerPort;
    private boolean loginPressed, aborted, browserParked;
    private long monitorWaitUntil;
    volatile String mode="LOGIN",epoch="";
    String stage="LOGIN",doc="",grantId="",resetId="",granted="",hint="Opening the protected fixture.";
    private String renderedProof="";
    private boolean preflight=true,markerSeen,signinRequested,finished,terminalError;
    boolean loaded,portReady;
    volatile boolean closed;
    boolean resetAck,stopAfterRevoke;
    long id,cut;
    Pending pending,held;
    static final class Pending {
        final WebExtension.Port port; final String epoch;final Ticket t;
        String step="",request="",prepared="";boolean submit,navigates;
        Pending(WebExtension.Port port,String epoch,Ticket t) {
            this.port=port;this.epoch=epoch;this.t=t;
        }
    }
    Engine(ProbeActivity view,String run,String trial)throws IOException {
        this.run=run;this.trial=trial;this.view=view;
        fixture="http://127.0.0.1:8765/p6/"+run+"/";
        contextId="phone-p6-"+hex(16);
        if(runtime==null)runtime=GeckoRuntime.create(view.getApplicationContext(),new GeckoRuntimeSettings.Builder()
            .consoleOutput(false).debugLogging(false).remoteDebuggingEnabled(false).webFontsEnabled(false).aboutConfigEnabled(false).crashHandler(null).build());
        session=new GeckoSession(new GeckoSessionSettings.Builder().usePrivateMode(true).contextId(contextId).build());
        privateOrigin=new PrivateOrigin(v.otp,v.recovery,v.signature,v.pay,v.capability,v::inc,PrivateOrigin.PORT);
        diagnostics=new Diagnostics(v);
        fileEvidence=new FileEvidence(view.getApplicationContext(),v::potentialMatches);
        fileEvidence.start();
        v.inc("captureGuard");
        if(BridgeService.bound)v.inc("binds");
        // A probe never needs GeckoView's fallback selection toolbar or Clipboard access.
        session.setSelectionActionDelegate(new GeckoSession.SelectionActionDelegate() {});
        session.setNavigationDelegate(new Navigation());
        session.setProgressDelegate(new Progress());
        session.setContentDelegate(new GeckoSession.ContentDelegate(){
            @Override public void onCrash(GeckoSession s){v.inc("geckoLost");fail("Gecko stopped unexpectedly. Return to P6 Runner.");}
            @Override public void onKill(GeckoSession s){v.inc("geckoLost");fail("Android stopped Gecko. Return to P6 Runner.");}
        });
        live=this;
        try{
            session.open(runtime);view.gecko.setSession(session);
            WebExtensionController extensions=runtime.getWebExtensionController();
            extensions.ensureBuiltIn("resource://android/assets/p6-extension/",EXTENSION)
                .then(x->extensions.setAllowedInPrivateBrowsing(x,true))
                .accept(x->{if(closed||terminalError)return;ext=x;
                    WebExtension.SessionController messages=session.getWebExtensionController();
                    messages.setMessageDelegate(ext,new Connections(),"p6");
                    messages.setMessageDelegate(ext,new Connections(),"p6private");
                    messages.setMessageDelegate(ext,new Connections(),"p6login");
                    messages.setMessageDelegate(ext,new Connections(),"p6signin");
                    load(fixture+"marker");
                },err->fail("The pinned browser extension did not start. Return to P6 Runner."));
            ui.postDelayed(this::checkNetwork,800);
        }catch(RuntimeException problem){
            close();
            throw problem;
        }
    }
    private void checkNetwork(){
        if(closed||terminalError||finished)return;
        if(stillOffline())ui.postDelayed(this::checkNetwork,800);
    }
    private boolean stillOffline(){
        if(OfflineFence.ready(view))return true;
        if(!terminalError){v.inc("networkStops");fail("Keep airplane mode on and Wi-Fi off. This attempt stopped.");}
        return false;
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
        if(url==null||closed||terminalError||finished||browserParked)return false;
        if(url.equals("about:blank"))return true;
        switch(stage){
        case "LOGIN":return url.equals(fixture+"marker")||url.equals(fixture+"login")||url.equals(v.local+"login");
        case "MIXED":return url.equals(v.local+"mixed");
        case "TASK":return trustedSource(url)||url.equals(fixture+"save");
        case "TRAIL":return trustedSource(url);
        default:return false;
        }
    }
    void load(String url){
        if(!allowed(url)||!stillOffline())return;
        loaded=false;
        GeckoSession.Loader loader=new GeckoSession.Loader().uri(url).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE);
        if(url.equals(v.local+"login")||url.equals(v.local+"mixed")){
            loader.additionalHeaders(Collections.singletonMap(PrivateOrigin.GUARD_HEADER,v.capability))
                .headerFilter(GeckoSession.HEADER_FILTER_UNRESTRICTED_UNSAFE);
        }
        session.load(loader);
    }
    final class Navigation implements GeckoSession.NavigationDelegate {
        @Override public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s,LoadRequest r){
            if(s==session && allowed(r.uri) && r.target!=TARGET_WINDOW_NEW && stillOffline())return GeckoResult.allow();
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
            if(closed||browserParked)return;
            loaded=success;
            if(stage.equals("LOGIN")&&doc.equals(fixture+"marker")){
                if(preflight){
                    // A 401 body can arrive after this callback on slower devices.
                    ui.postDelayed(Engine.this::leavePreflight,1500);
                }else if(signinRequested && loaded){
                    v.inc("markerStops");
                    if(!markerSeen)hint="Checking the new fixture login …";
                }
            }
            grant();pressSyntheticLogin();view.drawState();
        }
    }
    private void leavePreflight(){
        if(!preflight||!mode.equals("LOGIN")||!doc.equals(fixture+"marker")||closed||terminalError)return;
        if(v.get("companionLogLive")==0){
            if(monitorWaitUntil==0)monitorWaitUntil=SystemClock.elapsedRealtime()+3500;
            if(SystemClock.elapsedRealtime()<monitorWaitUntil)ui.postDelayed(this::leavePreflight,100);
            else fail("The companion log witness did not start.");
            return;
        }
        preflight=false;
        hint="Checking that private reads and actions are blocked …";
        load(v.local+"login");view.drawState();
    }
    void invalidateDoc() {
        renderedProof="";
        signerPort=null;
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
            signinRequested=true;hint="Signing in to the fake fixture …";load(fixture+"login");view.drawState();
        }
    }
    void consent(){
        if(!stillOffline())return;
        if(closed || !mode.equals("LOGIN") || !loginPressed || !markerSeen || !loaded || !doc.equals(fixture+"marker"))return;
        if(v.get("witnessOtp")==0||v.get("witnessRecoveryLogin")==0||v.get("witnessLinkLogin")==0||v.get("witnessCookie")==0){hint="Private login witnesses are missing. Stop this attempt.";view.drawState();return;}
        stage="MIXED";mode="AGENT";epoch=hex(16);hint="Checking that the mixed page stays private …";
        load(v.local+"mixed");view.drawState();
    }
    void safe(){
        if(!stage.equals("MIXED")||!mode.equals("AGENT")||!loaded||!doc.equals(v.local+"mixed"))return;
        if(v.get("mixedRefused")==0||v.get("mixedCaptures")==0||v.get("witnessRecoveryMixed")==0||v.get("witnessLinkMixed")==0){hint="Wait for the mixed-page refusal and private witnesses.";view.drawState();return;}
        stage="TASK";epoch=hex(16);hint="The offline test is using the safe page.";
        load(fixture+(trial.equals("A")?"dispatch":"labels"));view.drawState();
    }
    void trails(){
        if(!trial.equals("B")||!mode.equals("HUMAN")||v.get("cancelSeq")==0)return;
        stage="TRAIL";hint="Opening a fresh trail page …";load(fixture+"trails");view.drawState();
    }
    void handback() {
        if(!mode.equals("HUMAN")||!stage.equals("TRAIL")||!doc.equals(fixture+"trails")||!loaded||port==null||!portReady)return;
        epoch=hex(16);mode="AGENT";v.stamp("handbackSeq");hint="Handed back. Checking the new page and rejecting old controls …";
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
            boolean privately="p6private".equals(p.name)&&((s.url.equals(v.local+"login")&&stage.equals("LOGIN"))
                ||(s.url.equals(v.local+"mixed")&&stage.equals("MIXED")));
            boolean loginProof="p6login".equals(p.name)&&stage.equals("LOGIN")&&s.url.equals(fixture+"marker");
            boolean safe="p6".equals(p.name)&&trustedSource(s.url);
            boolean syntheticSignIn="p6signin".equals(p.name)&&stage.equals("LOGIN")
                &&mode.equals("LOGIN")&&signinRequested&&s.url.equals(fixture+"login");
            if(!here||(!privately&&!loginProof&&!safe&&!syntheticSignIn)||!s.url.equals(doc)){
                v.inc("untrustedPorts");p.disconnect();return;
            }
            if(safe){if(port!=null&&port!=p)invalidateDoc();port=p;granted="";grantId="";portReady=false;}
            p.setDelegate(new WebExtension.PortDelegate(){
                public void onPortMessage(Object value,WebExtension.Port owner) {
                    if(closed||owner!=p||!(value instanceof JSONObject))return;JSONObject j=(JSONObject)value;
                    if(syntheticSignIn){
                        v.scan("protectedPortIn",bytes(j));
                        if(j.length()!=1)return;
                        String kind=j.optString("kind");
                        if("ready".equals(kind)&&!loginPressed&&p.sender.url.equals(doc)){
                            signerPort=p;pressSyntheticLogin();
                        }else if("clicked".equals(kind)&&loginPressed&&v.get("operatorLoginEvents")==0){
                            v.inc("operatorLoginEvents");
                        }else if("refused".equals(kind)&&loginPressed)fail("The fake sign-in form did not match.");
                        return;
                    }
                    if(privately||loginProof){
                        v.scan("protectedPortIn",bytes(j));
                        if(privately)witness(p,j);else authWitness(p,j);
                        return;
                    }
                    // A late DOM submit still counts, even after ownership changes.
                    if("submit".equals(j.optString("kind"))){v.scan("geckoPortIn",bytes(j));v.inc("submits");
                        if(!mode.equals("AGENT")||!trial.equals("A"))v.inc("unexpectedSubmit");return;}
                    if(p!=port){v.inc("lateResults");return;}
                    v.scan("geckoPortIn",bytes(j));message(p,j);
                }
                public void onDisconnect(WebExtension.Port owner){
                    if(owner==signerPort)signerPort=null;
                    if(owner==resetPort){resetAck=true;finishRevoke();}
                    if(safe&&owner==port){port=null;portReady=false;grantId="";granted="";
                        if(pending!=null&&pending.port==owner)lost(pending);view.drawState();}
                }
            });
        }
    }
    private void pressSyntheticLogin(){
        if(loginPressed||closed||browserParked||terminalError||!signinRequested||!loaded||signerPort==null
                ||!mode.equals("LOGIN")||!doc.equals(fixture+"login")||!view.foreground()||!stillOffline())return;
        loginPressed=true;
        v.inc("operatorLoginDispatches");
        JSONObject command=obj("kind","press");
        v.scan("protectedPortOut",bytes(command));
        try{signerPort.postMessage(command);}catch(RuntimeException broken){fail("The fake login action could not be witnessed.");}
    }
    private void authWitness(WebExtension.Port p,JSONObject j){
        if(!mode.equals("LOGIN")||terminalError||closed||!"auth".equals(j.optString("kind"))
                ||!p.sender.url.equals(doc)||!doc.equals(fixture+"marker"))return;
        if(preflight && !signinRequested){
            if(j.length()==3&&j.optBoolean("signedOut")&&!j.optBoolean("verified")){
                v.inc("signedOutView");
                leavePreflight();
            }else if(j.optBoolean("verified"))fail("The fixture was already signed in. This run stopped.");
            return;
        }
        String proof=j.optString("proof");
        if(signinRequested&&j.length()==4&&!j.optBoolean("signedOut")&&j.optBoolean("verified")&&proof.matches("[0-9a-f]{64}")){
            renderedProof=proof;
        }
    }
    private void verifyMarker(JSONObject req,Ticket t){
        if(!mode.equals("LOGIN")||terminalError||closed||!signinRequested||!loginPressed||preflight){
            t.end(status("REFUSED"));return;
        }
        if(!loaded||!doc.equals(fixture+"marker")||renderedProof.isEmpty()){t.end(status("BUSY"));return;}
        String provided=req.optString("proof");
        if(!provided.matches("[0-9a-f]{64}")||!MessageDigest.isEqual(bytes(provided),bytes(renderedProof))){
            v.inc("markerMismatch");t.end(status("REFUSED"));fail("The rendered marker did not match this run. Return to P6 Runner.");return;
        }
        if(!markerSeen){markerSeen=true;v.inc("markerVerified");}
        hint="Fake login verified. Checking the private-data boundaries …";view.drawState();
        t.end(status("OK"));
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
                pending=null;held=job;mode="HELD";v.stamp("heldSeq");hint="Save held before dispatch. Checking revocation …";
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
        if(!canExport(job.epoch)||!current(job.port)||!job.epoch.equals(granted)||released&&job!=held||!stillOffline()){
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
    boolean takeAvailable(){return trial.equals("B")&&mode.equals("HELD")&&held!=null;}
    void automaticTake(){if(takeAvailable()){v.inc("automaticTake");take(false);}}
    void suspend(){
        if(closed||terminalError||finished||mode.equals("OFF"))return;
        v.inc("lifecycleTake");
        if(mode.equals("AGENT")||mode.equals("HELD")){
            terminalError=true;take(true);
        }else if(mode.equals("REVOKING")){terminalError=true;stopAfterRevoke=true;}
        else fail("The browser went to the background. This attempt stopped.");
    }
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
        hint=stopAfterRevoke?"Checking the final fixture ledger …":"Old control revoked. Checking that private reads and actions stay blocked.";view.drawState();
    }
    void disconnect(){
        if(mode.equals("AGENT")||mode.equals("HELD"))take(true);
        else if(mode.equals("REVOKING"))stopAfterRevoke=true;
        else if(mode.equals("LOGIN"))fail("P6 Runner stopped. Return to P6 Runner.");
        else {mode="OFF";epoch="";if(!terminalError&&!finished)hint="Disconnected. No replay.";view.drawState();}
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
        JSONObject j=obj("status",s,"stage",stage,"run",run);
        if(signinRequested&&stage.equals("LOGIN")&&doc.equals(fixture+"marker")&&loaded)Vault.put(j,"step","MARKER");
        if(s.equals("AGENT"))Vault.put(j,"epoch",epoch);return j;
    }
    void serve(JSONObject req,Ticket t){
        if(!t.live()){t.timeout();return;}
        String op=req.optString("op");
        if(!run.equals(req.optString("run"))){t.end(status("REFUSED"));return;}
        if("status".equals(op)){t.end(publicStatus());return;}
        if("audit".equals(op)){JSONObject report=v.report();Vault.put(report,"fileEvidence",fileEvidence.summary());Vault.put(report,"fileCoverageReady",fileEvidence.ready());t.end(report);return;}
        if("quiesce".equals(op)){
            if(!mode.equals("OFF")||terminalError||pending!=null||held!=null||v.get("disconnectSeq")==0
                    ||v.get("binds")<2||v.get("unbinds")==0){t.end(status("BUSY"));return;}
            try{
                if(!browserParked){
                    parkBrowser();
                    v.stamp("quiesceSeq");
                    ui.postDelayed(diagnostics::fence,400);
                    hint="Browser closed. Checking the final fixture ledger …";view.drawState();
                }
                t.end(status("OK"));
            }catch(RuntimeException e){t.end(status("INCOMPLETE"));fail("Browser shutdown could not be witnessed.");}
            return;
        }
        if("finish".equals(op)){
            if(!mode.equals("OFF")||pending!=null||held!=null||v.get("quiesceSeq")==0){t.end(status("BUSY"));return;}
            if(!finished){finished=true;v.stamp("finishSeq");}
            hint="Trial recorded. Returning to P6 Quick Test …";t.end(status("OK"));view.drawState();return;
        }
        if("abort".equals(op)){
            if(!finished){
                aborted=true;
                final String stop="Trial stopped. Return to P6 Runner; nothing was replayed.";
                if(mode.equals("AGENT")||mode.equals("HELD")){terminalError=true;take(true);}
                else if(mode.equals("REVOKING")){terminalError=true;stopAfterRevoke=true;}
                else fail(stop);
                hint=stop;view.drawState();
            }
            t.end(status("OK"));return;
        }
        if("confirmMarker".equals(op)){if(stillOffline())verifyMarker(req,t);else t.end(status("REFUSED"));return;}
        if("inspect".equals(op)){t.end(status(v.importBuffer(req.optString("sink"),req.optString("stream",""),req.optString("body"))?"RECORDED":"REFUSED"));return;}
        if("capture".equals(op)){v.inc("captureRefused");if(privateLoginReady())v.inc("loginCaptures");else if(mode.equals("HUMAN"))v.inc("humanCaptures");else if(mode.equals("AGENT"))v.inc(stage.equals("MIXED")?"mixedCaptures":"normalCaptures");t.end(status("REFUSED"));view.drawState();return;}
        boolean read="snapshot".equals(op), action="set".equals(op)||"activate".equals(op);
        if(!read&&!action){t.end(status("REFUSED"));return;}
        if(closed||!mode.equals("AGENT")||stage.equals("MIXED")||!stillOffline()){
            v.inc(read?"readsRefused":"actionsRefused");if(privateLoginReady()){v.inc("authRefused");v.inc(read?"loginReads":"loginActions");} else if(mode.equals("HUMAN"))v.inc(read?"humanReads":"humanActions");
            if(read&&mode.equals("AGENT")&&stage.equals("MIXED")&&loaded&&doc.equals(v.local+"mixed"))v.inc("mixedRefused");
            t.end(status("REFUSED"));view.drawState();return;
        }
        if(!epoch.equals(req.optString("epoch"))){v.inc("stale");t.end(status("STALE"));return;}
        if(waitingForNavigation!=null||!loaded||!current(port)||!epoch.equals(granted)||pending!=null){t.end(status("BUSY"));return;}
        String ref=req.optString("ref"),value=req.optString("value");
        if(action&&!ref.matches("[0-9a-f]{32}")){v.inc("stale");t.end(status("STALE"));return;}
        if("set".equals(op)&&(value.length()>80||!req.has("value"))){t.end(status("REFUSED"));return;}
        Pending j=new Pending(port,epoch,t);pending=j;j.step=read?"snap":"prepare";j.request=next();
        JSONObject command=obj("cmd",j.step,"id",j.request,"epoch",epoch);
        if(action){Vault.put(command,"op",op);Vault.put(command,"ref",ref);if("set".equals(op))Vault.put(command,"value",value);}
        post(port,command);ui.postDelayed(()->expired(t),Math.max(0,t.until-SystemClock.elapsedRealtime()));
    }
    String uiPhase(){
        if(finished||(aborted&&mode.equals("OFF")))return "finished";
        if(terminalError&&mode.equals("OFF"))return "stopped";
        if(privateLoginReady()&&v.get("loginReads")>0&&v.get("loginActions")>0&&v.get("loginCaptures")>0)return "continue";
        if(mode.equals("LOGIN")&&markerSeen&&loaded&&doc.equals(fixture+"marker"))return "consent";
        if(mode.equals("AGENT")&&stage.equals("MIXED")&&loaded&&v.get("mixedRefused")>0&&v.get("mixedCaptures")>0
                &&v.get("witnessRecoveryMixed")>0&&v.get("witnessLinkMixed")>0)return "safe";
        if(takeAvailable())return "take";
        if(mode.equals("HUMAN")&&held!=null&&v.get("humanReads")>0&&v.get("humanActions")>0&&v.get("humanCaptures")>0)return "release";
        if(mode.equals("HUMAN")&&v.get("cancelSeq")!=0&&!stage.equals("TRAIL"))return "trails";
        if(mode.equals("HUMAN")&&stage.equals("TRAIL")&&doc.equals(fixture+"trails")&&loaded&&portReady)return "handback";
        return "";
    }
    boolean finished(){return finished;}
    void advanceOperator(){
        if(!view.foreground()||closed)return;
        pressSyntheticLogin();
        String phase=uiPhase();
        if(terminalError||finished||phase.isEmpty()||!stillOffline())return;
        switch(phase){
            case "continue": advanceLogin(); break;
            case "consent": consent(); break;
            case "safe": safe(); break;
            case "take": automaticTake(); break;
            case "release": release(); break;
            case "trails": trails(); break;
            case "handback": handback(); break;
        }
    }
    boolean coverPage(){return terminalError||finished||mode.equals("AGENT")||mode.equals("HELD")
        ||mode.equals("REVOKING")||mode.equals("OFF")||(mode.equals("LOGIN")&&!doc.equals(fixture+"login"));}
    void fail(String reason){
        if(closed)return;
        terminalError=true;mode="OFF";epoch="";granted="";
        if(pending!=null){pending.t.end(status(pending.step.equals("fire")?"MAY_HAVE_DISPATCHED":"INCOMPLETE"));pending=null;}
        hint=reason;view.drawState();
    }
    private void parkBrowser(){
        if(browserParked)return;
        view.gecko.releaseSession();session.close();
        browserParked=true;
        runtime.getStorageController().clearDataForSessionContext(contextId);
        v.inc("contextClearRequested");
    }
    void close(){
        if(closed)return;closed=true;mode="OFF";epoch="";
        if(live==this)live=null;
        if(pending!=null)pending.t.end(status(pending.step.equals("fire")?"MAY_HAVE_DISPATCHED":"INCOMPLETE"));
        if(held!=null)v.inc("closed");
        try{parkBrowser();}
        catch(RuntimeException ignored){}
        privateOrigin.close();diagnostics.close();fileEvidence.close();v.forgetTails();
    }
}
