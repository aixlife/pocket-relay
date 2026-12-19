import Testing
@testable import OsmoticCore

@Test func fourDistinctWindows() throws {
    var gate = IdleGate()
    let idle: [UInt8] = [1,0,0,0]
    try gate.observe(Array(repeating: idle, count: 12))
    #expect(!gate.ready)
    try gate.observe([])
    for _ in 0..<3 { try gate.observe([idle]) }
    #expect(!gate.ready)
    try gate.observe([idle])
    #expect(gate.ready)
    #expect(!gate.playback)
    try gate.observe([[1,0,0,0x40]])
    #expect(gate.playback)
}

@Test(arguments: [UInt8(0x41), 0x81, 0xc1, 0x40, 0x80, 0xc0])
func rejectAnyBusyFrame(flag: UInt8) throws {
    var gate = IdleGate()
    for _ in 0..<3 { try gate.observe([[1,0,0,0]]) }
    #expect(throws: ReadFailure.busy) {
        try gate.observe([[1,0,0,0], [flag,0,0,0], [1,0,0,0]])
    }
    #expect(!gate.ready)
}

@Test func malformedOrUnknown() throws {
    var gate = IdleGate()
    for payload: [UInt8] in [[], [1], [1,0,0], [0,0,0,0], [2,0,0,0]] {
        #expect(throws: ReadFailure.unknown) { try gate.observe([payload]) }
    }
    for _ in 0..<8 { try gate.observe([]) }
    #expect(!gate.ready)
}
