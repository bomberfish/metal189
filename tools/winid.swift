// Prints the window id of the first on-screen window whose owner name or title contains the argument.
import CoreGraphics
import Foundation
let needle = CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "Minecraft"
let list = CGWindowListCopyWindowInfo([.optionAll], kCGNullWindowID) as? [[String: Any]] ?? []
for w in list {
    let owner = w[kCGWindowOwnerName as String] as? String ?? ""
    let name = w[kCGWindowName as String] as? String ?? ""
    let layer = w[kCGWindowLayer as String] as? Int ?? 0
    if layer == 0 && (owner.contains(needle) || name.contains(needle)) {
        print(w[kCGWindowNumber as String] as? Int ?? 0, owner, name)
    }
}
