package online.vastraalabs.rivet.probe.p6.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

final class LocalEndpoints {
    static final int ORIGIN = 8765, MODEL = 8766, OBSERVER = 8767;
    final String run, key;
    LocalEndpoints(String run, String key) { this.run=run; this.key=key; }

    JSONObject call(int port, String route, JSONObject body) throws Exception {
        if (!(port==ORIGIN || port==MODEL || port==OBSERVER) || !route.startsWith("/") || route.contains("://")) {
            throw new NoRouteToHostException();
        }
        byte[] request=body==null? null:body.toString().getBytes(StandardCharsets.UTF_8);
        HttpURLConnection c=(HttpURLConnection)new URL("http","127.0.0.1",port,route).openConnection(Proxy.NO_PROXY);
        try {
            c.setUseCaches(false); c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(5000); c.setReadTimeout(port==MODEL && "/turn".equals(route)?180000:10000);
            c.setRequestProperty("Connection","close");
            c.setRequestProperty("Authorization","Bearer "+key);
            c.setRequestProperty("X-P6-Run",run);
            if(request!=null){
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setFixedLengthStreamingMode(request.length);
                try(OutputStream out=c.getOutputStream()){out.write(request);}
            }
            if(c.getResponseCode()!=200)throw new IOException("loopback endpoint refused");
            try(InputStream in=c.getInputStream()){
                ByteArrayOutputStream out=new ByteArrayOutputStream();
                byte[] buf=new byte[4096]; int n;
                while((n=in.read(buf))!=-1){
                    if(out.size()+n>68000)throw new IOException("loopback response limit");
                    out.write(buf,0,n);
                }
                return new JSONObject(out.toString("UTF-8"));
            }
        } finally { c.disconnect(); }
    }
}
