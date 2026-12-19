package kr.local.pocketrelay;
import android.app.job.*;
import android.net.*;
import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import static android.net.NetworkCapabilities.*;

public class Relay extends JobService {
    static volatile boolean sending;
    static synchronized boolean claim(){
        if(sending || Collect.active)return false;
        sending=true;
        return true;
    }
    static synchronized void release(){sending=false;}
    static synchronized boolean beginCollection(){
        if(sending || Collect.active)return false;
        Collect.active=true;
        return true;
    }
    static boolean immediate(android.content.Context context,boolean collecting){
        synchronized(Relay.class){
            if(sending || collecting!=Collect.active)return false;
            sending=true;
        }
        try{return new Worker(context).drain();}
        finally{release();}
    }
    static class Worker extends android.content.ContextWrapper {
    Worker(android.content.Context context){super(context);}
    volatile boolean stopped;
    void state(String s){getSharedPreferences("relay",0).edit().putString("state",s).apply();}
    void record(String stage){
        try(FileWriter log=new FileWriter(new File(getFilesDir(),"events"),true)){
            log.write(System.currentTimeMillis()+" "+stage+" locked="+getSystemService(android.app.KeyguardManager.class).isDeviceLocked()+"\n");
        }catch(IOException ignored){}
    }
    void transfer(File f) throws Exception {
        if(stopped)throw new IOException();
        String pkg="kr.local.pocketupload";
        android.content.pm.PackageManager pm=getPackageManager();
        android.content.pm.ProviderInfo info=pm.resolveContentProvider(pkg,0);
        if(info==null || !pkg.equals(info.packageName) ||
           pm.checkSignatures(pkg,getPackageName())!=android.content.pm.PackageManager.SIGNATURE_MATCH)
            throw new SecurityException();
        state("맥 미니 전송 및 원본 확인 중");
        try(android.os.ParcelFileDescriptor fd=android.os.ParcelFileDescriptor.open(f,android.os.ParcelFileDescriptor.MODE_READ_ONLY)){
            android.os.Bundle data=new android.os.Bundle();
            data.putParcelable("file",fd);
            android.os.Bundle result=getContentResolver().call(Uri.parse("content://"+pkg),"send",f.getName(),data);
            if(result==null||!result.getBoolean("ok")){
                record("upload-failed "+(result==null?"empty":result.getString("error")));
                throw new IOException();
            }
        }
    }
    boolean drain(){
            try{
                int count=0;
                boolean cellular=Mobile.isCellular(this);
                boolean deferred=false;
                boolean previewFailed=false;
                Set<String> old=new HashSet<>();
                try(BufferedReader b=new BufferedReader(new InputStreamReader(getAssets().open("baseline.txt")))){
                    String name;while((name=b.readLine())!=null)old.add(name);
                }
                File[] list=new File(getFilesDir(),"outbox").listFiles();
                if(list!=null)for(File f:list){
                    if(old.contains(f.getName())||getSharedPreferences("relay",0).getBoolean("sent:"+f.getName(),false))continue;
                    if(!f.isFile()||!f.getName().matches("DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4"))continue;
                    if(cellular){
                        deferred=true;
                        if(!stopped && !Mobile.preview(this,f))previewFailed=true;
                        continue;
                    }
                    if(stopped)return false;
                    record("upload "+f.getName());
                    for(int pass=0;;pass++){
                        try { transfer(f); break; }
                        catch(IOException e){
                            if(stopped||pass>=4)throw e;
                            int wait=2 << pass;
                            state("연결이 끊겨 "+wait+"초 후 이어 보냅니다.");
                            for(int i=0;i<wait&&!stopped;i++)Thread.sleep(1000);
                            if(stopped)return false;
                        }
                    }
                    getSharedPreferences("relay",0).edit().putBoolean("sent:"+f.getName(),true).commit();
                    record("verified "+f.getName());count++;
                }
                if(!stopped){
                    if(!deferred)Issues.clear(this,Issues.UPLOAD);
                    if(previewFailed)Issues.report(this,Issues.PREVIEW,"미리보기 전송 실패 · 수신기와 모바일 연결을 확인하세요.");
                    else Issues.clear(this,Issues.PREVIEW);
                }
                if(deferred)state("원본은 Wi-Fi 대기 중 · 앱에서 한 편만 모바일 전송 가능");
                else if(count>0)state(count+"개 원본 확인 완료\n맥미니와 SHA-256 일치");
                return !deferred;
            }catch(Exception e){
                record("deferred "+e.getClass().getSimpleName());
                if(!stopped)Issues.report(this,Issues.UPLOAD,"원본 전송 실패 · Wi-Fi와 맥 수신기 연결을 확인하세요.");
                state("전송 대기 · Wi-Fi와 맥미니 연결 시 다시 시도합니다.");
                return false;
            }
    }
    }
    volatile Worker current;
    public boolean onStartJob(JobParameters p){
        if(!claim()){
            new android.os.Handler(getMainLooper()).post(()->jobFinished(p,true));
            return true;
        }
        Worker worker=new Worker(this);
        current=worker;
        new Thread(()->{
            boolean done=false;
            try{done=worker.drain();}
            finally{
                release();
                if(!worker.stopped)jobFinished(p,!done);
            }
        }).start();
        return true;
    }
    public boolean onStopJob(JobParameters p){
        if(current!=null)current.stopped=true;
        return true;
    }
}
