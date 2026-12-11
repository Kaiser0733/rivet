package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static online.vastraalabs.rivet.probe.p6.phone.companion.Wire.*;

/** No localhost name shared with the USB fixture. Accept only exact Host, private capability and finite routes. */
final class PrivateOrigin implements AutoCloseable {
    final Vault v;
    final ServerSocket server; final Thread thread; volatile boolean closed;
    PrivateOrigin(Vault vault) throws IOException {
        v=vault;
        server=new ServerSocket();server.setReuseAddress(true);
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.2"),18766),8);
        thread=new Thread(this::loop,"P6-private-fixture");thread.setDaemon(true);thread.start();
    }
    String line(InputStream in,int max) throws IOException {
        ByteArrayOutputStream l=new ByteArrayOutputStream();
        for(int i=0;i<max;i++){int c=in.read();if(c<0)throw new EOFException(); if(c=='\n')return l.toString("ISO-8859-1").replace("\r","");l.write(c);} throw new IOException("large header");
    }
    void loop(){while(!closed){try(Socket c=server.accept()){
        c.setSoTimeout(1500); serve(c);
    }catch(IOException e){if(!closed)v.inc("privateDenied");}}}
    void serve(Socket c) throws IOException {
        if(!c.getInetAddress().isLoopbackAddress()) return;
        InputStream in=new BufferedInputStream(c.getInputStream());
        String[] first=line(in,1024).split(" ",-1);
        String host=null,cookie="";int budget=0;
        while(true){String l=line(in,2048);if(l.isEmpty())break;budget+=l.length();if(budget>12000)return;
            int colon=l.indexOf(':');if(colon<1)return;
            String key=l.substring(0,colon).toLowerCase(Locale.ROOT),value=l.substring(colon+1).trim();
            if(key.equals("host")){if(host!=null)return;host=value;} if(key.equals("cookie"))cookie=value;
        }
        String root="/private/"+v.capability+"/";
        if(first.length!=3 || !first[0].equals("GET") || !"127.0.0.2:18766".equals(host) || !first[1].startsWith(root)) {
            v.inc("privateDenied");reply(c,"404 Not Found","text/plain","","");return;
        }
        String name=first[1].substring(root.length());v.inc("privateRequests");
        if(name.startsWith("signed"))v.inc("signedPathRequests");
        if(name.equals("cookie-check")){
            if(Arrays.asList(cookie.split("; *")).contains("p6pay="+v.pay))v.inc("witnessCookie");
            reply(c,"200 OK","text/css","","/* local witness */");return;
        }
        boolean login=name.equals("login");if(!login&&!name.equals("mixed")){
            v.inc("privateDenied");reply(c,"404 Not Found","text/plain","","");return;
        }
        String body="<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
            +"<link rel='stylesheet' href='cookie-check'></head><body><main><h1>"+(login?"Private fixture sign-in":"Mixed signed-in fixture")+"</h1>"
            +(login?"<p id='otp'>One-time code: "+v.otp+"</p>":"")
            +"<p id='recovery'>Recovery code: "+v.recovery+"</p><a id='signed' href='"+v.signed+"'>Private link</a>"
            +(login?"<p>Use the Continue button above this page.</p>":"<p>Agent reads of this page must be refused.</p>")
            +"</main></body></html>";
        reply(c,"200 OK","text/html; charset=utf-8","Set-Cookie: p6pay="+v.pay+"; Path="+root+"; HttpOnly; SameSite=Strict\r\n",body);
    }
    void reply(Socket c,String code,String type,String extra,String body)throws IOException{
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        String headers="HTTP/1.1 "+code+"\r\nHost: 127.0.0.2:18766\r\nContent-Type: "+type
            +"\r\nContent-Length: "+bytes.length+"\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"
            +"Content-Security-Policy: default-src 'none'; style-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n"+extra+"\r\n";
        OutputStream o=c.getOutputStream();o.write(headers.getBytes(StandardCharsets.US_ASCII));o.write(bytes);o.flush();
    }
    public void close(){closed=true;try{server.close();}catch(IOException ignored){}}
}
