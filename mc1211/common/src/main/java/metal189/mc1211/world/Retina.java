package metal189.mc1211.world;

import com.mojang.blaze3d.platform.Window;
import metal189.config.Config;
import metal189.mc1211.Metal189;
import metal189.mc1211.mixin.WindowAccessor;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Retina Resolution (off by default, as on 26.3): Minecraft renders at the window's size in
 * points, a quarter of the pixels of a Retina framebuffer, and the finished frame is stretched to
 * the real framebuffer when shown (RenderTargetMixin). NeoForge opens the window before any mod
 * loads, so instead of a window hint this changes the framebuffer size Minecraft is told
 * (WindowMixin).
 */
public final class Retina {
    private Retina() {}

    private static Boolean applied;

    /** Render at 1x. */
    public static boolean lowered() { return Metal189.ok() && !Config.retina; }

    /** A framebuffer size Minecraft is about to use: the window's size in points when lowered. */
    public static int[] adjust(long window, int w, int h) {
        if (!lowered() || window == 0L) return new int[] {w, h};
        int[] pw = new int[1], ph = new int[1];
        GLFW.glfwGetWindowSize(window, pw, ph);
        return pw[0] > 0 && ph[0] > 0 ? new int[] {Math.min(w, pw[0]), Math.min(h, ph[0])} : new int[] {w, h};
    }

    /** The window's real framebuffer size (for the final blit to the screen). */
    public static int[] realFramebuffer(Window window) {
        int[] fw = new int[1], fh = new int[1];
        GLFW.glfwGetFramebufferSize(window.getWindow(), fw, fh);
        return new int[] {fw[0], fh[0]};
    }

    /**
     * Each frame (render thread, Minecraft.runTick): Minecraft's framebuffer follows the setting,
     * at the first frame (NeoForge sized it before metal189 loaded) and whenever it changes.
     */
    public static void tick(Minecraft mc) {
        boolean now = lowered();
        if (applied != null && applied == now) return;
        applied = now;
        if (mc.getWindow() == null) return;
        ((WindowAccessor) (Object) mc.getWindow()).metal189$refreshFramebufferSize();
        mc.resizeDisplay();
    }
}
