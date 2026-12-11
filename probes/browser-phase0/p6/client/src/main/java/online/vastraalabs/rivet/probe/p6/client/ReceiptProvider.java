package online.vastraalabs.rivet.probe.p6.client;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import org.json.JSONObject;

public final class ReceiptProvider extends ContentProvider {
    private static JSONObject pending;
    private static long until;
    static synchronized JSONObject takeSetup(){
        JSONObject v=pending;pending=null;
        return SystemClock.elapsedRealtime()<=until?v:null;
    }
    @Override public ParcelFileDescriptor openFile(Uri u,String mode) throws FileNotFoundException{
        if(!"/bootstrap".equals(u.getPath()) || !"w".equals(mode))throw new FileNotFoundException();
        try{
            ParcelFileDescriptor[] pair=ParcelFileDescriptor.createPipe();
            Thread t=new Thread(()->{
                try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(pair[0])){
                    ByteArrayOutputStream b=new ByteArrayOutputStream();
                    byte[] chunk=new byte[512];int n;
                    while((n=in.read(chunk))!=-1){if(b.size()+n>512)return;b.write(chunk,0,n);}
                    JSONObject cfg=new JSONObject(b.toString("UTF-8"));
                    if(cfg.length()!=3 || !cfg.getString("run").matches("[0-9a-f]{16}")
                        || !cfg.getString("key").matches("[0-9a-f]{32}") || !cfg.getString("trial").matches("[AB]"))return;
                    synchronized(ReceiptProvider.class){ pending=cfg;until=SystemClock.elapsedRealtime()+15000; }
                }catch(Exception ignored){}
            },"p6-bootstrap");t.start();
            return pair[1];
        }catch(java.io.IOException fail){throw new FileNotFoundException();}
    }
    static String read(Context ctx) {
        return ctx.getSharedPreferences("redacted", 0).getString("receipt","No attempt recorded.");
    }
    @Override public boolean onCreate(){ return true; }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
        if (!"/report".equals(uri.getPath()) || selection != null || args != null) throw new IllegalArgumentException();
        MatrixCursor c = new MatrixCursor(new String[]{"receipt"});
        c.addRow(new Object[]{read(getContext())});
        return c;
    }
    @Override public String getType(Uri uri){ return "vnd.android.cursor.item/p6-receipt"; }
    @Override public Uri insert(Uri u,ContentValues v){ throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u,String s,String[] a){ throw new UnsupportedOperationException(); }
    @Override public int update(Uri u,ContentValues v,String s,String[] a){ throw new UnsupportedOperationException(); }
}
