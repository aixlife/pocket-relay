package kr.local.pocketrelay

import android.bluetooth.*
import android.bluetooth.le.*
import android.net.*
import android.net.wifi.WifiNetworkSpecifier
import dev.konraditurbe.osmosis.ble.GattClient
import dev.konraditurbe.osmosis.duml.DjiMessage
import dev.konraditurbe.osmosis.duml.OsmoCommands as C
import java.util.UUID
import java.util.concurrent.*

class Direct(val s:Collect):AutoCloseable,GattClient.Listener {
    class LinkLost(val stage:String):java.io.IOException(stage)
    @Volatile private var awaitingApproval=false
    @Volatile private var closed=false
    val name=BuildConfig.CAMERA
    val client=GattClient(s,this)
    val found=CompletableFuture<BluetoothDevice>()
    val ready=CompletableFuture<Unit>()
    val paired=CompletableFuture<Unit>()
    val ssid=CompletableFuture<String>()
    val pass=CompletableFuture<String>()
    val connected=CompletableFuture<Network>()
    val cb=object:ConnectivityManager.NetworkCallback(){
        override fun onAvailable(network:Network){connected.complete(network)}
        override fun onUnavailable(){connected.completeExceptionally(IllegalStateException())}
    }
    override fun onLog(s:String){}
    override fun onDisconnected(){
        // Once the Wi-Fi request starts, losing BLE is normal and must not abort it.
        for (reply in listOf(ready,paired,ssid,pass)) reply.completeExceptionally(LinkLost("disconnect"))
    }
    private fun <T> await(reply:CompletableFuture<T>,seconds:Long,stage:String):T {
        try {
            return reply.get(seconds,TimeUnit.SECONDS)
        } catch(e:TimeoutException) {
            // A visible pairing request is for the owner. Do not reissue it automatically.
            if(stage=="pair" && awaitingApproval) return reply.get(52,TimeUnit.SECONDS)
            throw LinkLost(stage)
        } catch(e:ExecutionException) {
            if(e.cause is LinkLost && !awaitingApproval)throw LinkLost(stage)
            throw e
        }
    }
    override fun onReady(gatt:GattClient){ready.complete(Unit)}
    override fun onNotification(sourceChar:UUID,raw:ByteArray,parsed:DjiMessage?){
        if(closed)return
        val m=parsed?:return
        val p=m.payload
        if(m.flags==0x40){
            val target=((m.target and 255) shl 8) or ((m.target shr 8) and 255)
            val body=if(m.cmdSet==0 && m.cmdId==0x81)C.APP_DEVICE_INFO else p
            client.writeCommand(DjiMessage(target,m.id,(m.type and 0xffff00) or 0xc0,body).encode())
        }
        if(m.cmdSet!=7)return
        when(m.cmdId){
            0x45->when(p.getOrNull(1)?.toInt()){
                1->paired.complete(Unit)
                2->{awaitingApproval=true;s.state("포켓4 화면에서 연결을 승인하세요")}
            }
            0x46->paired.complete(Unit)
            7,14->if(paired.isDone && p.size>=2 && p[0].toInt()==0){
                val n=p[1].toInt() and 255
                if(n in 1..p.size-2)(if(m.cmdId==7)ssid else pass).complete(String(p,2,n,Charsets.US_ASCII))
            }
        }
    }
    private fun send(frame:ByteArray){
        for(wait in longArrayOf(0,160,350,700)){
            if(wait>0)Thread.sleep(wait)
            if(client.writeCommand(frame))return
        }
        error("블루투스 전송 대기 초과")
    }
    fun run(detectedDevice:BluetoothDevice?=null){
        val device=detectedDevice ?: scanDevice()
        connectCamera(device)
    }
    private fun scanDevice():BluetoothDevice{
        s.state("포켓4 블루투스 검색 중")
        val scanner=s.getSystemService(BluetoothManager::class.java).adapter.bluetoothLeScanner
        val scan=object:ScanCallback(){
            override fun onScanResult(callbackType:Int,result:ScanResult){
                if(result.scanRecord?.deviceName==name)found.complete(result.device)
            }
            override fun onScanFailed(errorCode:Int){found.completeExceptionally(IllegalStateException())}
        }
        scanner.startScan(listOf(ScanFilter.Builder().setDeviceName(name).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),scan)
        return try{found.get(40,TimeUnit.SECONDS)}finally{scanner.stopScan(scan)}
    }
    private fun connectCamera(device:BluetoothDevice){
        s.state("포켓4 연결 중")
        client.connect(device)
        await(ready,15,"ready")
        val id=s.prefs.getString("install",null)?:UUID.randomUUID().toString().replace("-","").also{
            check(s.prefs.edit().putString("install",it).commit())
        }
        Thread.sleep(100)
        send(C.sessionPing(C.SESSION_WAKE))
        Thread.sleep(70)
        send(C.setPairingPin("osmo",identifier=id))
        await(paired,8,"pair")
        s.state("포켓4 승인 확인")
        Thread.sleep(120)
        send(C.session5310())
        Thread.sleep(180)
        send(C.wifiQuery(7,id=0x8007))
        check(await(ssid,8,"ssid")==name)
        Thread.sleep(100)
        send(C.wifiQuery(14,id=0x800e))
        val key=await(pass,8,"wifi-key")
        fun builder()=WifiNetworkSpecifier.Builder().setSsid(name).setWpa2Passphrase(key)
        val freq=s.prefs.getInt("cameraFrequency",0)
        val spec=if(android.os.Build.VERSION.SDK_INT>=34 && freq>0) {
            s.prefs.edit().remove("cameraFrequency").apply()
            runCatching{builder().setPreferredChannelsFrequenciesMhz(intArrayOf(freq)).build()}
                .onSuccess{s.log("camera-channel-hint")}.getOrElse{builder().build()}
        } else builder().build()
        val request=NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        s.state("갤럭시에서 포켓4 Wi-Fi 연결을 승인하세요")
        s.cm.requestNetwork(request,cb,90000)
        val net=connected.get(95,TimeUnit.SECONDS)
        s.log("camera-connected")
        val wifi=s.cm.getNetworkCapabilities(net)?.transportInfo as? android.net.wifi.WifiInfo
        Thread.sleep(150)
        s.collect(net)
        if(wifi!=null && wifi.frequency>0)s.prefs.edit().putInt("cameraFrequency",wifi.frequency).apply()
    }
    override fun close(){
        closed=true
        runCatching{s.cm.unregisterNetworkCallback(cb)}
        runCatching{client.disconnect()}
        client.close()
    }
}
