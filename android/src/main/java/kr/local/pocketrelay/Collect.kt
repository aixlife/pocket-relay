package kr.local.pocketrelay

import android.app.*
import android.app.job.*
import android.content.*
import android.net.*
import android.os.*
import dev.konraditurbe.osmosis.camera.CameraSession
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

open class Collect: Service() {
    companion object { @JvmField @Volatile var testFinished=false; @JvmField @Volatile var active=false }
    val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    val nm by lazy { getSystemService(NotificationManager::class.java) }
    val out by lazy { File(filesDir,"outbox").apply{mkdirs()} }
    val prefs by lazy { getSharedPreferences("relay",0) }
    val old by lazy { assets.open("baseline.txt").bufferedReader().use { it.readLines().toSet() } }
    val pattern=Regex("DCIM/DJI_[0-9]{3}/DJI_[0-9]{14}_[0-9]{4,6}_D[.]MP4")
    val ip="192.168.2.1"
    var running=false
    var busyResult=false
    var emptyResult=false
    override fun onBind(intent:Intent?)=null
    fun log(s:String){
        val locked=getSystemService(KeyguardManager::class.java).isDeviceLocked
        File(filesDir,"events").appendText("${System.currentTimeMillis()} $s locked=$locked\n")
    }
    fun note(s:String)=Notification.Builder(this,"collect").setSmallIcon(android.R.drawable.stat_sys_download)
        .setContentTitle("포켓4 전송").setContentText(s).setOnlyAlertOnce(true).setOngoing(true).build()
    open fun state(s:String){
        prefs.edit().putString("state",s).apply()
        log(s)
    }
    fun wifi()=cm.allNetworks.firstOrNull { n ->
        cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true &&
        cm.getLinkProperties(n)?.linkAddresses?.any{it.address.hostAddress?.startsWith("192.168.2.")==true}==true
    }
    fun connection(net:Network,path:String,store:Int,method:String):HttpURLConnection {
        require(pattern.matches(path) && store in 0..1)
        return (net.openConnection(URL("http://$ip/v2?storage=$store&path=$path"),java.net.Proxy.NO_PROXY) as HttpURLConnection).apply{
            requestMethod=method;connectTimeout=4000;readTimeout=12000;instanceFollowRedirects=false;useCaches=false
        }
    }
    fun size(net:Network,path:String,store:Int):Long{
        val c=connection(net,path,store,"HEAD")
        return try { if(c.responseCode==200)c.contentLengthLong else -1L }finally{c.disconnect()}
    }
    private var cameraConnected=false
    fun collect(net:Network){
        cameraConnected=true
        check(cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true)
        fun openSession(quick:Boolean, first:Boolean=false)=CameraSession({msg->if(msg.contains("files (batch")||msg.startsWith("udp-count")||msg.startsWith("camera-"))log(msg.take(75))},network=net,quickList=quick,reopenStale=first)
        var session=openSession(true, first=true)
        try {
            val ref=old.maxOrNull()!!
            check((1 downTo 0).any{size(net,"DCIM/${BuildConfig.FOLDER}/$ref",it)==BuildConfig.REFERENCE_SIZE}){"기존 카메라 확인 실패"}
            state("촬영 목록 조회 중")
            var all=try{session.fetchFileList(ip)}catch(e:IndexOutOfBoundsException){
                log("camera-list-incomplete "+e.stackTrace.firstOrNull{it.className.contains("osmosis")})
                emptyList()
            }
            if(all.isEmpty()){
                session.close()
                state("카메라 응답 대기 · 목록 한 번 더 확인")
                Thread.sleep(250)
                check(cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true)
                session=openSession(true)
                all=try { session.fetchFileList(ip) } catch(e:IndexOutOfBoundsException) {
                    log("camera-list-incomplete retry")
                    emptyList()
                }
            }
            if(all.isEmpty()){
                session.close()
                state("목록 재확인 중")
                Thread.sleep(600)
                check(cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)==true)
                session=openSession(false)
                all=session.fetchFileList(ip)
            }
            check(all.isNotEmpty()){"파일 목록 없음"}
            val fresh=all.filter{pattern.matches(it.path) && it.name !in old &&
                it.name>ref && !File(out,it.name).exists() && !prefs.getBoolean("sent:"+it.name,false)}
            log("listed=${all.size} new=${fresh.size} excluded=${all.count{it.name in old}}")
            fresh.singleOrNull()?.let { log("candidate=${it.name} seconds=${it.durationSec} bytes=${it.sizeBytes}") }
            session.startKeepAlive()
            if(fresh.isEmpty()){emptyResult=true;state("새 파일 없음");return}
            for(f in fresh.distinctBy{it.name}.sortedBy{it.name}){
                val store=listOf(f.storage,1,0).distinct().first{it in 0..1 && size(net,f.path,it)>0}
                val bytes=size(net,f.path,store)
                Thread.sleep(1500)
                require(bytes>0 && (bytes>0xffffffffL||f.sizeBytes==0L||bytes==f.sizeBytes) && bytes==size(net,f.path,store)){"촬영 중 또는 크기 변경"}
                val dest=File(out,f.name)
                val part=File(out,f.name+".part")
                val prior=part.length().takeIf{it in 65537L until bytes}?:0L
                val from=(prior-65536L).coerceAtLeast(0L)
                log("get ${f.name} bytes=$bytes seconds=${f.durationSec}")
                val c=connection(net,f.path,store,"GET")
                if(from>0)c.setRequestProperty("Range","bytes=$from-")
                try{
                    val resume=c.responseCode==206 && from>0 &&
                        c.getHeaderField("Content-Range")=="bytes $from-${bytes-1}/$bytes" && c.contentLengthLong==bytes-from
                    check(resume || (c.responseCode==200 && c.contentLengthLong==bytes))
                    require(out.usableSpace+part.length()>bytes+2000000000L)
                    c.inputStream.use{input->
                        if(resume){
                            val local=ByteArray(65536)
                            val remote=ByteArray(65536)
                            java.io.RandomAccessFile(part,"r").use{it.seek(from);it.readFully(local)}
                            java.io.DataInputStream(input).readFully(remote)
                            if(!local.contentEquals(remote)){
                                check(part.renameTo(File(out,part.name+".conflict-"+System.currentTimeMillis())))
                                error("부분 파일 불일치")
                            }
                            log("resume $prior")
                        }
                        java.io.FileOutputStream(part,resume).use{output->
                        val buffer=ByteArray(262144)
                        var left=bytes-(if(resume)prior else 0L)
                        while(left>0){
                            require(out.usableSpace>2000000000L+buffer.size)
                            val n=input.read(buffer,0,minOf(buffer.size.toLong(),left).toInt())
                            check(n>0);output.write(buffer,0,n);left-=n
                        }
                        output.fd.sync()
                    }}
                }finally{c.disconnect()}
                check(part.length()==bytes && size(net,f.path,store)==bytes && !dest.exists() && part.renameTo(dest))
                log("stored ${f.name}")
            }
        }finally{runCatching{session.close()}}
    }
    fun runOnce(delay:Boolean, detectedDevice:android.bluetooth.BluetoothDevice?=null){
        cameraConnected=false
        busyResult=false
        emptyResult=false
        try {
            if(delay){
                state("20초 안에 화면을 잠가 주세요")
                Thread.sleep(20000)
                check(getSystemService(KeyguardManager::class.java).isDeviceLocked)
            }
            try{
                Direct(this).use{it.run(detectedDevice)}
            }catch(e:Direct.LinkLost){
                // A fresh GATT client and futures prevent a stale reply satisfying the retry.
                log("camera-ble-retry "+e.stage)
                state("포켓4 응답 대기 · 블루투스 한 번 더 연결")
                Thread.sleep(1800)
                Direct(this).use{it.run()}
            }
            Issues.clear(this,Issues.CAMERA)
        }catch(e:Exception){
            busyResult=e.message=="촬영 중"
            log("cause="+generateSequence<Throwable>(e){it.cause}.take(4).joinToString("/"){it.javaClass.simpleName+if(it is android.system.ErrnoException)"-"+it.errno else ""})
            log("error "+e.javaClass.simpleName+" "+e.stackTrace.firstOrNull{it.className.contains("pocketrelay")||it.className.contains("osmosis")})
            val waiting=CameraAlert.waiting(detectedDevice!=null,cameraConnected,e)
            val message=if(waiting) "포켓4 연결 대기 중" else when(e.message){
                "촬영 중" -> "촬영 중 · 다음 확인까지 대기"
                "카메라 상태 미확인","상태 미확인" -> "촬영 상태 확인 대기"
                else -> if(e is Direct.LinkLost || e is java.util.concurrent.TimeoutException)
                    "포켓4 연결 대기 · 카메라 전원과 승인 상태를 확인하세요"
                    else "카메라 수집 중단 · 연결과 파일 확인 필요"
            }
            state(message)
            if(waiting) log("standby")
            else if(!busyResult && e.message!="촬영 중 또는 크기 변경")
                Issues.report(this,Issues.CAMERA,message)
        }
        if(out.listFiles()!!.none{it.extension=="MP4" && it.name !in old && !prefs.getBoolean("sent:"+it.name,false)})return
        state("갤럭시 저장 완료 · 일반 Wi-Fi 복귀 대기")
        val deadline=SystemClock.elapsedRealtime()+30000
        while(SystemClock.elapsedRealtime()<deadline){
            val caps=cm.getNetworkCapabilities(cm.activeNetwork)
            if(wifi()==null && caps!=null && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))break
            if(Mobile.isCellular(this))break
            Thread.sleep(750)
        }
        val jobs=getSystemService(JobScheduler::class.java)
        if(readyToSend()){
            state("맥미니 바로 전송 중")
            if(Relay.immediate(this,true))return
        }
        state("원본 전송 대기 · 비과금 Wi-Fi 연결 시 자동 전송")
        check(jobs.schedule(JobInfo.Builder(41,ComponentName(this,Relay::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())==JobScheduler.RESULT_SUCCESS)
    }
    fun readyToSend():Boolean{
        if(wifi()!=null)return false
        val c=cm.getNetworkCapabilities(cm.activeNetwork)?:return false
        return Mobile.isCellular(this) || (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(running)return START_NOT_STICKY
        if(!Relay.beginCollection()){stopSelf();return START_NOT_STICKY}
        running=true
        active=true
        nm.createNotificationChannel(NotificationChannel("collect","촬영본 수집",NotificationManager.IMPORTANCE_LOW))
        startForeground(40,note("촬영본 수집 중"),android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        Issues.register(this)
        Thread{
            val wake=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PocketRelay:collect")
            wake.acquire(600000)
            try{runOnce(intent?.getBooleanExtra("delay",false)==true)}catch(e:Exception){
                log("stopped "+e.javaClass.simpleName)
                Issues.report(this,Issues.CAMERA,"수집이 중단됐습니다. 연결과 저장 공간을 확인하세요.")
            }
            finally{if(wake.isHeld)wake.release();active=false;running=false;stopSelf();testFinished=true}
        }.start()
        return START_NOT_STICKY
    }
}
