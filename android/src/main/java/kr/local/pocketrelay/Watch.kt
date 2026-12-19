package kr.local.pocketrelay

import android.app.*
import android.app.job.*
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.*
import android.os.*
import java.io.File

class Restore:BroadcastReceiver(){
    override fun onReceive(c:Context,i:Intent){
        if(i.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED))return
        val settings=c.getSharedPreferences("relay",0)
        if(settings.getBoolean("auto",false))
            runCatching{c.startForegroundService(Intent(c,Watch::class.java))}
    }
}

class Watch:Collect(){
    val handler=Handler(Looper.getMainLooper())
    val jobs by lazy{getSystemService(JobScheduler::class.java)}
    val baseline by lazy{assets.open("baseline.txt").bufferedReader().use{it.readLines().toSet()}}
    var scanner:BluetoothLeScanner?=null
    @Volatile var detected=false
    var watching=false
    @Volatile var next=0L
    var emptyChecks=0
    override fun state(s:String){
        prefs.edit().putString("state",s).apply()
        log(s)
    }
    fun watchNote(s:String):Notification{
        val open=PendingIntent.getActivity(this,1,Intent(this,Main::class.java),PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,"watch").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("포켓4 자동 수집").setContentText(s)
            .setContentIntent(open).setOnlyAlertOnce(true).setOngoing(true).build()
    }
    fun collectDetected(device:android.bluetooth.BluetoothDevice){
        if(!Relay.beginCollection())return
        val wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketRelay:auto")
        Thread{
            try{
                wake.acquire(1800000)
                record("started")
                runOnce(false,device)
            }catch(e:Exception){
                record("failed "+e.javaClass.simpleName)
                Issues.report(this,Issues.CAMERA,"자동 수집이 중단됐습니다. 앱에서 연결 상태를 확인하세요.")
            }
            finally{
                emptyChecks=if(emptyResult)(emptyChecks+1).coerceAtMost(3) else 0
                val cooldown=when {
                    busyResult -> 6000L
                    emptyChecks>=3 -> 90000L
                    emptyChecks==2 -> 35000L
                    emptyChecks==1 -> 12000L
                    else -> 12000L
                }
                next=SystemClock.elapsedRealtime()+cooldown
                record("cooldown "+cooldown)
                Collect.active=false
                if(wake.isHeld)wake.release()
                if(!watching || !enabled())nm.cancel(42)
            }
        }.start()
    }
    var trialUntil=0L
    fun enabled()=prefs.getBoolean("auto",false)||SystemClock.elapsedRealtime()<trialUntil
    fun record(s:String){
        runCatching{File(filesDir,"events").appendText("${System.currentTimeMillis()} watch $s locked=${getSystemService(KeyguardManager::class.java).isDeviceLocked}\n")}
    }
    fun stopScan(){
        runCatching{scanner?.stopScan(callback)}
        scanner=null
    }
    val callback=object:ScanCallback(){
        override fun onScanFailed(code:Int){
            scanner=null;record("scan-error $code")
            if(watching && enabled())Issues.report(this@Watch,Issues.SCAN,"카메라 검색 실패 · 블루투스와 주변 기기 권한을 확인하세요.")
        }
        override fun onScanResult(type:Int,result:ScanResult){
            if(!enabled()||scanner==null||detected||result.scanRecord?.deviceName!=BuildConfig.CAMERA)return
            detected=true
            Issues.clear(this@Watch,Issues.SCAN)
            stopScan()
            record("detected")
            try{
                if(enabled() && !Collect.active && !Relay.sending)collectDetected(result.device)
            }finally{detected=false}
        }
    }
    var retryAt=0L
    fun flushPending(){
        if(!watching || !enabled() || Collect.active || Relay.sending || !readyToSend())return
        val mobile=Mobile.isCellular(this)
        val pending=out.listFiles()?.any{it.extension=="MP4" && it.name !in baseline &&
            !prefs.getBoolean("sent:"+it.name,false) && (!mobile || !prefs.getBoolean("preview:"+it.name,false))}==true
        if(!pending || SystemClock.elapsedRealtime()<retryAt)return
        retryAt=SystemClock.elapsedRealtime()+60000
        Thread{
            val wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketRelay:queue")
            try{
                wake.acquire(1800000)
                Relay.immediate(this,false)
            }finally{if(wake.isHeld)wake.release()}
        }.start()
    }
    private val networkListener=object:android.net.ConnectivityManager.NetworkCallback(){
        override fun onCapabilitiesChanged(network:android.net.Network,c:android.net.NetworkCapabilities){
            handler.post{flushPending()}
        }
    }
    fun poll(){
        if(!enabled()){stopSelf();return}
        handler.postDelayed({poll()},5000)
        if(Collect.active||Relay.sending||detected)return
        val pending=File(filesDir,"outbox").listFiles()?.any{
            it.extension=="MP4" && it.name !in baseline && !prefs.getBoolean("sent:"+it.name,false)
        }==true
        if(pending && jobs.getPendingJob(41)==null && System.currentTimeMillis()>=prefs.getLong("retryAfter",0)){
            jobs.schedule(JobInfo.Builder(41,ComponentName(this,Relay::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())
            prefs.edit().putLong("retryAfter",System.currentTimeMillis()+900000).apply()
        }
        if(pending)flushPending()
        if(SystemClock.elapsedRealtime()<next)return
        runCatching{
            val adapter=getSystemService(BluetoothManager::class.java).adapter
            if(!adapter.isEnabled){
                if(scanner!=null)stopScan()
                if(!bluetoothOff)Issues.clear(this,Issues.SCAN)
                bluetoothOff=true
                return
            }
            if(bluetoothOff){Issues.clear(this,Issues.SCAN);bluetoothOff=false}
            if(scanner==null){
                scanner=adapter.bluetoothLeScanner
                scanner?.startScan(listOf(ScanFilter.Builder().setDeviceName(BuildConfig.CAMERA).build()),
                    ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build(),callback)
            }
        }.onFailure{
            stopScan();record("scan "+it.javaClass.simpleName)
            Issues.report(this,Issues.SCAN,"카메라 검색 실패 · 블루투스와 주변 기기 권한을 확인하세요.")
        }
    }
    private var bluetoothOff=false
    override fun onStartCommand(i:Intent?,flags:Int,id:Int):Int{
        if(i?.getBooleanExtra("trial",false)==true){
            trialUntil=SystemClock.elapsedRealtime()+720000
            handler.postDelayed({if(!enabled())stopSelf()},720000)
        }
        if(!enabled()){stopSelf();return START_NOT_STICKY}
        val nm=getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("watch","자동 수집",NotificationManager.IMPORTANCE_LOW))
        startForeground(42,watchNote("눌러서 상태 확인"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        Issues.register(this)
        runCatching {
            if(nm.activeNotifications.any { it.id==Issues.CAMERA &&
                it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.startsWith("포켓4 연결 대기")==true })
                Issues.clear(this,Issues.CAMERA)
        }
        if(!watching){watching=true;record("armed");cm.registerDefaultNetworkCallback(networkListener);poll()}
        return START_STICKY
    }
    override fun onDestroy(){
        watching=false
        Issues.clear(this,Issues.SCAN)
        runCatching{cm.unregisterNetworkCallback(networkListener)}
        handler.removeCallbacksAndMessages(null)
        stopScan()
        record("stopped")
        super.onDestroy()
    }
}
