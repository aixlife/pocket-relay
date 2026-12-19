import CoreWLAN
import Foundation
if CommandLine.arguments.last == "leave-camera" {
    CWWiFiClient.shared().interface(withName:"en0")?.disassociate()
} else if let ssid=CWWiFiClient.shared().interface(withName:"en0")?.ssid() {
    print(ssid)
}
