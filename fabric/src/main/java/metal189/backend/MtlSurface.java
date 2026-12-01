package metal189.backend;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.device.SurfaceException;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.GpuSurfaceBackend;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import org.lwjgl.sdl.SDLError;
import org.lwjgl.sdl.SDLMetal;

/** Presents through the CAMetalLayer of a Metal view SDL attaches to the game window. */
public class MtlSurface implements GpuSurfaceBackend {
    private static final Set<GpuSurface.PresentMode> MODES = EnumSet.of(GpuSurface.PresentMode.FIFO, GpuSurface.PresentMode.IMMEDIATE,
        GpuSurface.PresentMode.MAILBOX);

    private final MtlDevice device;
    private final long view;
    private final long layer;
    private int width, height;
    private long drawable;

    MtlSurface(MtlDevice device, long window) {
        this.device = device;
        this.view = SDLMetal.SDL_Metal_CreateView(window);
        if (this.view == 0L) throw new IllegalStateException("Cannot create a Metal view: " + SDLError.SDL_GetError());
        this.layer = SDLMetal.SDL_Metal_GetLayer(this.view);
        Mtl.layerSetup(device.handle(), this.layer);
    }

    @Override
    public void configure(GpuSurface.Configuration config) throws SurfaceException {
        this.width = config.width();
        this.height = config.height();
        boolean vsync = config.presentMode() == GpuSurface.PresentMode.FIFO || config.presentMode() == GpuSurface.PresentMode.FIFO_RELAXED;
        Mtl.layerConfigure(this.layer, this.width, this.height, vsync);
    }

    @Override
    public boolean isSuboptimal() { return false; }

    @Override
    public void acquireNextTexture() throws SurfaceException {
        this.drawable = Mtl.layerNextDrawable(this.layer);
    }

    @Override
    public void blitFromTexture(CommandEncoderBackend encoder, GpuTextureView view) {
        if (this.drawable == 0L) return;   // no drawable this frame: rendered, not shown
        int w = Math.min(this.width, view.getWidth(0)), h = Math.min(this.height, view.getHeight(0));
        ((MtlEncoder) encoder).presentBlit(this.drawable, view, w, h);
    }

    @Override
    public void present() {
        // presentation was scheduled when the frame was committed (backend.mm mb_frame_commit)
        if (this.drawable != 0L) {
            Mtl.release(this.drawable);
            this.drawable = 0L;
        }
    }

    @Override
    public Collection<GpuSurface.PresentMode> supportedPresentModes() { return MODES; }

    @Override
    public void close() {
        this.present();
        SDLMetal.SDL_Metal_DestroyView(this.view);
    }
}
