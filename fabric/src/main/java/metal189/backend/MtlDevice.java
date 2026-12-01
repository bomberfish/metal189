package metal189.backend;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.DeviceFeatures;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.DeviceLimits;
import com.mojang.renderpearl.api.device.DeviceType;
import com.mojang.renderpearl.api.device.HintsAndWorkarounds;
import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** The Metal 4 device behind Minecraft's GpuDevice. */
public class MtlDevice implements GpuDeviceBackend {
    private static volatile @Nullable MtlDevice current;

    private final long handle;
    private final boolean labels;
    private final DeviceInfo info;
    private final MtlEncoder encoder;
    private final boolean rayTracing;
    private final Int2LongOpenHashMap depthStates = new Int2LongOpenHashMap();
    private final Map<TexelKey, Long> texelViews = new HashMap<>();
    private long texelViewsFrame = -1;

    private record TexelKey(long buffer, long offset, long length, int format) {}

    MtlDevice(long handle, boolean labels) {
        this.handle = handle;
        this.labels = labels;
        String name = Mtl.deviceName(handle);
        long[] limits = Mtl.deviceLimits(handle);
        this.rayTracing = limits[2] != 0;
        this.info = new DeviceInfo(
            name, "Apple", "Metal 4 (metal189)", true, "Metal", 1.0f,
            new DeviceLimits(16, 256, (int) limits[3], limits[0], Integer.MAX_VALUE, 8, Integer.MAX_VALUE),
            new DeviceFeatures(true, true, true, false, true, true, true, true),
            Set.of("Metal4", this.rayTracing ? "HardwareRayTracing" : "SoftwareRayTracing"),
            new HintsAndWorkarounds(false, false, false, false),
            DeviceType.INTEGRATED
        );
        this.encoder = new MtlEncoder(this);
        current = this;
    }

    /** The device the game renders with, or null when it is not on the Metal backend. */
    public static @Nullable MtlDevice current() { return current; }

    public long handle() { return this.handle; }
    public boolean labels() { return this.labels; }
    public MtlEncoder encoder() { return this.encoder; }
    /** Hardware-accelerated ray tracing (M3 and later). */
    public boolean rayTracing() { return this.rayTracing; }

    @Override
    public DeviceInfo getDeviceInfo() { return this.info; }

    @Override
    public void close() {
        if (current == this) current = null;
        this.encoder.destroy();
        this.depthStates.values().forEach(Mtl::release);
        Mtl.deviceDestroy(this.handle);
    }

    @Override
    public GpuSurfaceBackend createSurface(long window, BooleanSupplier isIconified) { return new MtlSurface(this, window); }

    @Override
    public CommandEncoderBackend createCommandEncoder() { return this.encoder; }

    @Override
    public GpuSampler createSampler(AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int maxAnisotropy, OptionalDouble maxLod) {
        return new MtlSampler(this, u, v, min, mag, maxAnisotropy, maxLod);
    }

    @Override
    public GpuTexture createTexture(@Nullable String label, int usage, GpuFormat format, int width, int height, int depthOrLayers, int mipLevels) {
        return new MtlTexture(this, usage, label != null ? label : "", format, width, height, depthOrLayers, mipLevels);
    }

    @Override
    public GpuTextureView createTextureView(GpuTexture texture, int baseMipLevel, int mipLevels) {
        return new MtlTextureView(this, (MtlTexture) texture, baseMipLevel, mipLevels);
    }

    @Override
    public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size) {
        long h = Mtl.bufferCreate(this.handle, size);
        if (h == 0L) throw new IllegalStateException("Failed to allocate a " + size + " byte buffer");
        if (label != null && this.labels) Mtl.setLabel(h, label.get());
        return new MtlBuffer(this, h, usage, size);
    }

    @Override
    public GpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer data) {
        MtlBuffer b = (MtlBuffer) this.createBuffer(label, usage, data.remaining());
        // no recorded GPU work can use a new buffer yet: fill it directly
        MemoryUtil.memCopy(MemoryUtil.memAddress(data), b.contents(), data.remaining());
        return b;
    }

    @Override
    public List<String> getLastDebugMessages() { return List.of(); }

    @Override
    public boolean isDebuggingEnabled() { return this.labels; }

    @Override
    public BackendRenderPipeline.Pending compilePipeline(BackendRenderPipeline.CreateInfo info) {
        MtlPipeline p = MtlPipeline.compile(this, info);
        return () -> p;
    }

    @Override
    public GpuQueryPool createTimestampQueryPool(int size) { return new MtlQueryPool(size); }

    @Override
    public long getTimestampCalibrationOffset() { return 0L; }

    synchronized long depthState(int compare, boolean write) {
        int key = compare << 1 | (write ? 1 : 0);
        long s = this.depthStates.get(key);
        if (s == 0L) {
            s = Mtl.depthState(this.handle, compare, write);
            this.depthStates.put(key, s);
        }
        return s;
    }

    /** A texture-buffer view of a slice, cached for the frame being recorded. */
    long texelView(GpuBufferSlice slice, @Nullable GpuFormat format) {
        if (format == null) throw new IllegalStateException("Texel buffer uniform without a format");
        long frame = this.encoder.frameIndex();
        if (frame != this.texelViewsFrame) {
            this.texelViews.clear();
            this.texelViewsFrame = frame;
        }
        MtlBuffer buffer = (MtlBuffer) slice.buffer();
        int fmt = MtlFormats.format(format);
        TexelKey key = new TexelKey(buffer.handle(), slice.offset(), slice.length(), fmt);
        Long cached = this.texelViews.get(key);
        if (cached != null) return cached;
        long h = buffer.handle(), offset = slice.offset();
        long alignment = Mtl.texelAlignment(this.handle, fmt);
        if (offset % alignment != 0L) {
            // Metal wants aligned texture-buffer offsets: copy into an aligned transient slice
            GpuBufferSlice.MappedView copy = this.encoder.transientMemory().allocateGpuMapped(slice.length(), alignment, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER);
            MemoryUtil.memCopy(buffer.contents() + offset, MemoryUtil.memAddress(copy.data()), slice.length());
            h = ((MtlBuffer) copy.slice().buffer()).handle();
            offset = copy.slice().offset();
        }
        long view = Mtl.texelView(h, offset, slice.length(), fmt);
        if (view == 0L) throw new IllegalStateException("Failed to create a texel buffer view (" + format + ", " + slice.length() + " bytes)");
        this.encoder.destroyLater(() -> Mtl.release(view));
        this.texelViews.put(key, view);
        return view;
    }
}
