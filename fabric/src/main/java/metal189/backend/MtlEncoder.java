package metal189.backend;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import org.joml.Vector4fc;

/**
 * Records each frame (everything between two submits) into one Metal 4 command buffer. Metal
 * does not track hazards here: the native side orders encoders with barriers. Objects closed
 * during a frame are destroyed once the GPU has finished it.
 */
public class MtlEncoder implements CommandEncoderBackend {
    /** Frames the CPU may record while the GPU works through earlier ones (backend.mm kSlots). */
    static final int FRAMES_IN_FLIGHT = 3;
    private static final long SUBMIT_TIMEOUT_NS = 10_000_000_000L;

    private final MtlDevice device;
    private final MtlTransient transientMemory;
    private final ArrayDeque<Pending> destroyQueue = new ArrayDeque<>();
    private List<Destroyable> frameDestroys = new ArrayList<>();
    private long frameIndex = 1;      // the frame being recorded
    private long completed = 0;       // the latest frame known to be finished
    private long frame;               // native frame while recording, 0 between frames
    private boolean frameHasWork;
    private MtlPass currentPass;
    private final List<FrameListener> listeners = new ArrayList<>();

    // A whole-texture clear waits for the next command: when that is a pass drawing to the
    // texture, the clear becomes the pass's load action (no separate pass to store and reload).
    private MtlTexture pendingColor;
    private final float[] pendingColorValue = new float[4];
    private MtlTexture pendingDepth;
    private double pendingDepthValue;

    private record Pending(long frame, List<Destroyable> objects) {}

    /** Told about passes and frames (the engine hooks in here). */
    public interface FrameListener {
        /** Before a pass opens: true when the listener drew what the pass's engine-drawn pipelines would (they are skipped). */
        default boolean beforePass(MtlEncoder encoder, RenderPassDescriptor descriptor) { return false; }
        default void passBegan(MtlPass pass, RenderPassDescriptor descriptor) {}
        default void passEnding(MtlPass pass) {}
        default void beforeCommit(long frame) {}
    }

    MtlEncoder(MtlDevice device) {
        this.device = device;
        this.transientMemory = new MtlTransient(device);
    }

    public void addListener(FrameListener l) { this.listeners.add(l); }

    public MtlDevice device() { return this.device; }

    /** The native frame being recorded (started on first use), with held-back clears recorded. */
    public long frame() {
        this.flushClears();
        return this.rawFrame();
    }

    private long rawFrame() {
        if (this.frame == 0L) {
            // the slot this frame records into must be free: wait for the frame that last used it
            this.waitFrame(this.frameIndex - FRAMES_IN_FLIGHT, SUBMIT_TIMEOUT_NS);
            this.frame = Mtl.frameBegin(this.device.handle(), this.frameIndex);
        }
        this.frameHasWork = true;
        return this.frame;
    }

    public long frameIndex() { return this.frameIndex; }

    public long completedFrame() {
        long c = Mtl.completed(this.device.handle());
        if (c > this.completed) this.completed = c;
        return this.completed;
    }

    private void flushClears() {
        if (this.pendingColor != null) {
            MtlTexture t = this.pendingColor;
            this.pendingColor = null;
            float[] c = this.pendingColorValue;
            Mtl.clearTexture(this.rawFrame(), t.handle(), -1, c[0], c[1], c[2], c[3], 0.0);
        }
        if (this.pendingDepth != null) {
            MtlTexture t = this.pendingDepth;
            this.pendingDepth = null;
            Mtl.clearTexture(this.rawFrame(), t.handle(), -1, 0, 0, 0, 0, this.pendingDepthValue);
        }
    }

    public void destroyLater(Destroyable d) { this.frameDestroys.add(d); }

    private void checkNotInPass(String what) {
        if (this.currentPass != null) throw new IllegalStateException("Cannot " + what + " inside a render pass");
    }

    @Override
    public void submit() {
        this.checkNotInPass("submit");
        long f = this.frame();
        for (FrameListener l : this.listeners) l.beforeCommit(f);
        this.transientMemory.endFrame();
        Mtl.frameCommit(f);
        this.frame = 0L;
        this.frameHasWork = false;
        this.destroyQueue.add(new Pending(this.frameIndex, this.frameDestroys));
        this.frameDestroys = new ArrayList<>();
        this.frameIndex++;
        this.runFinishedDestroys();
    }

    /** Waits until frame `index` is done on the GPU; false on timeout. */
    boolean waitFrame(long index, long timeoutNs) {
        if (index <= 0 || this.completedFrame() >= index) {
            this.runFinishedDestroys();
            return true;
        }
        if (index >= this.frameIndex) {
            if (timeoutNs == 0) return false;
            throw new IllegalStateException("Cannot wait for a frame that has not been submitted");
        }
        if (!Mtl.waitFor(this.device.handle(), index, timeoutNs)) return false;
        this.completed = Math.max(this.completed, index);
        this.runFinishedDestroys();
        return true;
    }

    private void runFinishedDestroys() {
        long done = this.completedFrame();
        while (!this.destroyQueue.isEmpty() && this.destroyQueue.peekFirst().frame() <= done) {
            for (Destroyable d : this.destroyQueue.pollFirst().objects()) d.destroy();
        }
    }

    void destroy() {
        if (this.frame != 0L) this.submit();
        Mtl.waitFor(this.device.handle(), this.frameIndex - 1, -1L);
        this.completed = this.frameIndex - 1;
        this.runFinishedDestroys();
        this.frameDestroys.forEach(Destroyable::destroy);
        this.frameDestroys.clear();
        this.transientMemory.destroy();
    }

    @Override
    public TransientMemory transientMemory() { return this.transientMemory; }

    // ---- render passes ----

    @Override
    public RenderPassBackend createRenderPass(RenderPassDescriptor descriptor) {
        this.checkNotInPass("begin a render pass");
        boolean engineDrew = false;
        for (FrameListener l : this.listeners) engineDrew |= l.beforePass(this, descriptor);
        List<RenderPassDescriptor.Attachment<Optional<Vector4fc>>> attachments = descriptor.colorAttachments();
        int n = attachments.size();
        long[] colors = new long[n];
        int[] mips = new int[n];
        float[] clears = new float[Math.max(n, 1) * 4];
        int clearMask = 0, width = 0, height = 0;
        MtlTexture[] colorTextures = new MtlTexture[n];
        for (int i = 0; i < n; i++) {
            var a = attachments.get(i);
            if (a == null) continue;
            MtlTextureView view = (MtlTextureView) a.textureView();
            colorTextures[i] = view.texture();
            colors[i] = view.texture().handle();
            mips[i] = view.baseMipLevel();
            width = view.getWidth(0);
            height = view.getHeight(0);
            if (view.texture() == this.pendingColor && view.texture().getMipLevels() == 1 && view.texture().getDepthOrLayers() == 1) {
                this.pendingColor = null;
                clearMask |= 1 << i;
                System.arraycopy(this.pendingColorValue, 0, clears, i * 4, 4);
            }
            if (a.clearValue().isPresent()) {
                Vector4fc c = a.clearValue().get();
                clearMask |= 1 << i;
                clears[i * 4] = c.x();
                clears[i * 4 + 1] = c.y();
                clears[i * 4 + 2] = c.z();
                clears[i * 4 + 3] = c.w();
            }
        }
        RenderPassDescriptor.Attachment<OptionalDouble> depthAttachment = descriptor.depthAttachment();
        long depth = 0L;
        int depthMip = 0;
        boolean clearDepth = false;
        double depthValue = 0.0;
        MtlTexture depthTexture = null;
        if (depthAttachment != null) {
            MtlTextureView view = (MtlTextureView) depthAttachment.textureView();
            depthTexture = view.texture();
            depth = view.texture().handle();
            depthMip = view.baseMipLevel();
            if (width == 0) {
                width = view.getWidth(0);
                height = view.getHeight(0);
            }
            if (view.texture() == this.pendingDepth && view.texture().getMipLevels() == 1) {
                this.pendingDepth = null;
                clearDepth = true;
                depthValue = this.pendingDepthValue;
            }
            if (depthAttachment.clearValue().isPresent()) {
                clearDepth = true;
                depthValue = depthAttachment.clearValue().getAsDouble();
            }
        }
        String label = this.device.labels() ? descriptor.label().get() : null;
        long enc = Mtl.passBegin(this.frame(), colors, mips, clearMask, clears, depth, depthMip, clearDepth, depthValue, width, height, label);
        this.currentPass = new MtlPass(this.device, this, enc, descriptor, colorTextures, depthTexture, width, height);
        this.currentPass.skipEngineDrawn(engineDrew);
        for (FrameListener l : this.listeners) l.passBegan(this.currentPass, descriptor);
        return this.currentPass;
    }

    @Override
    public void submitRenderPass() {
        if (this.currentPass == null) throw new IllegalStateException("No render pass to submit");
        for (FrameListener l : this.listeners) l.passEnding(this.currentPass);
        this.currentPass.end();
        this.currentPass = null;
    }

    // ---- clears ----

    private static long handle(GpuTexture t) { return ((MtlTexture) t).handle(); }

    @Override
    public void clearColorTexture(GpuTexture texture, Vector4fc color) {
        this.checkNotInPass("clear");
        if (this.pendingColor != null && this.pendingColor != texture) this.flushClears();
        this.pendingColor = (MtlTexture) texture;
        this.pendingColorValue[0] = color.x();
        this.pendingColorValue[1] = color.y();
        this.pendingColorValue[2] = color.z();
        this.pendingColorValue[3] = color.w();
    }

    @Override
    public void clearColorAndDepthTextures(GpuTexture color, Vector4fc clearColor, GpuTexture depth, double clearDepth) {
        this.clearColorTexture(color, clearColor);
        this.clearDepthTexture(depth, clearDepth);
    }

    @Override
    public void clearColorAndDepthTextures(GpuTexture color, Vector4fc clearColor, GpuTexture depth, double clearDepth,
                                           int x, int y, int w, int h, int mip) {
        this.checkNotInPass("clear");
        Mtl.clearRegion(this.frame(), handle(color), handle(depth), mip, x, y, w, h, clearColor.x(), clearColor.y(), clearColor.z(),
            clearColor.w(), (float) clearDepth);
    }

    @Override
    public void clearDepthTexture(GpuTexture texture, double value) {
        this.checkNotInPass("clear");
        if (this.pendingDepth != null && this.pendingDepth != texture) this.flushClears();
        this.pendingDepth = (MtlTexture) texture;
        this.pendingDepthValue = value;
    }

    // ---- copies ----

    @Override
    public void writeToBuffer(GpuBufferSlice destination, ByteBuffer data) {
        this.checkNotInPass("write to a buffer");
        Mtl.writeBuffer(this.frame(), data, ((MtlBuffer) destination.buffer()).handle(), destination.offset());
    }

    @Override
    public void copyToBuffer(GpuBufferSlice source, GpuBufferSlice target) {
        this.checkNotInPass("copy buffers");
        Mtl.copyBuffer(this.frame(), ((MtlBuffer) source.buffer()).handle(), source.offset(), ((MtlBuffer) target.buffer()).handle(),
            target.offset(), source.length());
    }

    @Override
    public void writeToTexture(GpuTexture destination, ByteBuffer source, int mip, int layer, int x, int y, int w, int h) {
        this.checkNotInPass("write to a texture");
        int bpp = MtlFormats.bytesPerTexel(destination.getFormat());
        Mtl.writeTexture(this.frame(), source, (long) w * bpp, handle(destination), layer, mip, x, y, w, h);
    }

    @Override
    public void copyBufferToTexture(GpuBufferSlice source, int sourceX, int sourceY, int sourceWidth, int sourceHeight, GpuTexture destination,
                                    int destX, int destY, int copyWidth, int copyHeight, int mip, int layer) {
        this.checkNotInPass("copy to a texture");
        int bpp = MtlFormats.bytesPerTexel(destination.getFormat());
        long skip = ((long) sourceX + (long) sourceY * sourceWidth) * bpp;
        Mtl.copyBufferToTexture(this.frame(), ((MtlBuffer) source.buffer()).handle(), source.offset() + skip, (long) sourceWidth * bpp,
            (long) sourceWidth * sourceHeight * bpp, handle(destination), layer, mip, destX, destY, copyWidth, copyHeight);
    }

    @Override
    public void copyTextureToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback, int mip) {
        this.copyTextureToBuffer(source, destination, offset, callback, mip, 0, 0, source.getWidth(mip), source.getHeight(mip));
    }

    @Override
    public void copyTextureToBuffer(GpuTexture source, GpuBuffer destination, long offset, Runnable callback, int mip,
                                    int x, int y, int w, int h) {
        this.checkNotInPass("copy from a texture");
        int bpp = MtlFormats.bytesPerTexel(source.getFormat());
        Mtl.copyTextureToBuffer(this.frame(), handle(source), mip, x, y, w, h, ((MtlBuffer) destination).handle(), offset, (long) w * bpp);
        this.destroyLater(callback::run);   // runs once the GPU has written the buffer
    }

    @Override
    public void copyTextureToTexture(GpuTexture source, GpuTexture destination, int mip, int destX, int destY, int sourceX, int sourceY,
                                     int w, int h) {
        this.checkNotInPass("copy textures");
        Mtl.copyTextureToTexture(this.frame(), handle(source), handle(destination), mip, sourceX, sourceY, destX, destY, w, h);
    }

    // ---- sync ----

    @Override
    public GpuFence createFence() {
        // the frame being recorded if it has work, else the last submitted one
        long index = this.frameHasWork || this.frame != 0L ? this.frameIndex : this.frameIndex - 1;
        return new GpuFence() {
            private boolean done;

            @Override
            public boolean awaitCompletion(long timeoutNs) {
                if (!this.done) {
                    if (index >= MtlEncoder.this.frameIndex) {
                        if (timeoutNs == 0L || MtlEncoder.this.currentPass != null) return false;
                        MtlEncoder.this.submit();
                    }
                    this.done = MtlEncoder.this.waitFrame(index, timeoutNs < 0 ? -1L : timeoutNs);
                }
                return this.done;
            }

            @Override
            public void close() { this.done = true; }
        };
    }

    @Override
    public void writeTimestamp(GpuQueryPool pool, int index) {}

    void presentBlit(long drawable, GpuTextureView source, int w, int h) {
        this.checkNotInPass("present");
        Mtl.presentBlit(this.frame(), drawable, ((MtlTextureView) source).handle(), w, h);
    }
}
