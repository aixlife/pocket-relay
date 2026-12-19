import Foundation
import CoreBluetooth
import CoreWLAN
import CoreLocation
import AppKit
import Security
typealias Cmd = OsmoCommands
func say(_ s:String){ print(s); fflush(stdout) }
func end(_ s:String,_ n:Int32=1)->Never {say(s);exit(n)}
guard CommandLine.arguments.count==3 else {exit(64)}
let control=URL(fileURLWithPath:CommandLine.arguments[2],isDirectory:true)
func flag(_ name:String)->Bool { FileManager.default.fileExists(atPath:control.appendingPathComponent(name).path) }
let cameraName = CommandLine.arguments[1]
let radioQueue=DispatchQueue(label:"PocketLink.wifi",qos:.userInitiated)
var targetNetwork:CWNetwork?
func findTarget(){
 guard let w=CWWiFiClient.shared().interface(withName:"en0") else{return}
 if let net=w.cachedScanResults()?.first(where:{$0.ssid==cameraName}){
   targetNetwork=net;say("CACHE_HIT");return
 }
 say("SCAN_START")
 do {
   let results=try w.scanForNetworks(withName:cameraName)
   targetNetwork=results.first(where:{$0.ssid==cameraName})
   if targetNetwork != nil {say("FOUND")}
   else if results.contains(where:{$0.ssid==nil}) {say("REDACTED")}
   else {say("NO_AP")}
 } catch {say("SCAN_ERROR")}
}
guard cameraName.range(of:"^OsmoPocket4-[A-Za-z0-9]+$", options:.regularExpression) != nil else {exit(64)}
let defaults=UserDefaults.standard
let identity=defaults.string(forKey:"linkIdentity") ?? UUID().uuidString.replacingOccurrences(of:"-",with:"").lowercased()
defaults.set(identity,forKey:"linkIdentity")
final class Link:NSObject,CBCentralManagerDelegate,CBPeripheralDelegate {
 var central:CBCentralManager!
 var dev:CBPeripheral!
 var out:CBCharacteristic!
 var input:CBCharacteristic!
 var buf = DumlFrameAccumulator()
 var phase = "scan"
 func wake(){
   phase="query"
   DispatchQueue.main.asyncAfter(deadline:.now()+0.18){self.write(Cmd.session5310())}
   DispatchQueue.main.asyncAfter(deadline:.now()+0.51){self.write(Cmd.wifiQuery(7,id:0x8007))}
   let t=Timer(timeInterval:1,repeats:true){_ in self.write(Cmd.sessionPing(Cmd.sessionKeepalive))}
   RunLoop.main.add(t,forMode:.common)
 }
 func start(){central = CBCentralManager(delegate:self,queue:nil)}
 func centralManagerDidUpdateState(_ c:CBCentralManager){
   if c.state == .poweredOn {say("SCAN"); c.scanForPeripherals(withServices:nil)}
   else if c.state != .unknown && c.state != .resetting {end("BLE unavailable \(c.state.rawValue)")}
 }
 func centralManager(_ c:CBCentralManager,didDiscover p:CBPeripheral,advertisementData a:[String:Any],rssi:NSNumber){
   guard phase=="scan", (a[CBAdvertisementDataLocalNameKey] as? String ?? p.name) == cameraName else{return}
   if flag("scan-only"){c.stopScan();end("TARGET",0)}
   radioQueue.async {findTarget()}
   say("TARGET");DispatchQueue.main.asyncAfter(deadline:.now()+180){end("TIMEOUT")};phase="connect";dev=p;p.delegate=self;c.stopScan();c.connect(p)
 }
 func centralManager(_ c:CBCentralManager,didConnect p:CBPeripheral){say("CONNECTED");p.discoverServices([CBUUID(string:"FFF0")])}
 func centralManager(_ c:CBCentralManager,didDisconnectPeripheral p:CBPeripheral,error:Error?){end("DISCONNECTED "+phase)}
 func peripheral(_ p:CBPeripheral,didDiscoverServices error:Error?){
   guard let s=p.services?.first else{end("no service")};p.discoverCharacteristics(nil,for:s)
 }
 func peripheral(_ p:CBPeripheral,didDiscoverCharacteristicsFor s:CBService,error:Error?){
   for x in s.characteristics ?? [] {if x.uuid.uuidString=="FFF4"{input=x};if x.uuid.uuidString=="FFF5"{out=x}}
   guard input != nil && out != nil else{end("no characteristic")}
   for c in [input!,out!] where !c.properties.intersection([.notify,.indicate]).isEmpty {p.setNotifyValue(true,for:c)}
 }
 func write(_ data:[UInt8]){dev.writeValue(Data(data),for:out,type:.withoutResponse)}
 func cmd(_ n:Int,_ v:UInt8){write(Cmd.command(cmdSet:7,cmdId:n,payload:[v],target:Cmd.targetAppToWifi,id:0x8100+n))}
 func peripheral(_ p:CBPeripheral,didUpdateNotificationStateFor x:CBCharacteristic,error:Error?){
   guard x.isNotifying else{end("no notify")}
   guard phase=="connect" else{return}
   phase="arming"
   DispatchQueue.main.asyncAfter(deadline:.now()+0.18){
      p.writeValue(Data([1,0]),for:self.input,type:self.input.properties.contains(.write) ? .withResponse : .withoutResponse)
   }
   DispatchQueue.main.asyncAfter(deadline:.now()+0.4){self.phase="pair";self.write(Cmd.sessionPing(Cmd.sessionWake))}
   for delay in [0.58,3.5,6.5] {DispatchQueue.main.asyncAfter(deadline:.now()+delay){if self.phase=="pair"{self.write(Cmd.setPairingPin(identifier:identity));say("PAIR_REQUEST")}}}
 }
 func peripheral(_ p:CBPeripheral,didUpdateValueFor x:CBCharacteristic,error:Error?){
   for m in buf.append(Array(x.value ?? Data())){
     if m.flags==0x40 {write(Cmd.response(to:m))}
     guard m.cmdSet==7 else{continue}
     let a=m.payload
     if phase=="query",m.cmdId==7,a.first==0,Cmd.parseStatusPackString(a)==cameraName {
       phase="ap";write(Cmd.wifiQuery(14,id:0x800e));continue
     }
     if phase=="ap",m.cmdId==14,a.first==0,let key=Cmd.parseStatusPackString(a) {
       phase="ready";say("AP_READY")
       radioQueue.async {
         while !flag("connect") && !flag("stop") && FileManager.default.fileExists(atPath:control.path){Thread.sleep(forTimeInterval:0.03)}
         guard flag("connect"),!flag("stop"),let w=CWWiFiClient.shared().interface(withName:"en0") else{return}
         if targetNetwork==nil {findTarget()}
         do {
           guard let net=targetNetwork,net.ssid==cameraName,!flag("stop"),flag("connect") else{say("NO_TARGET");return}
           say("ASSOCIATING")
           try w.associate(to:net,password:key)
           say("ASSOCIATED")
         } catch {say("ASSOC_ERROR "+String((error as NSError).code))}
       }
       continue
     }
     if phase=="pair" && m.cmdId==0x45 {
       say("PAIR_STATE "+String(describing:Array(a.prefix(2))))
       if a==[0,2]{say("APPROVE_ON_CAMERA");phase="approve"}
       else if a==[0,1]{say("PAIRED");wake()}
       else {end("PAIR_NOT_CONFIRMED")}
     }
     if phase=="approve" && m.cmdId==0x46 && a != [1] {end("NOT_APPROVED")}
     if phase=="approve" && m.cmdId==0x46 && m.flags==0x40 && a==[1] {
       say("APPROVED");wake()
     }
   }
 }
}
let app=NSApplication.shared
app.setActivationPolicy(.accessory)
let loc=CLLocationManager()
if flag("permission") {
 app.activate(ignoringOtherApps:true)
 loc.requestWhenInUseAuthorization()
 Timer.scheduledTimer(withTimeInterval:0.4,repeats:true){_ in
    switch loc.authorizationStatus {
    case .authorizedAlways: end("GRANTED",0)
    case .notDetermined: break
    default: end("STATUS "+String(loc.authorizationStatus.rawValue))
    }
 }
 DispatchQueue.main.asyncAfter(deadline:.now()+120){end("TIMEOUT")}
 app.run()
}
let link=Link(); link.start()
Timer.scheduledTimer(withTimeInterval:0.15,repeats:true){ _ in
 if flag("stop") || !FileManager.default.fileExists(atPath:control.path) {
    if let p=link.dev {link.central.cancelPeripheralConnection(p)}
    end("END",0)
 }
}
DispatchQueue.main.asyncAfter(deadline:.now()+900){end("TIMEOUT")}
app.run()
