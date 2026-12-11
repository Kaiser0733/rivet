package online.vastraalabs.rivet.probe.p6.phone.client;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

/** Separate package/prefs from the earlier kit: only fixed categories, counts and boolean witnesses. */
final class ReceiptStore {
    static final int LIMIT=8;
    static final String OBSERVED="OBSERVED", INCOMPLETE="INCOMPLETE", FAIL="FAIL";
    private static SharedPreferences get(Context ctx){return ctx.getSharedPreferences("p6_quick_redacted",Context.MODE_PRIVATE);}
    static int count(Context ctx,String trial){return get(ctx).getInt("last_"+trial,0);}
    private static String key(String trial,int n){return "receipt_"+trial+"_"+n;}
    static int begin(Context ctx,String trial){
        int n=count(ctx,trial)+1;
        if(n>LIMIT)return 0;
        return get(ctx).edit().putInt("last_"+trial,n)
                .putString(key(trial,n),"{\"status\":\"INCOMPLETE\"}").commit()?n:0;
    }
    static boolean finish(Context ctx,String trial,int n,JSONObject r){
        return get(ctx).edit().putString(key(trial,n),r.toString()).commit();
    }
    static String render(Context ctx,String trial,int n){
        boolean a="A".equals(trial);
        if(n==0)return ReceiptLine.render(new ReceiptLine.Facts(a,0,ReceiptLine.Verdict.NOT_RUN));
        try {
            JSONObject r=new JSONObject(get(ctx).getString(key(trial,n),"{}"));
            ReceiptLine.Verdict v=OBSERVED.equals(r.optString("status"))?ReceiptLine.Verdict.OBSERVED:
                FAIL.equals(r.optString("status"))?ReceiptLine.Verdict.FAIL:ReceiptLine.Verdict.INCOMPLETE;
            ReceiptLine.Facts f=new ReceiptLine.Facts(a,n,v);
            f.arrivals=r.optInt("arrival",-1);f.writes=r.optInt("write",-1);
            f.controlArrivals=r.optInt("controlArrival",-1);f.controlWrites=r.optInt("controlWrite",-1);
            f.terminalOrigin=r.optBoolean("originTerminal");
            f.ledgerGaps=r.optInt("originLedgerGaps",-1);f.auditGaps=r.optInt("originAuditGaps",-1);
            JSONObject gaps=r.optJSONObject("originGapCounts");
            if(gaps!=null)for(String k:ReceiptLine.GAP_KINDS){
                int count=gaps.optInt(k);
                if(count>0)f.gaps.put(k,count);
            }
            f.autoOperator=r.optBoolean("automaticOperator");
            f.revoked=r.optBoolean("takeover");f.fresh=r.optBoolean("fresh");f.logVerified=r.optBoolean("companionLogCoverage");
            JSONObject sinks=r.optJSONObject("channels");
            if(sinks!=null)for(String k:ReceiptLine.SINKS){
                JSONObject c=sinks.optJSONObject(k);
                if(c!=null)f.channels.put(k,new long[]{c.optLong("samples",-1),c.optLong("matches",-1)});
            }
            return ReceiptLine.render(f);
        } catch(JSONException e){return ReceiptLine.render(new ReceiptLine.Facts(a,n,ReceiptLine.Verdict.INCOMPLETE));}
    }
}
