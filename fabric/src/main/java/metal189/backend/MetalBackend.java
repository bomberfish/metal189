package metal189.backend;

import com.mojang.renderpearl.api.device.BackendCreationException;
import com.mojang.renderpearl.api.device.GpuBackend;
import com.mojang.renderpearl.api.device.GpuDebugOptions;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import org.jspecify.annotations.Nullable;
import org.lwjgl.sdl.SDLVideo;

/** The Metal 4 backend: tried before Minecraft's OpenGL and Vulkan backends, which remain the fallbacks. */
public class MetalBackend implements GpuBackend {
    /** Why this machine cannot use it, or null when it can. */
    public static @Nullable String unsupportedReason() {
        String os = System.getProperty("os.name", "");
        if (!os.startsWith("Mac")) return "it needs macOS (this is " + os + ")";
        String arch = System.getProperty("os.arch", "");
        if (!arch.equals("aarch64") && !arch.equals("arm64")) return "it needs Apple silicon and an arm64 Java (this Java is " + arch + ")";
        try {
            if (Integer.parseInt(System.getProperty("os.version", "26").split("\\.")[0]) < 26) {
                return "Metal 4 needs macOS 26 or newer (this is " + System.getProperty("os.version") + ")";
            }
        } catch (NumberFormatException ignored) {
            // unknown version string: try, and fall back if the device cannot be created
        }
        return null;
    }

    @Override
    public String getName() { return "Metal"; }

    @Override
    public void loadLibrary() throws BackendCreationException {
        try {
            Mtl.load();
        } catch (Throwable t) {
            throw new BackendCreationException("Cannot load metal189's native library: " + t, BackendCreationException.Reason.PLATFORM_ERROR);
        }
    }

    @Override
    public void unloadLibrary() {}

    @Override
    public long createWindow(@Nullable String title, int width, int height, long flags) {
        // test runs open their window in the background, without taking focus from what the user is doing
        if (metal189.test.TestDriver.active()) org.lwjgl.sdl.SDLHints.SDL_SetHint("SDL_WINDOW_ACTIVATE_WHEN_SHOWN", "0");
        // Retina Resolution off (the default): no high pixel density, so the window's backing store
        // and Minecraft's framebuffer are in points (1x) and macOS scales the result up. At 2x a
        // large display means a 5-6K framebuffer, which costs far more than it shows.
        metal189.config.FabricPlatform.load();
        if (!metal189.config.Config.retina) flags &= ~SDLVideo.SDL_WINDOW_HIGH_PIXEL_DENSITY;
        return SDLVideo.SDL_CreateWindow(title, width, height, SDLVideo.SDL_WINDOW_METAL | flags);
    }

    @Override
    public GpuDevice createDevice(GpuDebugOptions debug) throws BackendCreationException {
        long handle;
        try {
            handle = Mtl.deviceCreate();
        } catch (RuntimeException e) {
            throw new BackendCreationException(e.getMessage(), BackendCreationException.Reason.PLATFORM_ERROR);
        }
        MtlDevice device = new MtlDevice(handle, debug.useLabels());
        Mtl.LOG.info("metal189: Metal 4 device {} (hardware ray tracing: {})", device.getDeviceInfo().name(), device.rayTracing());
        metal189.config.FabricPlatform.load();
        metal189.world.WorldRender.attach(device);
        return new FrontendGpuDevice(device);
    }
}
