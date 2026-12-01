// Prints the display (global points, top-left origin: "x,y,w,h") a test client should open on:
// one without a Java game window on it (the person's Minecraft), else one that is not the main
// display. Below the menu bar.
import CoreGraphics
var ids = [CGDirectDisplayID](repeating: 0, count: 16); var n: UInt32 = 0
CGGetActiveDisplayList(16, &ids, &n)
let displays = (0..<Int(n)).map { ids[$0] }
let wins = (CGWindowListCopyWindowInfo([.optionOnScreenOnly, .excludeDesktopElements], kCGNullWindowID) as? [[String: Any]]) ?? []
var used = Set<CGDirectDisplayID>()
for w in wins where (w[kCGWindowOwnerName as String] as? String) == "java" && (w[kCGWindowLayer as String] as? Int) == 0 {
    guard let b = w[kCGWindowBounds as String] as? [String: Double] else { continue }
    let r = CGRect(x: b["X"] ?? 0, y: b["Y"] ?? 0, width: b["Width"] ?? 0, height: b["Height"] ?? 0)
    if r.width < 200 || r.height < 200 { continue }
    for d in displays where CGDisplayBounds(d).contains(CGPoint(x: r.midX, y: r.midY)) { used.insert(d) }
}
let pick = displays.first { !used.contains($0) && CGDisplayIsMain($0) == 0 } ?? displays.first { !used.contains($0) }
    ?? displays.first { CGDisplayIsMain($0) == 0 } ?? displays.first!
let b = CGDisplayBounds(pick)
print("\(Int(b.origin.x)),\(Int(b.origin.y) + 40),\(Int(b.width)),\(Int(b.height) - 40)")
