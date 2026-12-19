import Foundation
import OsmoticCore

let armed = Array(CommandLine.arguments.dropFirst()) == ["--wait-recording"]
let continuous = Array(CommandLine.arguments.dropFirst()) == ["--continuous"]
guard CommandLine.arguments.count == 1 || armed || continuous else { exit(64) }
do {
    let files = try CameraSession().newest(waitForRecording: armed, continuous: continuous) { line in
        FileHandle.standardError.write(Data((line + "\n").utf8))
    }
    for f in files where f.path.wholeMatch(of: /DCIM\/DJI_[0-9]{3}\/DJI_[0-9]{14}_[0-9]{4,6}_D\.MP4/) != nil {
        print("\(f.storage)\t\(f.path)\t\(f.sizeBytes)")
    }
} catch let error as ReadFailure {
    exit(error.rawValue)
} catch { exit(2) }
