package kr.local.pocketrelay;
import android.app.Activity;
import android.app.job.*;
import android.content.*;
import android.os.*;
import android.widget.*;
import android.graphics.Color;
import java.io.File;

public class Main extends Activity {
    boolean delayed;
    String[] perms={"android.permission.BLUETOOTH_SCAN","android.permission.BLUETOOTH_CONNECT","android.permission.NEARBY_WIFI_DEVICES"};
    void begin(boolean delay){
        delayed=delay;
        for(String p:perms)if(checkSelfPermission(p)!=0){requestPermissions(perms,12);return;}
        startForegroundService(new Intent(this,Collect.class).putExtra("delay",delay));
    }
    public void onRequestPermissionsResult(int code,String[] p,int[] grants){
        super.onRequestPermissionsResult(code,p,grants);
        if(code!=12||grants.length!=perms.length)return;
        for(int g:grants)if(g!=0)return;
        begin(delayed);
    }
    TextView status;
    Handler clock=new Handler(Looper.getMainLooper());
    Runnable poll=new Runnable(){public void run(){
        status.setText(getSharedPreferences("relay",0).getString("state","시험 폴더 확인 중"));
        clock.postDelayed(this,800);
    }};
    void send(){
        JobScheduler scheduler=getSystemService(JobScheduler.class);
        if(scheduler.getPendingJob(41)!=null) return;
        getSharedPreferences("relay",0).edit().putString("state","Wi-Fi와 비공개 연결 대기 중").apply();
        scheduler.schedule(new JobInfo.Builder(41,new ComponentName(this,Relay.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setBackoffCriteria(30000,JobInfo.BACKOFF_POLICY_EXPONENTIAL).build());
    }
    public void onCreate(Bundle b){
        super.onCreate(b);
        LinearLayout panel=new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int dp=(int)getResources().getDisplayMetrics().density;
        panel.setPadding(24*dp,80*dp,24*dp,36*dp);
        panel.setBackgroundColor(Color.rgb(16,21,25));
        for(String s:new String[]{"POCKET  /  04","새 영상 가져오기","포켓4가 가까이 있으면 새 영상을 자동으로 가져옵니다. 맥미니 전송에는 Tailscale 연결이 필요합니다.\n\n원본은 비과금 Wi-Fi에서, 모바일에서는 미리보기 한 장만 자동으로 보냅니다. 사진 한 장은 최대 256KB입니다."}){
            TextView t=new TextView(this); t.setText(s);
            t.setTextSize(s.startsWith("새")?30:16);
            t.setTextColor(s.startsWith("POCKET")?0xff86edce:0xfff2f5f9);
            t.setPadding(0,0,0,20*dp);panel.addView(t);
        }
        status=new TextView(this);status.setTextSize(19);status.setTextColor(0xff86edce);
        status.setPadding(0,28*dp,0,32*dp);panel.addView(status);
        Switch automatic=new Switch(this);
        automatic.setText("자동 수집 · 재부팅 후 복원");
        automatic.setChecked(getSharedPreferences("relay",0).getBoolean("auto",false));
        automatic.setOnCheckedChangeListener((v,on)->{
            if(on) for(String p:perms)if(checkSelfPermission(p)!=0){
                v.setChecked(false);Toast.makeText(this,"먼저 수동 수집으로 기기 권한을 허용해 주세요.",Toast.LENGTH_LONG).show();return;
            }
            getSharedPreferences("relay",0).edit().putBoolean("auto",on).commit();
            Intent watch=new Intent(this,Watch.class);
            if(on){
                startForegroundService(watch);
                if(Build.VERSION.SDK_INT>=33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0)
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},13);
            }else stopService(watch);
        });
        panel.addView(automatic);
        Button mobile=new Button(this);mobile.setText("5G·LTE로 원본 한 개 보내기");
        mobile.setOnClickListener(v->Mobile.choose(this));panel.addView(mobile);
        Button collect=new Button(this);collect.setText("새 영상 수집 시작");
        collect.setOnClickListener(v->begin(false));panel.addView(collect);
        Button wait=new Button(this);wait.setText("20초 후 잠금 연결 시험");
        wait.setOnClickListener(v->begin(true));panel.addView(wait);
        Button refresh=new Button(this);refresh.setText("미전송 영상 다시 보내기");
        refresh.setOnClickListener(v->send());panel.addView(refresh);
        ScrollView scroll=new ScrollView(this);
        scroll.setFillViewport(true);scroll.addView(panel);setContentView(scroll);
        new File(getFilesDir(),"outbox").mkdirs();
    }
    protected void onResume(){super.onResume();clock.post(poll);}
    protected void onPause(){clock.removeCallbacks(poll);super.onPause();}
}
