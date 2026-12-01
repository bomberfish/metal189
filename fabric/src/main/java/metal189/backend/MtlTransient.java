package metal189.backend;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.buffers.TransientMemory;
import com.mojang.renderpearl.backend.util.TransientBlockAllocator;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.lwjgl.system.MemoryUtil;

/**
 * Per-frame bump allocation. With unified memory, staging, GPU and GPU-mapped allocations all
 * come from one pool of shared-storage blocks, recycled once the frame that used them is done.
 */
public class MtlTransient implements TransientMemory {
    private static final long BLOCK_SIZE = 4L << 20;
    private static final long MAX_ALIGNMENT = 4096L;
    private static final int SPARE_BLOCKS = 16;

    private final MtlDevice device;
    private final ArrayDeque<Block> spare = new ArrayDeque<>();
    private final TransientBlockAllocator<TransientBlockAllocator.Allocator.CpuBlock> cpu =
        new TransientBlockAllocator<>(BLOCK_SIZE, 16L, TransientBlockAllocator.Allocator.CpuBlock.memalloc());
    private final TransientBlockAllocator<Block> gpu;
    private long generation;

    record Block(long handle, long contents, long size) implements TransientBlockAllocator.Allocator.Block {
        @Override
        public boolean suboptimal() { return false; }
    }

    MtlTransient(MtlDevice device) {
        this.device = device;
        // Blocks of the usual size are kept and reused: freeing and reallocating them every frame
        // churns memory the GPU may still be holding.
        this.gpu = new TransientBlockAllocator<>(BLOCK_SIZE, MAX_ALIGNMENT, TransientBlockAllocator.Allocator.create(size -> {
            if (size == BLOCK_SIZE && !this.spare.isEmpty()) return this.spare.pop();
            long h = Mtl.bufferCreate(device.handle(), size);
            if (h == 0L) throw new IllegalStateException("Failed to allocate a " + size + " byte transient buffer");
            return new Block(h, Mtl.bufferContents(h), size);
        }, block -> {
            if (block.size() == BLOCK_SIZE && this.spare.size() < SPARE_BLOCKS) this.spare.push(block);
            else Mtl.releaseResource(device.handle(), block.handle());
        }));
    }

    /** Called at each submit: this frame's blocks return to the pool once the GPU has finished it. */
    void endFrame() {
        this.cpu.rotate().run();
        this.device.encoder().destroyLater(this.gpu.rotate()::run);
        this.generation++;
    }

    void destroy() {
        this.cpu.close();
        this.gpu.close();
        while (!this.spare.isEmpty()) Mtl.releaseResource(this.device.handle(), this.spare.pop().handle());
    }

    @Override
    public ByteBuffer allocateCpu(long size, long alignment, long minimumAllocation, long elementSize) {
        var a = this.cpu.allocate(size, alignment, minimumAllocation, elementSize);
        return MemoryUtil.memByteBuffer(a.block().address() + a.offset(), (int) a.size());
    }

    private GpuBufferSlice.MappedView allocate(long size, long alignment, int usage, long minimumAllocation, long elementSize) {
        var a = this.gpu.allocate(size, alignment, minimumAllocation, elementSize);
        Block b = a.block();
        Slice buffer = new Slice(b, usage, this.generation);
        ByteBuffer data = MemoryUtil.memByteBuffer(b.contents() + a.offset(), (int) a.size());
        return new GpuBufferSlice.MappedView(new GpuBufferSlice(buffer, a.offset(), a.size()), data, () -> {});
    }

    @Override
    public GpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long minimumAllocation, long elementSize) {
        return this.allocate(size, alignment, usage, minimumAllocation, elementSize);
    }

    @Override
    public GpuBufferSlice allocateGpu(long size, long alignment, int usage, long minimumAllocation, long elementSize) {
        return this.allocate(size, alignment, usage, minimumAllocation, elementSize).slice();
    }

    @Override
    public GpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long minimumAllocation, long elementSize) {
        return this.allocate(size, alignment, usage, minimumAllocation, elementSize);
    }

    @Override
    public GpuBufferSlice uploadStaging(List<ByteBuffer> data, long alignment, int usage, long minimumAllocation, long elementSize) {
        return this.upload(data, alignment, usage, minimumAllocation, elementSize);
    }

    @Override
    public GpuBufferSlice uploadGpu(List<ByteBuffer> data, long alignment, int usage, long minimumAllocation, long elementSize) {
        return this.upload(data, alignment, usage, minimumAllocation, elementSize);
    }

    private static long roundUp(long v, long a) { return (v + a - 1) / a * a; }

    private GpuBufferSlice upload(List<ByteBuffer> data, long alignment, int usage, long minimumAllocation, long elementSize) {
        long total = 0;
        for (ByteBuffer b : data) total = roundUp(total + b.remaining(), alignment);
        GpuBufferSlice.MappedView m = this.allocate(total, alignment, usage, Math.min(minimumAllocation, total), elementSize);
        long dst = MemoryUtil.memAddress(m.data());
        long length = m.slice().length();
        long offset = 0;
        for (ByteBuffer b : data) {
            if (offset >= length) break;
            MemoryUtil.memCopy(MemoryUtil.memAddress(b), dst + offset, Math.min(length - offset, b.remaining()));
            offset = roundUp(offset + b.remaining(), alignment);
        }
        return m.slice();
    }

    @Override
    public List<GpuBufferSlice> multiUploadStaging(List<ByteBuffer> data, long alignment, int usage) {
        return this.multiUpload(data, alignment, usage);
    }

    @Override
    public List<GpuBufferSlice> multiUploadGpu(List<ByteBuffer> data, long alignment, int usage) {
        return this.multiUpload(data, alignment, usage);
    }

    private List<GpuBufferSlice> multiUpload(List<ByteBuffer> data, long alignment, int usage) {
        List<GpuBufferSlice> out = new ArrayList<>(data.size());
        for (ByteBuffer source : data) {
            GpuBufferSlice.MappedView v = this.allocate(source.remaining(), alignment, usage, source.remaining(), 1L);
            MemoryUtil.memCopy(source, v.data());
            out.add(v.slice());
        }
        return out;
    }

    /** A slice of a pooled block, valid for the frame it was allocated in. */
    private final class Slice extends MtlBuffer {
        private final long sliceGeneration;
        private boolean closed;

        Slice(Block block, int usage, long generation) {
            super(MtlTransient.this.device, block.handle(), block.contents(), usage, block.size());
            this.sliceGeneration = generation;
        }

        @Override
        public void destroy() {}

        @Override
        public boolean isClosed() {
            if (!this.closed) this.closed = this.sliceGeneration < MtlTransient.this.generation;
            return this.closed;
        }

        @Override
        public void close() { this.closed = true; }

        @Override
        public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new IllegalStateException("Cannot map a transient buffer");
        }

        @Override
        public GpuBufferSlice slice(long offset, long length) { throw new IllegalStateException("Cannot slice a transient buffer"); }

        @Override
        public GpuBufferSlice slice() { throw new IllegalStateException("Cannot slice a transient buffer"); }
    }
}
