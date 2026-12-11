package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import org.json.JSONException;
import org.json.JSONObject;

final class Wire {
    static final SecureRandom RANDOM = new SecureRandom();
    static String hex(int n) {
        byte[] a=new byte[n]; RANDOM.nextBytes(a); StringBuilder s=new StringBuilder(n*2);
        for (byte b:a) {s.append(Character.forDigit((b>>>4)&15,16)); s.append(Character.forDigit(b&15,16));}
        return s.toString();
    }
    static JSONObject obj(Object... pairs) {
        JSONObject j=new JSONObject();
        try { for(int i=0;i<pairs.length;i+=2) j.put((String)pairs[i],pairs[i+1]); }
        catch(JSONException e){throw new IllegalArgumentException("invalid internal record");} return j;
    }
    static JSONObject status(String s) { return obj("status",s); }
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static byte[] bytes(JSONObject j){return bytes(j.toString());}
    static final byte[] REFUSED=bytes(status("REFUSED"));
}
