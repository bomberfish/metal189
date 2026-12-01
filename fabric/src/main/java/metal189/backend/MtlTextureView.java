package metal189.backend;

import com.mojang.renderpearl.backend.common.BaseGpuTextureView;

public class MtlTextureView extends BaseGpuTextureView implements Destroyable {
    private final MtlDevice device;
    private final long handle;
    private boolean closed;

    MtlTextureView(MtlDevice device, MtlTexture texture, int baseMipLevel, int mipLevels) {
        super(texture, baseMipLevel, mipLevels);
        this.device = device;
        this.handle = Mtl.textureView(texture.handle(), baseMipLevel, mipLevels);
        if (this.handle == 0L) throw new IllegalStateException("Failed to create a view of " + texture.getLabel());
        texture.ref();
    }

    /** The view (its mip range only), for sampling. */
    public long handle() { return this.handle; }

    @Override
    public MtlTexture texture() { return (MtlTexture) super.texture(); }

    @Override
    public void destroy() { Mtl.release(this.handle); }

    @Override
    public boolean isClosed() { return this.closed; }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.device.encoder().destroyLater(this);
            this.texture().unref();
        }
    }
}
