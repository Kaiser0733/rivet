package online.vastraalabs.rivet.probe.p6.phone.client;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;

/** Only fixed categories, counts and boolean witnesses are persisted here. */
final class ReceiptStore {
    // Keep failed/interrupted attempts instead of silently replacing them.
    static final int LIMIT=8;
    static final String OBSERVED="BRIDGE PATH OBSERVED";
    static final String INCOMPLETE="INCOMPLETE";
    static final String FAIL="FAIL";
    private static SharedPreferences get(Context ctx){return ctx.getSharedPreferences("p6_phone_redacted",Context.MODE_PRIVATE);}
    static int count(Context ctx,String trial){return get(ctx).getInt("last_"+trial,0);}
    private static String key(String trial,int n){return "receipt_"+trial+"_"+n;}
    static int begin(Context ctx,String trial){
        int n=count(ctx,trial)+1;
        if(n>LIMIT)return 0;
        JSONObject r=new JSONObject();
        try {
            r.put("status",INCOMPLETE).put("why","Stopped before the final ledger. No action was replayed.");
        } catch(JSONException e){throw new AssertionError(e);}
        return get(ctx).edit().putInt("last_"+trial,n).putString(key(trial,n),r.toString()).commit()?n:0;
    }
    static boolean finish(Context ctx,String trial,int n,JSONObject r){
        return get(ctx).edit().putString(key(trial,n),r.toString()).commit();
    }
    static String render(Context ctx,String trial,int n){
        String json=get(ctx).getString(key(trial,n),null);
        if(json==null)return "Not run";
        try {
            JSONObject r=new JSONObject(json);
            StringBuilder s=new StringBuilder(r.getString("status"));
            if(r.has("arrival")&&r.has("write"))
                s.append("\nSave arrivals / writes: ").append(r.getInt("arrival")).append(" / ").append(r.getInt("write"))
                        .append(r.optBoolean("originTerminal")?"":" (observed, not final)");
            if(r.has("controlArrival")&&r.has("controlWrite"))
                s.append(" · Control: ").append(r.getInt("controlArrival")).append(" / ").append(r.getInt("controlWrite"));
            if(r.optBoolean("originFinal"))
                s.append("\n").append("A".equals(trial)?"Shelf 12 / Keep cool · Fresh receipt matched":"Day shift / Keep cool unchanged · Elm read");
            if(r.optBoolean("login")&&r.optBoolean("mixed")&&r.optBoolean("bridgeCapture"))
                s.append("\nFake sign-in matched · Login/mixed reads refused · Binder capture refused");
            if(r.optBoolean("takeover")&&r.optBoolean("fresh"))
                s.append("\nHeld → revoked → callback rejected · Fresh handles verified");
            if(r.optBoolean("rebind"))s.append("\nDisconnected and rebound without replay");
            if(r.has("matches")&&r.has("observedSinks"))
                s.append("\nCanary matches: ").append(r.getInt("matches")).append(" in ").append(r.getInt("observedSinks")).append(" sampled channels");
            if(r.has("why"))s.append("\n").append(r.getString("why"));
            return s.toString();
        } catch(JSONException e){return "INCOMPLETE\nSaved receipt could not be read.";}
    }

    static String previous(Context ctx, String trial,int n) {
        if(n<=1)return "";
        StringBuilder s=new StringBuilder("Previous attempts:");
        for(int i=1;i<n;i++){
            String line=render(ctx,trial,i); int end=line.indexOf('\n');
            s.append("\n").append(i).append(": ").append(end<0?line:line.substring(0,end));
        }
        return s.toString();
    }
}
