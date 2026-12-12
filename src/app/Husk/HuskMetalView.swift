// SPDX-License-Identifier: GPL-2.0-or-later
import MetalKit
import SwiftUI
import os

/// Blits the guest framebuffer to the screen and forwards touches back into it.
///
/// The guest surface is pixman x8r8g8b8, which is byte-for-byte Metal's
/// .bgra8Unorm, so there is no pixel conversion anywhere in this path — the
/// bytes QEMU's virtio-gpu wrote go straight into a texture.
final class HuskMetalView: MTKView {
    private let log = Logger(subsystem: "com.husk.app", category: "display")
    private var commandQueue: MTLCommandQueue?
    private var pipelineState: MTLRenderPipelineState?
    // A page flip changes the surface generation even when its dimensions
    // are identical. Reuse bounded storage once the GPU has finished reading.
    private final class Upload {
        let available = DispatchSemaphore(value: 1)
        var texture: MTLTexture?
    }
    private let uploads = (0..<3).map { _ in Upload() }
    private var presented: (generation: UInt64, sequence: UInt64)?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        presented = nil
        isPaused = window == nil
    }

    /// Guest surface size, for mapping touches back into guest coordinates.
    private var guestWidth: Int32 = 0
    private var guestHeight: Int32 = 0

    init() {
        let dev = MTLCreateSystemDefaultDevice()
        super.init(frame: .zero, device: dev)
        self.commandQueue = dev?.makeCommandQueue()
        self.colorPixelFormat = .bgra8Unorm
        self.framebufferOnly = true
        self.isPaused = false
        self.enableSetNeedsDisplay = false
        self.preferredFramesPerSecond = 60
        self.isMultipleTouchEnabled = false
        self.delegate = self
        self.clearColor = MTLClearColorMake(0, 0, 0, 1)
        buildPipeline()
    }

    private func buildPipeline() {
        guard let device, let library = device.makeDefaultLibrary() else {
            log.error("no Metal default library; is Shaders.metal in the target?")
            return
        }
        let desc = MTLRenderPipelineDescriptor()
        desc.vertexFunction = library.makeFunction(name: "husk_vertex")
        desc.fragmentFunction = library.makeFunction(name: "husk_fragment")
        desc.colorAttachments[0].pixelFormat = .bgra8Unorm
        do {
            pipelineState = try device.makeRenderPipelineState(descriptor: desc)
        } catch {
            log.error("pipeline creation failed: \(error.localizedDescription, privacy: .public)")
        }
    }

    required init(coder: NSCoder) { fatalError("not supported") }

    // MARK: - Touch -> guest

    /// Map a view-space point into guest pixels, honouring the aspect-fit letterbox
    /// that `draw(in:)` produces.
    private func guestPoint(from p: CGPoint) -> (Int32, Int32)? {
        guard guestWidth > 0, guestHeight > 0, bounds.width > 0, bounds.height > 0 else {
            return nil
        }
        let scale = min(bounds.width / CGFloat(guestWidth), bounds.height / CGFloat(guestHeight))
        let drawW = CGFloat(guestWidth) * scale
        let drawH = CGFloat(guestHeight) * scale
        let originX = (bounds.width - drawW) / 2
        let originY = (bounds.height - drawH) / 2

        let gx = (p.x - originX) / scale
        let gy = (p.y - originY) / scale
        guard gx >= 0, gy >= 0, gx < CGFloat(guestWidth), gy < CGFloat(guestHeight) else {
            return nil
        }
        return (Int32(gx), Int32(gy))
    }

    private func send(_ touch: UITouch, down: Bool) {
        guard let (x, y) = guestPoint(from: touch.location(in: self)) else { return }
        husk_display_send_pointer(x, y, down)
    }

    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let t = touches.first { send(t, down: true) }
    }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let t = touches.first { send(t, down: true) }
    }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let t = touches.first { send(t, down: false) }
    }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent?) {
        if let t = touches.first { send(t, down: false) }
    }
}

extension HuskMetalView: MTKViewDelegate {
    func mtkView(_ view: MTKView, drawableSizeWillChange size: CGSize) {
        presented = nil
    }

    func draw(in view: MTKView) {
        guard let device, let commandQueue, let pipeline = pipelineState else { return }
        var info = HuskFrameInfo()
        guard husk_display_lock_frame(&info) else { return }
        // Test both counters under the same lock. Idle frames need neither
        // a drawable nor a command buffer, even at a 60 Hz refresh rate.
        guard presented?.generation != info.generation || presented?.sequence != info.sequence,
              let pixels = info.pixels,
              let upload = uploads.first(where: { $0.available.wait(timeout: .now()) == .success }) else {
            husk_display_unlock_frame()
            return
        }
        let width = Int(info.width), height = Int(info.height)
        if upload.texture?.width != width || upload.texture?.height != height {
            let desc = MTLTextureDescriptor.texture2DDescriptor(
                pixelFormat: .bgra8Unorm, width: width, height: height, mipmapped: false)
            desc.usage = .shaderRead
            upload.texture = device.makeTexture(descriptor: desc)
        }
        upload.texture?.replace(region: MTLRegionMake2D(0, 0, width, height),
                                mipmapLevel: 0, withBytes: pixels, bytesPerRow: Int(info.stride))
        husk_display_unlock_frame()

        guard let texture = upload.texture, let drawable = currentDrawable,
              let pass = currentRenderPassDescriptor,
              let buffer = commandQueue.makeCommandBuffer(),
              let enc = buffer.makeRenderCommandEncoder(descriptor: pass) else {
            upload.available.signal()
            return
        }
        buffer.addCompletedHandler { [available = upload.available] _ in available.signal() }
        guestWidth = info.width
        guestHeight = info.height
        presented = (info.generation, info.sequence)

        // Letterbox: shrink the fullscreen quad on whichever axis has slack so the
        // guest keeps its aspect ratio.
        let dw = Double(drawable.texture.width), dh = Double(drawable.texture.height)
        let gw = Double(texture.width), gh = Double(texture.height)
        let scale = min(dw / gw, dh / gh)
        var fit = SIMD2<Float>(Float(gw * scale / dw), Float(gh * scale / dh))

        enc.setRenderPipelineState(pipeline)
        enc.setVertexBytes(&fit, length: MemoryLayout<SIMD2<Float>>.size, index: 0)
        enc.setFragmentTexture(texture, index: 0)
        enc.drawPrimitives(type: .triangle, vertexStart: 0, vertexCount: 6)
        enc.endEncoding()
        buffer.present(drawable)
        buffer.commit()
    }
}

/// SwiftUI wrapper.
struct HuskDisplay: UIViewRepresentable {
    func makeUIView(context: Context) -> HuskMetalView { HuskMetalView() }
    func updateUIView(_ uiView: HuskMetalView, context: Context) {}
}
