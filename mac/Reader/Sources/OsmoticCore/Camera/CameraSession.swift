import Foundation

public enum ReadFailure: Int32, Error {
    case link = 2, list = 3, playback = 4, busy = 10, unknown = 11
}

struct IdleGate {
    private(set) var count = 0
    private(set) var playback = false
    var ready: Bool { count >= 4 }

    mutating func observe(_ reports: [[UInt8]]) throws {
        guard !reports.isEmpty else { count = 0; return }
        for p in reports {
            guard p.count >= 4 else { throw ReadFailure.unknown }
            if p[0] & 0xc0 != 0 { throw ReadFailure.busy }
            guard p[0] & 1 == 1 else { throw ReadFailure.unknown }
            playback = p[3] & 0x40 != 0
        }
        count += 1
    }
}

/// Single session, one page. The Pocket 4 is never put in playback by a polling retry.
public final class CameraSession {
    private let ip = "192.168.2.1"
    private let tx = DatalinkTransport(port: 9004, interfaceName: "en0", log: { _ in })
    private var gate = IdleGate()
    private var entered = false
    private let presence = [UInt8](hex: "170046237c415050000000000002")
    public init() {}

    private func send(_ set: Int, _ cmd: Int, _ payload: [UInt8], _ type: Int = 1, _ id: Int = 0, _ mode: Int = 2) {
        tx.sendDuml(set: set, cmd: cmd, payload: payload, receiverType: type, receiverId: id, cmdType: mode)
    }

    private func receive(_ ms: Int) -> [[UInt8]] {
        let packets = tx.recvAll(ms: ms, precise: true)
        tx.sendAck()
        return packets
    }

    private func reports(_ packets: [[UInt8]]) -> [[UInt8]] {
        packets.flatMap { DumlScanner.frames(in: $0) }.filter { $0.cmdSet == 2 && $0.cmdId == 0x80 }.map(\.payload)
    }

    private func register() throws {
        try tx.open(ip: ip)
        _ = TCPProbe.connect(ip: ip, port: 7001, timeout: 1.2, payload: OsmoCommands.setPairingPin(), hold: 0.08, interfaceName: "en0")
        guard tx.handshake(attempts: 6) != nil else { throw ReadFailure.link }
        _ = receive(120)
        tx.syncSeqToPeerChannel()
        send(0, 0x81, OsmoCommands.appDeviceInfo, 8, 2, 4)
        _ = receive(80)
        send(0, 0x88, presence, 8, 1)
        _ = receive(80)
        send(3, 0xda, [UInt8](hex: "05ffffffff"), 3, 0)
        _ = receive(80)
        let names = ["camcap_mode_profile", "camcap_video_format", "camcap_fov", "camcap_iso",
                     "camcap_photo_storage_format", "camcap_color_mode", "cam_storage", "cam_status"]
        for (i, name) in names.enumerated() {
            let n = Array(name.utf8)
            let header = [UInt8](hex: "02020000") + LE.u32(0x69df+i) + [0,0,0]
            let body = LE.u16(n.count+6) + LE.u16(n.count) + n + [0,0,0,0]
            send(0, 0x99, header + body, 8, 1)
        }
        _ = receive(150)
        _ = receive(150)
    }

    public func newest(waitForRecording: Bool = false, continuous: Bool = false, progress: (String) -> Void = { _ in }) throws -> [CameraFile] {
        defer {
            if entered {
                send(2, 0x0c, [1,1,0,0])
                Thread.sleep(forTimeInterval: 0.15)
            }
            tx.close()
        }
        try register()
        var busy = false
        var lastBusy: Double?
        var idle: Double?
        var missing = 0
        let limit = ProcessInfo.processInfo.systemUptime + (continuous ? 7200 : 54)
        var confirmed = false
        while ProcessInfo.processInfo.systemUptime < limit {
            let samples = reports(receive(350))
            let stamp = Date().timeIntervalSince1970
            missing = samples.isEmpty ? missing+1 : 0
            if missing >= 8 { throw ReadFailure.unknown }
            do {
                try gate.observe(samples)
            } catch ReadFailure.busy {
                if !busy { progress("BUSY \(stamp)") }
                busy = true
                lastBusy = stamp
                idle = nil
                gate = IdleGate()
            }
            if !samples.isEmpty && gate.count > 0 && busy && idle == nil {
                idle = stamp
                progress("TRANSITION \(lastBusy!) \(stamp)")
            }
            let required = continuous ? (busy ? 12 : 32) : 4
            if gate.ready && gate.count >= required && (busy || !waitForRecording) {
                confirmed = true
                progress("IDLE \(stamp) \(gate.count)")
                break
            }
            send(0, 0x88, presence, 8, 1)
        }
        guard confirmed else { throw ReadFailure.busy }
        if !gate.playback {
            send(2, 0x0c, [1,1,0,1])
            for _ in 0..<10 {
                try gate.observe(reports(receive(100)))
                if gate.playback { entered = true; break }
            }
        }
        guard gate.playback else { throw ReadFailure.playback }
        let sd = Pagination.sdQueryCtr, internalID = Pagination.internalQueryCtr
        send(0, 0x26, Pagination.listCommand(ctr: sd, cursor: Pagination.newestSd))
        var blob: [UInt8] = []
        for batch in 0..<12 {
            let packets = receive(190)
            try gate.observe(reports(packets))
            for d in packets {
                for f in DumlScanner.frames(in: d) where f.cmdSet == 0 && f.cmdId == 0x27 {
                    guard blob.count + f.length <= 8 << 20 else { throw ReadFailure.list }
                    blob += d[f.start..<(f.start + f.length)]
                }
            }
            send(0, 0x88, presence, 8, 1)
            if batch == 1 { send(0, 0x26, Pagination.trigger) }
            if batch == 2 { send(0, 0x26, Pagination.listCommand(ctr: internalID, cursor: Pagination.newestInternal)) }
            if batch >= 3 && ManifestDecoder.streamsEnded(blob, required: [sd, internalID]) { break }
        }
        let page = ManifestDecoder.collectStores(blob, log: { _ in })
        guard !page.files.isEmpty, !page.slices.values.contains(where: { $0.incomplete }) else { throw ReadFailure.list }
        return page.files
    }
}
