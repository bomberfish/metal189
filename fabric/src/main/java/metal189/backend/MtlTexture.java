package metal189.backend;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.backend.common.BaseGpuTexture;

public class MtlTexture extends BaseGpuTexture implements Destroyable {
    private final MtlDevice device;
    private final long handle;
    private boolean closed;
    private int refs = 1;   // the texture itself and each open view

    MtlTexture(MtlDevice device, int usage, String label, GpuFormat format, int width, int height, int depthOrLayers, int mipLevels) {
        super(usage, label, format, width, height, depthOrLayers, mipLevels);
        this.device = device;
        if (!MtlFormats.textureSupported(format)) throw new IllegalArgumentException("Metal has no texture format like " + format);
        this.handle = Mtl.textureCreate(device.handle(), MtlFormats.format(format), width, height, depthOrLayers, mipLevels, usage);
        if (this.handle == 0L) throw new IllegalStateException("Failed to create a " + width + "x" + height + " " + format + " texture '" + label + "'");
        if (!label.isEmpty() && device.labels()) Mtl.setLabel(this.handle, label);
    }

    public long handle() { return this.handle; }

    @Override
    public void destroy() { Mtl.releaseResource(this.device.handle(), this.handle); }

    @Override
    public boolean isClosed() { return this.closed; }

    @Override
    public void close() {
        if (!this.closed) {
            this.closed = true;
            this.unref();
        }
    }

    void ref() { this.refs++; }

    void unref() {
        if (--this.refs == 0) this.device.encoder().destroyLater(this);
    }
}
