package metal189.mc1211;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import metal189.config.Config;
import metal189.mc1211.engine.Natives;
import metal189.mc1211.world.Pipeline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * metal189 for Minecraft 1.21.1 (Fabric and NeoForge). Minecraft keeps rendering with OpenGL;
 * the engine renders the world with Metal and it is composited into Minecraft's frame (see
 * native/gl/gl_host.mm and WorldRender), so everything Minecraft and other mods draw (entities,
 * Create's contraptions through Flywheel, the GUI) keeps working on top of it.
 */
public final class Metal189 {
    private Metal189() {}

    public static final Logger LOG = LoggerFactory.getLogger("metal189");
    private static boolean started, ok;

    /** The engine runs. */
    public static boolean ok() { return ok; }

    /** Loader entry, once: settings, the native library, the engine. */
    public static synchronized void init(Path configDir, Path gameDir) {
        if (started) return;
        started = true;
        Config.platform = new Platform1211(configDir.resolve("metal189.properties"));
        try {
            start(gameDir);
        } finally {
            Config.load();   // after the engine: a first start's profile turns ray tracing on where it is accelerated
        }
        if (ok) {
            LOG.info("metal189: Metal 4 device {} (hardware ray tracing: {})", Natives.deviceName(), Natives.rtAccelerated());
            Pipeline.apply();
        } else {
            LOG.warn("metal189: the engine is unavailable; Minecraft renders as usual");
        }
    }

    private static void start(Path gameDir) {
        String arch = System.getProperty("os.arch", "");
        if (!System.getProperty("os.name", "").toLowerCase().contains("mac")) {
            LOG.warn("metal189: needs macOS on Apple silicon; Minecraft renders as usual");
            return;
        }
        if (!(arch.equals("aarch64") || arch.equals("arm64"))) {
            LOG.warn("metal189: this Java is {} (running under Rosetta); metal189 needs an arm64 (Apple silicon) Java. "
                + "Minecraft renders as usual", arch);
            return;
        }
        try {
            Path dir = gameDir.resolve(".metal189").resolve("natives");
            Files.createDirectories(dir);
            Path lib = extract(dir, "libmetal189.dylib"), metallib = extract(dir, "metal189.metallib");
            System.load(lib.toAbsolutePath().toString());
            ok = Natives.init(metallib.toAbsolutePath().toString());
        } catch (Throwable t) {
            LOG.error("metal189: cannot start the engine", t);
            ok = false;
        }
    }

    /** A native file from the jar into `dir`, rewritten when it changed. */
    private static Path extract(Path dir, String name) throws IOException {
        Path out = dir.resolve(name);
        try (InputStream in = Metal189.class.getResourceAsStream("/natives/" + name)) {
            if (in == null) throw new IOException("missing natives/" + name);
            byte[] bytes = in.readAllBytes();
            if (!Files.isRegularFile(out) || Files.size(out) != bytes.length || !java.util.Arrays.equals(Files.readAllBytes(out), bytes)) {
                Path tmp = Files.createTempFile(dir, name, ".tmp");
                Files.write(tmp, bytes);
                Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            }
        }
        return out;
    }
}
