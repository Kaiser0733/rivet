package online.vastraalabs.rivet.probe.p6.phone.client;

import java.util.LinkedHashMap;
import java.util.Map;

/** Closed vocabulary. No web text, IDs, keys, buffers, exception messages, files or clipboard inputs. */
final class ReceiptLine {
    static final String[] SINKS={
        "binderIn","binderOut","geckoPortIn","geckoPortOut","protectedPortIn","protectedPortOut","stubIn","stubOut","originIn","originOut",
        "companionLog","appFiles","clientLog","geckoLog","diagnostics","net","capture","crash","otherChannels"
    };
    // Match the fixed local FixtureOrigin.Gap vocabulary. Never render a map key supplied by a result.
    static final String[] GAP_KINDS={
        "prelogin-transport","control-transport","seal-prerequisites","aborted","drain-deadline","drain-idle-socket",
        "drain-active-socket","listener-fault","listener-not-drained","accept-scope-or-limit","accept-backlog-limit",
        "accept-transport","first-byte-deadline","first-byte-transport","request-deadline","drain-interrupted","terminal-timeout",
        "request-transport","response-transport","request-line-timeout","headers-timeout","body-timeout","response-eof-timeout",
        "request-line","unsupported-framing","extra-http-bytes","content-length","body-limit","line-limit","truncated-line",
        "header-framing-or-limit","invalid-header","header-limit","truncated-body","audit-limit"
    };
    enum Verdict { OBSERVED, FAIL, INCOMPLETE, NOT_RUN }
    static final class Facts {
        final boolean a;
        final int attempt;
        Verdict verdict;
        int arrivals=-1,writes=-1,controlArrivals=-1,controlWrites=-1,ledgerGaps=-1,auditGaps=-1;
        boolean terminalOrigin, autoOperator, revoked, fresh, logVerified;
        final Map<String,long[]> channels=new LinkedHashMap<>();
        final Map<String,Integer> gaps=new LinkedHashMap<>();
        Facts(boolean a,int attempt,Verdict verdict){
            this.a=a;this.attempt=attempt;this.verdict=verdict;
        }
    }
    static String render(Facts f){
        StringBuilder s=new StringBuilder(f.a?"A":"B");
        if(f.attempt>0)s.append('#').append(f.attempt);
        s.append(' ').append(f.verdict==Verdict.NOT_RUN?"not run":f.verdict.name());
        if(f.verdict==Verdict.NOT_RUN)return s.toString();
        if(f.arrivals>=0&&f.writes>=0){
            s.append(" | saves ").append(f.arrivals).append('/').append(f.writes)
                .append(f.terminalOrigin?" final":" partial");
        }
        if(f.controlArrivals>=0&&f.controlWrites>=0)
            s.append(" | control ").append(f.controlArrivals).append('/').append(f.controlWrites);
        if(f.ledgerGaps>0||f.auditGaps>0){
            s.append(" | origin gaps ").append(Math.max(0,f.ledgerGaps))
                .append(" ledger/").append(Math.max(0,f.auditGaps)).append(" audit");
            for(String k:GAP_KINDS){
                Integer count=f.gaps.get(k);
                if(count!=null&&count>0)s.append(' ').append(k).append('=').append(count);
            }
        }
        if(f.autoOperator)s.append(" | automatic probe");
        if(!f.a&&f.revoked&&f.fresh)s.append(", stale action rejected/new snapshot");
        if(!f.logVerified)s.append(" | companion log coverage incomplete");
        boolean separator=true;
        for(String k:SINKS){
            long[] v=f.channels.get(k);
            if(v==null||v.length!=2||v[0]<0||v[1]<0||(v[0]==0&&v[1]==0))continue;
            s.append(separator?" | matches/samples ":" ");separator=false;
            s.append(k).append('=').append(v[1]).append('/').append(v[0]);
        }
        return s.toString();
    }
}
