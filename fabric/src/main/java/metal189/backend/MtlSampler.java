package metal189.backend;

import com.mojang.renderpearl.api.textures.AddressMode;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import java.util.OptionalDouble;

public class MtlSampler implements GpuSampler, Destroyable {
    private final MtlDevice device;
    private final long handle;
    private final AddressMode addressModeU, addressModeV;
    private final FilterMode minFilter, magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    private boolean closed;

    MtlSampler(MtlDevice device, AddressMode u, AddressMode v, FilterMode min, FilterMode mag, int maxAnisotropy, OptionalDouble maxLod) {
        this.device = device;
        this.addressModeU = u;
        this.addressModeV = v;
        this.minFilter = min;
        this.magFilter = mag;
        this.maxAnisotropy = maxAnisotropy;
        this.maxLod = maxLod;
        float lod = (float) maxLod.orElse(1000.0);
        this.handle = Mtl.samplerCreate(device.handle(), u == AddressMode.REPEAT ? 0 : 1, v == AddressMode.REPEAT ? 0 : 1,
            min == FilterMode.NEAREST ? 0 : 1, mag == FilterMode.NEAREST ? 0 : 1, 2, lod, maxAnisotropy);
    }

    public long handle() { return this.handle; }

    @Override
    public void destroy() { Mtl.release(this.handle); }

    @Override
    public boolean isClosed() { return this.closed; }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.device.encoder().destroyLater(this);
        }
    }

    @Override public AddressMode getAddressModeU() { return this.addressModeU; }
    @Override public AddressMode getAddressModeV() { return this.addressModeV; }
    @Override public FilterMode getMinFilter() { return this.minFilter; }
    @Override public FilterMode getMagFilter() { return this.magFilter; }
    @Override public int getMaxAnisotropy() { return this.maxAnisotropy; }
    @Override public OptionalDouble getMaxLod() { return this.maxLod; }
}
