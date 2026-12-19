package kr.local.pocketrelay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.widget.Toast;
import java.io.*;
import java.util.*;

final class Mobile {
    private static final String PROVIDER="kr.local.pocketupload";
    private static final String ORIGINAL="DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4";
    private static final int LIMIT=256*1024;
    private static SharedPreferences prefs(Context c){return c.getSharedPreferences("relay",0);}
    private static void state(Context c,String message){
        prefs(c).edit().putString("state",message).apply();
    }
    static boolean isCellular(Context c){
        ConnectivityManager cm=c.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n=cm.getNetworkCapabilities(cm.getActiveNetwork());
        return n!=null && n.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            && !n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
    private static void send(Context c,File f,String remote,boolean preview,long size) throws IOException {
        PackageManager pm=c.getPackageManager();
        ProviderInfo provider=pm.resolveContentProvider(PROVIDER,0);
        if(provider==null || !PROVIDER.equals(provider.packageName)
            || pm.checkSignatures(PROVIDER,c.getPackageName())!=PackageManager.SIGNATURE_MATCH)
            throw new SecurityException();
        if(!isCellular(c) || size<=0 || (preview && size>LIMIT))throw new IOException();
        try(ParcelFileDescriptor fd=ParcelFileDescriptor.open(f,ParcelFileDescriptor.MODE_READ_ONLY)){
            if(fd.getStatSize()!=size)throw new IOException();
            Bundle data=new Bundle();
            data.putParcelable("file",fd);
            if(!preview)data.putLong("approvedSize",size);
            Bundle reply=c.getContentResolver().call(Uri.parse("content://"+PROVIDER),
                preview?"preview":"cellularOnce",remote,data);
            if(reply==null || !reply.getBoolean("ok"))throw new IOException();
        }
    }
    static boolean preview(Context c,File original){
        String name=original.getName();
        if(!name.matches(ORIGINAL))return false;
        String key="preview:"+name;
        if(prefs(c).getBoolean(key,false))return true;
        if(!isCellular(c)||prefs(c).getBoolean("sent:"+name,false))return false;
        File temp=null;
        try{
            temp=File.createTempFile("thumb-",".jpg",c.getCacheDir());
            try(MediaMetadataRetriever r=new MediaMetadataRetriever();
                FileOutputStream out=new FileOutputStream(temp)){
                r.setDataSource(original.getAbsolutePath());
                Bitmap frame=r.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,640,640);
                if(frame==null)throw new IOException();
                try{
                    if(!frame.compress(Bitmap.CompressFormat.JPEG,72,out))throw new IOException();
                }finally{frame.recycle();}
            }
            String jpg="PREVIEW_"+name.substring(4,name.length()-6)+".jpg";
            send(c,temp,jpg,true,temp.length());
            return prefs(c).edit().putBoolean(key,true).commit();
        }catch(Exception e){return false;}
        finally{if(temp!=null)temp.delete();}
    }
    private static boolean pending(Context c,File f,Set<String> old){
        return f.isFile() && f.length()>0 && f.getName().matches(ORIGINAL)
            && !old.contains(f.getName()) && !prefs(c).getBoolean("sent:"+f.getName(),false);
    }
    static void choose(Activity a){
        Set<String> old=new HashSet<>();
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(a.getAssets().open("baseline.txt")))){
            String line;
            while((line=reader.readLine())!=null)old.add(line);
        }catch(IOException e){Toast.makeText(a,"기존 목록을 확인할 수 없습니다.",Toast.LENGTH_LONG).show();return;}
        File[] list=new File(a.getFilesDir(),"outbox").listFiles(f->pending(a,f,old));
        if(list==null||list.length==0){
            Toast.makeText(a,"전송을 기다리는 원본이 없습니다.",Toast.LENGTH_SHORT).show();return;
        }
        Arrays.sort(list,Comparator.reverseOrder());
        String[] labels=new String[list.length];
        long[] sizes=new long[list.length];
        for(int i=0;i<list.length;i++){
            sizes[i]=list[i].length();
            labels[i]=list[i].getName()+"\n"+android.text.format.Formatter.formatFileSize(a,sizes[i]);
        }
        new AlertDialog.Builder(a).setTitle("모바일로 보낼 원본 한 개")
            .setItems(labels,(d,i)->new AlertDialog.Builder(a).setTitle("이번 한 번만 전송할까요?")
                .setMessage(labels[i]+"\n\n5G 또는 LTE 데이터를 사용해 요금이 발생할 수 있습니다. 전송이 끝나거나 중단되면 원본은 다시 일반 Wi-Fi에서만 보냅니다.")
                .setNegativeButton("취소",null)
                .setPositiveButton("한 번 보내기",(dialog,which)->once(a.getApplicationContext(),list[i],sizes[i],old))
                .show()).setNegativeButton("취소",null).show();
    }
    private static void once(Context c,File source,long size,Set<String> old){
        if(!isCellular(c)){Toast.makeText(c,"모바일 데이터와 Tailscale 연결을 확인해 주세요.",Toast.LENGTH_LONG).show();return;}
        if(!Relay.claim()){Toast.makeText(c,"현재 수집이나 전송이 끝난 뒤 다시 선택해 주세요.",Toast.LENGTH_LONG).show();return;}
        new Thread(()->{
            PowerManager.WakeLock lock=c.getSystemService(PowerManager.class)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketRelay:one");
            try{
                if(!pending(c,source,old)||source.length()!=size){state(c,"전송 목록이 바뀌었습니다. 다시 확인해 주세요.");return;}
                lock.acquire(30*60*1000L);
                state(c,"모바일로 한 번 전송 중 · "+source.getName());
                send(c,source,source.getName(),false,size);
                prefs(c).edit().putBoolean("sent:"+source.getName(),true).commit();
                state(c,"맥미니 원본 확인 완료 · 이후 원본은 Wi-Fi 전용");
                File[] remaining=new File(c.getFilesDir(),"outbox").listFiles();
                if(remaining!=null && Arrays.stream(remaining).noneMatch(f->pending(c,f,old))){
                    Issues.clear(c,Issues.UPLOAD);
                    Issues.clear(c,Issues.PREVIEW);
                }
            }catch(Exception e){
                state(c,"모바일 전송 중단 · 다음 전송은 Wi-Fi 전용");
                Issues.report(c,Issues.UPLOAD,"모바일 전송 실패 · 원본은 Wi-Fi 연결 후 다시 전송합니다.");
            }
            finally{Relay.release();if(lock.isHeld())lock.release();}
        },"mobile-once").start();
    }
}
