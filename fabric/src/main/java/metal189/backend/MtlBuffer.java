package metal189.backend;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.common.BaseGpuBuffer;
import org.lwjgl.system.MemoryUtil;

/** A shared-storage Metal buffer: on Apple silicon the CPU maps the memory the GPU reads. */
public class MtlBuffer extends BaseGpuBuffer implements Destroyable {
    protected final MtlDevice device;
    private final long handle;
    private final long contents;
    private boolean closed;
    private int mappings;

    MtlBuffer(MtlDevice device, long handle, int usage, long size) {
        this(device, handle, Mtl.bufferContents(handle), usage, size);
    }

    protected MtlBuffer(MtlDevice device, long handle, long contents, int usage, long size) {
        super(usage, size);
        this.device = device;
        this.handle = handle;
        this.contents = contents;
    }

    public long handle() { return this.handle; }

    /** CPU address of the buffer's first byte. */
    public long contents() { return this.contents; }

    @Override
    public void destroy() { Mtl.releaseResource(this.device.handle(), this.handle); }

    @Override
    public boolean isClosed() { return this.closed; }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            if (this.mappings != 0) throw new IllegalStateException("Attempt to close a mapped buffer");
            this.device.encoder().destroyLater(this);
        }
    }

    @Override
    public GpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
        if (this.closed) throw new IllegalStateException("Buffer already closed");
        if (!read && !write) throw new IllegalArgumentException("At least read or write must be true");
        if (read && (this.usage() & GpuBuffer.USAGE_MAP_READ) == 0) throw new IllegalStateException("Buffer is not readable");
        if (write && (this.usage() & GpuBuffer.USAGE_MAP_WRITE) == 0) throw new IllegalStateException("Buffer is not writable");
        if (offset < 0 || length < 0 || offset + length > this.size())
            throw new IllegalArgumentException("Cannot map " + length + " bytes at offset " + offset + " of a " + this.size() + " byte buffer");
        if (length > Integer.MAX_VALUE) throw new IllegalArgumentException("Mapping more than 2 GB is not supported");
        this.mappings++;
        boolean[] done = {false};
        return new GpuBufferSlice.MappedView(this.slice(offset, length), MemoryUtil.memByteBuffer(this.contents + offset, (int) length), () -> {
            if (!done[0]) {
                done[0] = true;
                this.mappings--;
            }
        });
    }
}
