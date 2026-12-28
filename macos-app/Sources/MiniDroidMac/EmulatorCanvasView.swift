import AppKit
import CoreGraphics
import MiniDroidCore
import SwiftUI

/// Native NSView-backed emulator canvas supporting Retina CGImage blitting, interactive
/// HTC Dream Black/White device skins via shared DeviceSkinCatalog, mouse/touch mapping,
/// physical Mac keyboard input, scroll-wheel trackball, and drag-and-drop APK installation.
struct EmulatorCanvasView: NSViewRepresentable {
    @ObservedObject var controller: EmulatorController

    func makeNSView(context: Context) -> EmulatorNSView {
        let view = EmulatorNSView()
        view.controller = controller
        return view
    }

    func updateNSView(_ nsView: EmulatorNSView, context: Context) {
        nsView.controller = controller
        nsView.needsDisplay = true
    }
}

final class EmulatorNSView: NSView {
    weak var controller: EmulatorController?

    private var cachedSkinId: String = ""
    private var cachedSkinImage: CGImage? = nil

    private var frameSkinRect = SkinRect(left: 0, top: 0, right: 0, bottom: 0)
    private var screenDstRect: CGRect = .zero
    private var touchingScreen = false
    private var pressedButton: SkinButton? = nil
    private var longPressTimer: Timer? = nil
    private var longPressFired = false
    private var lastTrackballPoint: CGPoint = .zero
    private var trackballMoved = false

    override var isFlipped: Bool { true }
    override var acceptsFirstResponder: Bool { true }

    override init(frame frameRect: NSRect) {
        super.init(frame: frameRect)
        registerForDraggedTypes([.fileURL])
    }

    required init?(coder: NSCoder) {
        super.init(coder: coder)
        registerForDraggedTypes([.fileURL])
    }

    private func loadSkinImage(for skin: DeviceSkinSpec) -> CGImage? {
        guard skin.isFrame, let assetPath = skin.assetPath else { return nil }
        if cachedSkinId == skin.id, let cached = cachedSkinImage {
            return cached
        }
        let fileName = URL(fileURLWithPath: assetPath).lastPathComponent
        let fm = FileManager.default
        var candidates: [URL] = []
        if let resURL = Bundle.main.resourceURL {
            candidates.append(resURL.appendingPathComponent("skins").appendingPathComponent(fileName))
            candidates.append(resURL.appendingPathComponent(fileName))
        }
        // Local repo checkout fallback during `swift run`
        candidates.append(URL(fileURLWithPath: "android-app/app/src/main/assets/skins/\(fileName)"))
        candidates.append(URL(fileURLWithPath: "../android-app/app/src/main/assets/skins/\(fileName)"))

        for url in candidates where fm.fileExists(atPath: url.path) {
            if let nsImg = NSImage(contentsOf: url),
               let cg = nsImg.cgImage(forProposedRect: nil, context: nil, hints: nil) {
                cachedSkinId = skin.id
                cachedSkinImage = cg
                return cg
            }
        }
        return nil
    }

    private func computeGeometry() -> (skin: DeviceSkinSpec, frameRect: CGRect, openingRect: CGRect, dstRect: CGRect) {
        guard let ctrl = controller else {
            return (DeviceSkinCatalog.shared.findById(id: "none"), .zero, .zero, .zero)
        }
        let viewW = Float(bounds.width)
        let viewH = Float(bounds.height)
        let fbW = max(Float(ctrl.frameSize.width), 1)
        let fbH = max(Float(ctrl.frameSize.height), 1)
        let skin = ctrl.selectedSkin

        if skin.isFrame && !ctrl.spec.isCircular {
            let fRect = DeviceSkinCatalog.shared.computeFrameRect(
                viewW: viewW,
                viewH: viewH,
                skin: skin,
                pad: 12
            )
            frameSkinRect = fRect
            let frameCG = CGRect(
                x: CGFloat(fRect.left),
                y: CGFloat(fRect.top),
                width: CGFloat(fRect.width),
                height: CGFloat(fRect.height)
            )
            let opening = DeviceSkinCatalog.shared.mapSkinRectToView(
                skin: skin,
                frameRect: fRect,
                sub: skin.screenRect
            )
            let openingCG = CGRect(
                x: CGFloat(opening.left),
                y: CGFloat(opening.top),
                width: CGFloat(opening.width),
                height: CGFloat(opening.height)
            )
            let scale = min(max(opening.width, 1) / fbW, max(opening.height, 1) / fbH)
            let drawW = CGFloat(fbW * scale)
            let drawH = CGFloat(fbH * scale)
            let dst = CGRect(
                x: openingCG.minX + (openingCG.width - drawW) * 0.5,
                y: openingCG.minY + (openingCG.height - drawH) * 0.5,
                width: drawW,
                height: drawH
            )
            screenDstRect = dst
            return (skin, frameCG, openingCG, dst)
        }

        frameSkinRect = SkinRect(left: 0, top: 0, right: 0, bottom: 0)
        let pad: Float = ctrl.spec.isCircular ? 20 : 8
        let availW = max(viewW - pad * 2, 1)
        let availH = max(viewH - pad * 2, 1)
        let scale = min(availW / fbW, availH / fbH)
        let drawW = CGFloat(fbW * scale)
        let drawH = CGFloat(fbH * scale)
        let dst = CGRect(
            x: (bounds.width - drawW) * 0.5,
            y: (bounds.height - drawH) * 0.5,
            width: drawW,
            height: drawH
        )
        screenDstRect = dst
        return (skin, .zero, dst, dst)
    }

    private func drawImageRightSideUp(_ cgImage: CGImage, in rect: CGRect, ctx: CGContext) {
        ctx.saveGState()
        ctx.translateBy(x: rect.minX, y: rect.maxY)
        ctx.scaleBy(x: 1.0, y: -1.0)
        ctx.draw(cgImage, in: CGRect(x: 0, y: 0, width: rect.width, height: rect.height))
        ctx.restoreGState()
    }

    override func draw(_ dirtyRect: NSRect) {
        guard let ctx = NSGraphicsContext.current?.cgContext else { return }

        // Background
        ctx.setFillColor(NSColor(red: 0.05, green: 0.06, blue: 0.07, alpha: 1.0).cgColor)
        ctx.fill(bounds)

        guard let ctrl = controller else { return }
        let (skin, frameCG, openingCG, dstCG) = computeGeometry()
        ctx.interpolationQuality = .high

        if skin.isFrame && !ctrl.spec.isCircular {
            // Solid black screen backing (also renders black on screen-off)
            ctx.setFillColor(NSColor.black.cgColor)
            ctx.fill(openingCG)

            if !ctrl.isScreenOff, let cgFrame = ctrl.currentFrame {
                drawImageRightSideUp(cgFrame, in: dstCG, ctx: ctx)
            }

            if let skinCG = loadSkinImage(for: skin) {
                drawImageRightSideUp(skinCG, in: frameCG, ctx: ctx)
            }

            if let btn = pressedButton {
                let mapped = DeviceSkinCatalog.shared.mapSkinRectToView(
                    skin: skin,
                    frameRect: frameSkinRect,
                    sub: btn.rect
                )
                let r = CGRect(
                    x: CGFloat(mapped.left),
                    y: CGFloat(mapped.top),
                    width: CGFloat(mapped.width),
                    height: CGFloat(mapped.height)
                )
                ctx.setFillColor(NSColor(red: 0.65, green: 0.84, blue: 0.66, alpha: 0.35).cgColor)
                ctx.setStrokeColor(NSColor(red: 0.65, green: 0.84, blue: 0.66, alpha: 0.78).cgColor)
                ctx.setLineWidth(2.0)
                if btn.isCircular {
                    ctx.fillEllipse(in: r)
                    ctx.strokeEllipse(in: r)
                } else {
                    let path = CGPath(roundedRect: r, cornerWidth: 6, cornerHeight: 6, transform: nil)
                    ctx.addPath(path)
                    ctx.fillPath()
                    ctx.addPath(path)
                    ctx.strokePath()
                }
            }
        } else if ctrl.spec.isCircular {
            ctx.saveGState()
            ctx.addEllipse(in: dstCG)
            ctx.clip()
            ctx.setFillColor(NSColor.black.cgColor)
            ctx.fill(dstCG)
            if !ctrl.isScreenOff, let cgFrame = ctrl.currentFrame {
                drawImageRightSideUp(cgFrame, in: dstCG, ctx: ctx)
            }
            ctx.restoreGState()

            ctx.setStrokeColor(NSColor(red: 0.22, green: 0.28, blue: 0.31, alpha: 1.0).cgColor)
            ctx.setLineWidth(6.0)
            ctx.strokeEllipse(in: dstCG)
        } else {
            ctx.setFillColor(NSColor.black.cgColor)
            ctx.fill(dstCG)
            if !ctrl.isScreenOff, let cgFrame = ctrl.currentFrame {
                drawImageRightSideUp(cgFrame, in: dstCG, ctx: ctx)
            }
            ctx.setStrokeColor(NSColor(red: 0.18, green: 0.20, blue: 0.24, alpha: 1.0).cgColor)
            ctx.setLineWidth(1.5)
            ctx.stroke(dstCG)
        }
    }

    // MARK: - Mouse / Touch / Skin Button Handling

    private func clearSkinInteraction() {
        longPressTimer?.invalidate()
        longPressTimer = nil
        pressedButton = nil
        longPressFired = false
        trackballMoved = false
    }

    private func sendScreenPointer(_ pt: CGPoint, pressed: Bool) {
        guard let ctrl = controller, screenDstRect.width > 0, screenDstRect.height > 0 else { return }
        let nx = (pt.x - screenDstRect.minX) / screenDstRect.width
        let ny = (pt.y - screenDstRect.minY) / screenDstRect.height
        let gx = Int32(max(0, min(ctrl.frameSize.width - 1, nx * ctrl.frameSize.width)))
        let gy = Int32(max(0, min(ctrl.frameSize.height - 1, ny * ctrl.frameSize.height)))
        ctrl.sendPointer(x: gx, y: gy, pressed: pressed)
    }

    override func mouseDown(with event: NSEvent) {
        window?.makeFirstResponder(self)
        guard let ctrl = controller else { return }
        let pt = convert(event.locationInWindow, from: nil)
        let (skin, _, _, _) = computeGeometry()

        if skin.isFrame && !ctrl.spec.isCircular {
            if let hit = DeviceSkinCatalog.shared.hitTestButton(
                skin: skin,
                frameRect: frameSkinRect,
                x: Float(pt.x),
                y: Float(pt.y)
            ) {
                touchingScreen = false
                pressedButton = hit
                longPressFired = false
                trackballMoved = false
                lastTrackballPoint = pt
                needsDisplay = true

                if hit.action.name == "HOME" || hit.action.name == "POWER_END" {
                    longPressTimer = Timer.scheduledTimer(withTimeInterval: 0.55, repeats: false) { [weak self] _ in
                        Task { @MainActor in
                            guard let self, let btn = self.pressedButton, let c = self.controller else { return }
                            self.longPressFired = true
                            if btn.action.name == "HOME" {
                                c.holdHome()
                            } else if btn.action.name == "POWER_END" {
                                c.holdLockPower()
                            }
                        }
                    }
                }
                return
            }
            if !screenDstRect.contains(pt) {
                touchingScreen = false
                return
            }
        }

        touchingScreen = true
        sendScreenPointer(pt, pressed: true)
    }

    override func mouseDragged(with event: NSEvent) {
        guard let ctrl = controller else { return }
        let pt = convert(event.locationInWindow, from: nil)

        if let btn = pressedButton {
            if btn.action.name == "TRACKBALL" {
                let step: CGFloat = 18
                let dx = pt.x - lastTrackballPoint.x
                let dy = pt.y - lastTrackballPoint.y
                if abs(dx) >= step || abs(dy) >= step {
                    trackballMoved = true
                    if abs(dx) >= abs(dy) {
                        ctrl.tapKey(dx > 0 ? GuestKeyMap.shared.KEYSYM_DPAD_RIGHT : GuestKeyMap.shared.KEYSYM_DPAD_LEFT)
                    } else {
                        ctrl.tapKey(dy > 0 ? GuestKeyMap.shared.KEYSYM_DPAD_DOWN : GuestKeyMap.shared.KEYSYM_DPAD_UP)
                    }
                    lastTrackballPoint = pt
                }
            } else {
                let stillHit = DeviceSkinCatalog.shared.hitTestButton(
                    skin: ctrl.selectedSkin,
                    frameRect: frameSkinRect,
                    x: Float(pt.x),
                    y: Float(pt.y)
                )
                if stillHit?.id != btn.id {
                    clearSkinInteraction()
                    needsDisplay = true
                }
            }
            return
        }

        if touchingScreen {
            sendScreenPointer(pt, pressed: true)
        }
    }

    override func mouseUp(with event: NSEvent) {
        guard let ctrl = controller else { return }
        let pt = convert(event.locationInWindow, from: nil)

        if let btn = pressedButton {
            let firedLong = longPressFired
            let movedBall = trackballMoved
            clearSkinInteraction()
            needsDisplay = true
            if !firedLong {
                if btn.action.name == "TRACKBALL" {
                    if !movedBall {
                        ctrl.tapKey(GuestKeyMap.shared.KEYSYM_DPAD_CENTER)
                    }
                } else {
                    let sym = GuestKeyMap.shared.keysymForSkinButton(action: btn.action, apiLevel: ctrl.spec.apiLevel)
                    ctrl.tapKey(sym)
                }
            }
            return
        }

        if touchingScreen {
            touchingScreen = false
            sendScreenPointer(pt, pressed: false)
        }
    }

    override func scrollWheel(with event: NSEvent) {
        guard let ctrl = controller, ctrl.isRunning else { return }
        if abs(event.scrollingDeltaY) > 6 {
            ctrl.tapKey(event.scrollingDeltaY > 0 ? GuestKeyMap.shared.KEYSYM_DPAD_UP : GuestKeyMap.shared.KEYSYM_DPAD_DOWN)
        } else if abs(event.scrollingDeltaX) > 6 {
            ctrl.tapKey(event.scrollingDeltaX > 0 ? GuestKeyMap.shared.KEYSYM_DPAD_LEFT : GuestKeyMap.shared.KEYSYM_DPAD_RIGHT)
        }
    }

    // MARK: - Physical Mac Keyboard Forwarding

    override func keyDown(with event: NSEvent) {
        if event.modifierFlags.contains(.command) {
            super.keyDown(with: event)
            return
        }
        if let keysym = mapMacKeyEvent(event) {
            controller?.sendKey(keysym: keysym, down: true)
        }
    }

    override func keyUp(with event: NSEvent) {
        if event.modifierFlags.contains(.command) {
            super.keyUp(with: event)
            return
        }
        if let keysym = mapMacKeyEvent(event) {
            controller?.sendKey(keysym: keysym, down: false)
        }
    }

    private func mapMacKeyEvent(_ event: NSEvent) -> Int32? {
        switch event.keyCode {
        case 51: return GuestKeyMap.shared.KEYSYM_BACKSPACE // Delete
        case 36, 76: return GuestKeyMap.shared.KEYSYM_ENTER // Return / Enter
        case 48: return GuestKeyMap.shared.KEYSYM_TAB
        case 53: return GuestKeyMap.shared.KEYSYM_BACK      // Escape -> Back
        case 123: return GuestKeyMap.shared.KEYSYM_DPAD_LEFT
        case 124: return GuestKeyMap.shared.KEYSYM_DPAD_RIGHT
        case 125: return GuestKeyMap.shared.KEYSYM_DPAD_DOWN
        case 126: return GuestKeyMap.shared.KEYSYM_DPAD_UP
        default:
            if let scalar = event.characters?.unicodeScalars.first,
               scalar.value >= 0x20 && scalar.value <= 0x7E {
                return Int32(scalar.value)
            }
            return nil
        }
    }

    // MARK: - Drag-and-Drop APK Installation

    override func draggingEntered(_ sender: NSDraggingInfo) -> NSDragOperation {
        let urls = extractApkURLs(from: sender)
        return urls.isEmpty ? [] : .copy
    }

    override func performDragOperation(_ sender: NSDraggingInfo) -> Bool {
        let urls = extractApkURLs(from: sender)
        guard let first = urls.first else { return false }
        controller?.installApk(at: first)
        return true
    }

    private func extractApkURLs(from info: NSDraggingInfo) -> [URL] {
        guard let items = info.draggingPasteboard.readObjects(forClasses: [NSURL.self]) as? [URL] else {
            return []
        }
        return items.filter { $0.pathExtension.lowercased() == "apk" }
    }
}
