package metal189.mc1211.test;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import metal189.mc1211.Metal189;
import metal189.mc1211.mixin.CreateWorldScreenAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Runs a scene script (-Dmetal189.test=path) for tests and look-dev captures, one step per frame:
 *
 * <pre>
 * sleep SECONDS | wait FRAMES
 * world NAME SEED [flat|default]   create a creative world with commands and enter it
 * waitWorld                        until the player is in a world and the chunks around it are drawn
 * cmd /COMMAND                     run a command as the player
 * look YAW PITCH                   turn the camera
 * fly                              creative flight on
 * capture NAME                     save the main render target as captureDir/NAME.png
 * config KEY VALUE                 change a metal189 setting
 * fps SECONDS                      log the average frame rate over that time
 * quit
 * </pre>
 */
public final class TestDriver {
    private static final String SCRIPT = System.getProperty("metal189.test");
    private static final Path CAPTURES = Path.of(System.getProperty("metal189.captureDir", "captures"));

    private static List<String> lines;
    private static int pc;
    private static long waitUntil;
    private static int waitFrames;
    private static boolean worldPending, waitingWorld, flying;
    private static final float[] move = new float[5];
    private static int moveFrames;
    private static String worldName, worldSeed, worldType;
    private static long fpsStart;
    private static int fpsFrames;
    private static double fpsSeconds;

    private TestDriver() {}

    public static boolean active() { return SCRIPT != null; }

    /** Called once per frame from Minecraft.runTick. */
    public static void frame(Minecraft mc) {
        if (SCRIPT == null) return;
        if (lines == null) {
            try {
                lines = new ArrayList<>();
                for (String l : Files.readAllLines(Path.of(SCRIPT))) {
                    l = l.strip();
                    if (!l.isEmpty() && !l.startsWith("#")) lines.add(l);
                }
                Metal189.LOG.info("metal189 test: {} ({} steps)", SCRIPT, lines.size());
            } catch (IOException e) {
                Metal189.LOG.error("metal189 test: cannot read {}", SCRIPT, e);
                lines = List.of("quit");
            }
        }
        if (fpsStart != 0) {
            fpsFrames++;
            double t = (System.nanoTime() - fpsStart) / 1e9;
            if (t < fpsSeconds) return;
            double gpu = metal189.mc1211.world.WorldRender.gpuFrames > 0 ? metal189.mc1211.world.WorldRender.gpuSum / metal189.mc1211.world.WorldRender.gpuFrames : 0;
            Metal189.LOG.info(String.format(Locale.ROOT, "metal189 test: fps %.1f (%d frames in %.1f s), gpu %.2f ms", fpsFrames / t, fpsFrames, t, gpu));
            fpsStart = 0;
        }
        if (worldPending && !driveWorldCreation(mc)) return;
        if (flying && mc.player != null && mc.player.getAbilities().mayfly && !mc.player.getAbilities().flying) {
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
        }
        if (moveFrames > 0 && mc.player != null) {   // the camera moves every frame, as when walking or turning
            moveFrames--;
            var pl = mc.player;
            pl.setPos(pl.getX() + move[0], pl.getY() + move[1], pl.getZ() + move[2]);
            pl.setYRot(pl.getYRot() + move[3]);
            pl.setXRot(pl.getXRot() + move[4]);
            pl.setOldPosAndRot();
        }
        if (waitingWorld) {
            if (mc.level == null || mc.player == null || mc.screen != null) return;
            waitingWorld = false;
            waitUntil = System.nanoTime() + 2_000_000_000L;   // chunks arrive
        }
        if (waitFrames > 0) {
            waitFrames--;
            return;
        }
        if (System.nanoTime() < waitUntil) return;
        while (pc < lines.size()) {
            String line = lines.get(pc++);
            Metal189.LOG.info("metal189 test: {}", line);
            if (!step(mc, line)) return;
        }
    }

    /** Runs one line; false when the script must wait before the next. */
    private static boolean step(Minecraft mc, String line) {
        String[] a = line.split("\\s+");
        switch (a[0]) {
            case "sleep" -> {
                waitUntil = System.nanoTime() + (long) (Double.parseDouble(a[1]) * 1e9);
                return false;
            }
            case "wait" -> {
                waitFrames = Integer.parseInt(a[1]);
                return false;
            }
            case "world" -> {
                worldName = a[1];
                worldSeed = a.length > 2 ? a[2] : "42";
                worldType = a.length > 3 ? a[3] : "default";
                worldPending = true;
                return false;
            }
            case "waitWorld" -> {
                waitingWorld = true;
                return false;
            }
            case "cmd" -> {
                if (mc.player != null) mc.player.connection.sendCommand(line.substring(4).strip().replaceFirst("^/", ""));
                return true;
            }
            case "look" -> {
                if (mc.player != null) {
                    mc.player.setYRot(Float.parseFloat(a[1]));
                    mc.player.setXRot(Float.parseFloat(a[2]));
                }
                return true;
            }
            case "move" -> {   // move DX DY DZ DYAW DPITCH FRAMES: per frame, while the script goes on
                for (int i = 0; i < 5; i++) move[i] = Float.parseFloat(a[i + 1]);
                moveFrames = Integer.parseInt(a[6]);
                return true;
            }
            case "key" -> {   // key forward|back|left|right|jump|sprint on|off: hold or release a movement key
                var o = mc.options;
                var k = switch (a[1]) {
                    case "back" -> o.keyDown;
                    case "left" -> o.keyLeft;
                    case "right" -> o.keyRight;
                    case "jump" -> o.keyJump;
                    case "sprint" -> o.keySprint;
                    default -> o.keyUp;
                };
                k.setDown(a[2].equals("on"));
                return true;
            }
            case "land" -> {   // stop flying
                flying = false;
                if (mc.player != null) {
                    mc.player.getAbilities().flying = false;
                    mc.player.onUpdateAbilities();
                }
                return true;
            }
            case "window" -> {   // window W H: resize the window (points)
                org.lwjgl.glfw.GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), Integer.parseInt(a[1]), Integer.parseInt(a[2]));
                return true;
            }
            case "fly" -> {   // from now on the player keeps flying (the server's first abilities update would end it)
                flying = true;
                return true;
            }
            case "capture" -> {
                capture(mc, a[1]);
                waitFrames = 2;
                return false;
            }
            case "hud" -> {   // hud on|off: the GUI (F1)
                mc.options.hideGui = a[1].equals("off");
                return true;
            }
            case "screen" -> {   // screen PAGE (the settings page, "main" included) or screen close
                if (a[1].equals("close")) mc.setScreen(null);
                else if (a[1].equals("options")) mc.setScreen(new net.minecraft.client.gui.screens.options.OptionsScreen(null, mc.options));
                else mc.setScreen(metal189.mc1211.gui.SettingsScreen.page(null, a[1]));
                return true;
            }
            case "config" -> {
                metal189.config.Options.Opt o = metal189.config.Options.get(a[1]);
                if (o == null) Metal189.LOG.warn("metal189 test: no setting {}", a[1]);
                else {
                    o.parse(a[2]);
                    if (metal189.config.Options.isPreset(o.key)) metal189.config.Options.applyPreset(o);
                    metal189.mc1211.world.Pipeline.apply();
                }
                return true;
            }
            case "export" -> {   // the settings to the clipboard, as Export Settings does
                mc.keyboardHandler.setClipboard(metal189.config.Config.exportSettings());
                return true;
            }
            case "import" -> {   // the clipboard's settings, as Import Settings does
                int n = metal189.config.Config.importSettings(mc.keyboardHandler.getClipboard());
                metal189.mc1211.world.Pipeline.apply();
                Metal189.LOG.info("metal189 test: imported {} settings", n);
                return true;
            }
            case "expect" -> {   // expect KEY VALUE: logs whether the setting holds the value
                metal189.config.Options.Opt o = metal189.config.Options.get(a[1]);
                String v = o == null ? "?" : o.format();
                Metal189.LOG.info("metal189 test: expect {}={} -> {} ({})", a[1], a[2], v.equals(a[2]) ? "ok" : "FAILED", v);
                return true;
            }
            case "fps" -> {
                fpsSeconds = Double.parseDouble(a[1]);
                fpsFrames = 0;
                fpsStart = System.nanoTime();
                metal189.mc1211.world.WorldRender.gpuSum = 0;
                metal189.mc1211.world.WorldRender.gpuFrames = 0;
                return false;
            }
            case "quit" -> {
                mc.stop();
                return false;
            }
            default -> {
                Metal189.LOG.warn("metal189 test: unknown step {}", line);
                return true;
            }
        }
    }

    private static void capture(Minecraft mc, String name) {
        Path out = CAPTURES.resolve(name + ".png");
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            Files.createDirectories(out.getParent());
            image.writeToFile(out);
            Metal189.LOG.info("metal189 test: captured {}", out.toAbsolutePath());
        } catch (IOException e) {
            Metal189.LOG.error("metal189 test: cannot write {}", out, e);
        }
    }

    /** Opens the create-world screen, fills it in and creates the world; true once done. */
    private static boolean driveWorldCreation(Minecraft mc) {
        if (mc.screen instanceof CreateWorldScreen screen) {
            WorldCreationUiState ui = screen.getUiState();
            ui.setName(worldName);
            ui.setSeed(worldSeed);
            ui.setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE);
            ui.setAllowCommands(true);
            if (worldType.equals("flat")) {
                for (WorldCreationUiState.WorldTypeEntry e : ui.getNormalPresetList()) {
                    if (e.preset() != null && e.preset().is(WorldPresets.FLAT)) ui.setWorldType(e);
                }
            }
            ((CreateWorldScreenAccessor) screen).metal189$create();
            worldPending = false;
            return true;
        }
        if (mc.screen instanceof TitleScreen || mc.screen == null && mc.level == null) {
            CreateWorldScreen.openFresh(mc, new TitleScreen());
        }
        return false;
    }
}
