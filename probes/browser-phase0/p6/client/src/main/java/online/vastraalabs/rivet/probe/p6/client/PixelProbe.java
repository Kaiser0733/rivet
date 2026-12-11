package online.vastraalabs.rivet.probe.p6.client;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

/** Runs as adb shell on the phone, with screencap piped into stdin. No pixels leave the process. */
public final class PixelProbe {
    public static void main(String[] args) {
        Bitmap bitmap=null;
        try {
            BitmapFactory.Options op=new BitmapFactory.Options();
            op.inPreferredConfig=Bitmap.Config.ARGB_8888;
            bitmap=BitmapFactory.decodeStream(System.in,null,op);
            if(bitmap==null || bitmap.getWidth()<120 || bitmap.getHeight()<160){
                System.out.println("NO_IMAGE");return;
            }
            int w=bitmap.getWidth(),h=bitmap.getHeight(),dark=0,pink=0,blue=0,n=0;
            for(int y=h/4;y<3*h/4;y+=9)for(int x=w/4;x<3*w/4;x+=9){
                int p=bitmap.getPixel(x,y)&0xffffff;
                if(((p>>16)&255)<8 && ((p>>8)&255)<8 && (p&255)<8)dark++;
                if(p==0xe260a1)pink++;
                if(p==0x116378)blue++;
                n++;
            }
            if(n>80 && pink>n/5 && blue>n/5)System.out.println("CONTROL_VISIBLE");
            else if(n>80 && dark==n)System.out.println("BLACK_CENTER");
            else System.out.println("OTHER_PIXELS");
        } catch(RuntimeException err){ System.out.println("CHECK_UNAVAILABLE"); }
        finally { if(bitmap!=null)bitmap.recycle(); }
    }
}
