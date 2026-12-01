package metal189.backend;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * One render command encoder. Bindings are cached and sent to the frame's argument table only
 * when they change, right before a draw.
 */
public class MtlPass implements RenderPassBackend {
    public static final int MAX_UNIFORMS = 15;

    private final MtlDevice device;
    private final MtlEncoder encoder;
    private long enc;
    private final RenderPassDescriptor descriptor;
    private final MtlTexture[] colorTargets;
    private final @Nullable MtlTexture depthTarget;
    private final int width, height;
    private int debugGroups;

    private @Nullable MtlPipeline pipeline;
    private @Nullable MtlPipeline appliedPipeline;
    private final Object[] uniforms = new Object[MAX_UNIFORMS];
    private int dirty;
    // what the argument table holds (kinds 0 none, 1 buffer, 2 texture + sampler, 3 texture)
    private final int[] kinds = new int[MAX_UNIFORMS];
    private final long[] objects = new long[MAX_UNIFORMS];
    private final long[] samplers = new long[MAX_UNIFORMS];
    private final long[] offsets = new long[MAX_UNIFORMS];
    private final int[] outKinds = new int[MAX_UNIFORMS];

    private final GpuBufferSlice[] vertexBuffers = new GpuBufferSlice[16];
    private final long[] vbHandles = new long[16];
    private final long[] vbOffsets = new long[16];
    private @Nullable MtlBuffer indexBuffer;
    private int indexType, indexSize;
    private int sx, sy, sw = -1, sh = -1;
    private boolean skipEngine;   // the engine drew this pass's terrain and clouds

    MtlPass(MtlDevice device, MtlEncoder encoder, long enc, RenderPassDescriptor descriptor, MtlTexture[] colorTargets,
            @Nullable MtlTexture depthTarget, int width, int height) {
        this.device = device;
        this.encoder = encoder;
        this.enc = enc;
        this.descriptor = descriptor;
        this.colorTargets = colorTargets;
        this.depthTarget = depthTarget;
        this.width = width;
        this.height = height;
        this.disableScissor();
    }

    public long encoder() { return this.enc; }

    void skipEngineDrawn(boolean skip) { this.skipEngine = skip; }

    private boolean skipped() { return this.skipEngine && this.pipeline != null && this.pipeline.engineDrawn(); }
    public RenderPassDescriptor descriptor() { return this.descriptor; }
    public MtlTexture[] colorTargets() { return this.colorTargets; }
    public @Nullable MtlTexture depthTarget() { return this.depthTarget; }
    public int width() { return this.width; }
    public int height() { return this.height; }
    public @Nullable MtlPipeline pipeline() { return this.pipeline; }
    public Object uniform(int index) { return this.uniforms[index]; }
    public @Nullable GpuBufferSlice vertexBuffer(int slot) { return this.vertexBuffers[slot]; }
    public @Nullable MtlBuffer indexBuffer() { return this.indexBuffer; }
    public int indexType() { return this.indexType; }

    void end() {
        Mtl.passEnd(this.enc);
        this.enc = 0L;
    }

    /**
     * Ends this encoder and continues on a new one over the same targets (contents loaded), after
     * `between` has encoded work of its own. The pass's state is applied again.
     */
    public void split(Runnable between) {
        Mtl.passEnd(this.enc);
        between.run();
        long[] colors = new long[this.colorTargets.length];
        int[] mips = new int[colors.length];
        for (int i = 0; i < colors.length; i++) colors[i] = this.colorTargets[i] != null ? this.colorTargets[i].handle() : 0L;
        this.enc = Mtl.passBegin(this.encoder.frame(), colors, mips, 0, new float[Math.max(colors.length, 1) * 4],
            this.depthTarget != null ? this.depthTarget.handle() : 0L, 0, false, 0.0, this.width, this.height, null);
        this.appliedPipeline = null;
        Arrays.fill(this.kinds, 0);
        this.dirty = (1 << MAX_UNIFORMS) - 1;
        if (this.sw >= 0) Mtl.passScissor(this.enc, this.sx, this.sy, this.sw, this.sh);
        for (int s = 0; s < 16; s++) if (this.vbHandles[s] != 0L) Mtl.passVertexBuffer(this.enc, s, this.vbHandles[s], this.vbOffsets[s]);
    }

    @Override
    public void pushDebugGroup(Supplier<String> label) {
        this.debugGroups++;
        if (this.device.labels()) Mtl.passPushDebug(this.enc, label.get());
    }

    @Override
    public void popDebugGroup() {
        if (this.debugGroups == 0) throw new IllegalStateException("Can't pop more debug groups than were pushed");
        this.debugGroups--;
        if (this.device.labels()) Mtl.passPopDebug(this.enc);
    }

    @Override
    public void setPipeline(BackendRenderPipeline pipeline) {
        if (!(pipeline instanceof MtlPipeline p)) throw new IllegalArgumentException("Pipeline must be an MtlPipeline");
        this.pipeline = p;
        // the frontend binds the uniforms again after each pipeline change
        Arrays.fill(this.uniforms, null);
        this.dirty = (1 << MAX_UNIFORMS) - 1;
    }

    private void applyPipeline() {
        MtlPipeline p = this.pipeline;
        if (p != null && p != this.appliedPipeline) {
            Mtl.passSetPipeline(this.enc, p.state(), p.depthState(), p.cull(), p.wireframe(), p.depthBias(), p.depthSlope());
            this.appliedPipeline = p;
        }
    }

    @Override
    public void setUniform(int index, @Nullable Object value) {
        if (this.uniforms[index] != value) {
            this.uniforms[index] = value;
            this.dirty |= 1 << index;
        }
    }

    @Override
    public void pushConstants(ByteBuffer value) {
        if (this.pipeline != null && this.pipeline.pushConstantSize() > 0) Mtl.passPushConstants(this.enc, value);
    }

    @Override
    public void enableScissor(int x, int y, int w, int h) {
        if (x == this.sx && y == this.sy && w == this.sw && h == this.sh) return;
        this.sx = x;
        this.sy = y;
        this.sw = w;
        this.sh = h;
        Mtl.passScissor(this.enc, x, y, w, h);
    }

    @Override
    public void disableScissor() {
        RenderPass.RenderArea a = this.descriptor.renderArea();
        if (a != null) this.enableScissor(a.x(), a.y(), a.width(), a.height());
        else this.enableScissor(0, 0, this.width, this.height);
    }

    @Override
    public void setVertexBuffer(int slot, @Nullable GpuBufferSlice vb) {
        this.vertexBuffers[slot] = vb;
        if (vb == null) return;
        long h = ((MtlBuffer) vb.buffer()).handle();
        if (this.vbHandles[slot] == h && this.vbOffsets[slot] == vb.offset()) return;
        this.vbHandles[slot] = h;
        this.vbOffsets[slot] = vb.offset();
        Mtl.passVertexBuffer(this.enc, slot, h, vb.offset());
    }

    @Override
    public void setIndexBuffer(GpuBuffer indexBuffer, IndexType type) {
        this.indexBuffer = (MtlBuffer) indexBuffer;
        this.indexType = type == IndexType.INT ? 1 : 0;
        this.indexSize = type.bytes;
    }

    private void flush() {
        this.applyPipeline();
        MtlPipeline p = this.pipeline;
        if (p == null || this.dirty == 0) return;
        int count = p.uniformCount();
        boolean changed = false;
        Arrays.fill(this.outKinds, 0);
        for (int i = 0; i < count; i++) {
            if ((this.dirty & (1 << i)) == 0 || !p.uniformUsed(i)) continue;
            Object value = this.uniforms[i];
            if (value == null) throw new IllegalStateException("Missing uniform " + p.uniformName(i) + " for " + p.name());
            int kind;
            long obj, sampler = 0L, offset = 0L;
            UniformType type = p.uniformType(i);
            if (type == UniformType.UNIFORM_BUFFER) {
                GpuBufferSlice s = (GpuBufferSlice) value;
                kind = 1;
                obj = ((MtlBuffer) s.buffer()).handle();
                offset = s.offset();
            } else if (type == UniformType.COMBINED_IMAGE_SAMPLER) {
                TextureViewAndSampler tvs = (TextureViewAndSampler) value;
                kind = 2;
                obj = ((MtlTextureView) tvs.view()).handle();
                sampler = ((MtlSampler) tvs.sampler()).handle();
            } else {
                kind = 3;
                obj = this.device.texelView((GpuBufferSlice) value, p.uniformFormat(i));
            }
            if (this.kinds[i] == kind && this.objects[i] == obj && this.samplers[i] == sampler && this.offsets[i] == offset) continue;
            this.kinds[i] = kind;
            this.objects[i] = obj;
            this.samplers[i] = sampler;
            this.offsets[i] = offset;
            this.outKinds[i] = kind;
            changed = true;
        }
        if (changed) Mtl.passBind(this.enc, count, this.outKinds, this.objects, this.samplers, this.offsets);
        this.dirty = 0;
    }

    private MtlBuffer requireIndexBuffer() {
        if (this.indexBuffer == null) throw new IllegalStateException("Indexed draw without an index buffer");
        return this.indexBuffer;
    }

    // ---- draws ----

    @Override
    public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        if (this.skipped()) return;
        this.flush();
        if (this.pipeline != null && this.pipeline.fan()) {
            this.drawFan(null, 0L, vertexCount, instanceCount, firstVertex, firstInstance);
            return;
        }
        Mtl.passDraw(this.enc, this.primitive(), firstVertex, vertexCount, instanceCount, firstInstance);
    }

    @Override
    public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int vertexOffset, int firstInstance) {
        if (this.skipped()) return;
        this.flush();
        MtlBuffer ib = this.requireIndexBuffer();
        if (this.pipeline != null && this.pipeline.fan()) {
            this.drawFan(ib, (long) firstIndex * this.indexSize, indexCount, instanceCount, vertexOffset, firstInstance);
            return;
        }
        Mtl.passDrawIndexed(this.enc, this.primitive(), indexCount, this.indexType, ib.handle(), (long) firstIndex * this.indexSize,
            instanceCount, vertexOffset, firstInstance);
    }

    @Override
    public void multiDrawIndexed(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
        if (this.skipped()) return;
        this.flush();
        MtlBuffer ib = this.requireIndexBuffer();
        Mtl.passMultiDrawIndexed(this.enc, this.primitive(), MemorySegment.ofBuffer(drawParameters), drawCount, this.indexType, ib.handle(),
            instanceCount, firstInstance);
    }

    @Override
    public void multiDrawIndexed(PointerBuffer firstIndexOffsets, IntBuffer indexCounts, IntBuffer vertexOffsets, int drawCount) {
        throw new UnsupportedOperationException("The Metal backend has no separate multi-draw");
    }

    @Override
    public void drawIndexedIndirect(GpuBufferSlice commands, int drawCount) {
        if (this.skipped()) return;
        this.flush();
        MtlBuffer ib = this.requireIndexBuffer();
        Mtl.passDrawIndexedIndirect(this.enc, this.primitive(), this.indexType, ib.handle(), ((MtlBuffer) commands.buffer()).handle(),
            commands.offset(), drawCount, 20);
    }

    @Override
    public void multiDraw(IntBuffer drawParameters, int instanceCount, int firstInstance, int drawCount) {
        if (this.skipped()) return;
        this.flush();
        Mtl.passMultiDraw(this.enc, this.primitive(), MemorySegment.ofBuffer(drawParameters), drawCount, instanceCount, firstInstance);
    }

    @Override
    public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
        throw new UnsupportedOperationException("The Metal backend has no separate multi-draw");
    }

    @Override
    public void drawIndirect(GpuBufferSlice commands, int drawCount) {
        if (this.skipped()) return;
        this.flush();
        Mtl.passDrawIndirect(this.enc, this.primitive(), ((MtlBuffer) commands.buffer()).handle(), commands.offset(), drawCount, 16);
    }

    @Override
    public void writeTimestamp(GpuQueryPool pool, int index) {}

    private int primitive() { return this.pipeline != null ? this.pipeline.primitive() : MtlFormats.PRIM_TRIANGLES; }

    /** Metal has no fans: expands one into a triangle list (only a few sky draws use them). */
    private void drawFan(@Nullable MtlBuffer source, long sourceOffset, int count, int instances, int baseVertex, int baseInstance) {
        int triangles = count - 2;
        if (triangles <= 0) return;
        GpuBufferSlice.MappedView view = this.encoder.transientMemory().allocateGpuMapped((long) triangles * 12, 4L, GpuBuffer.USAGE_INDEX);
        IntBuffer out = view.data().asIntBuffer();
        long src = source != null ? source.contents() + sourceOffset : 0L;
        for (int t = 0; t < triangles; t++) {
            out.put(this.fanIndex(source, src, 0));
            out.put(this.fanIndex(source, src, t + 1));
            out.put(this.fanIndex(source, src, t + 2));
        }
        GpuBufferSlice s = view.slice();
        Mtl.passDrawIndexed(this.enc, MtlFormats.PRIM_TRIANGLES, triangles * 3, 1, ((MtlBuffer) s.buffer()).handle(), s.offset(), instances,
            baseVertex, baseInstance);
    }

    private int fanIndex(@Nullable MtlBuffer source, long src, int i) {
        if (source == null) return i;
        return this.indexSize == 4 ? MemoryUtil.memGetInt(src + 4L * i) : Short.toUnsignedInt(MemoryUtil.memGetShort(src + 2L * i));
    }
}
