package metal189.engine;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import metal189.backend.Mtl;

/**
 * FFM bindings to the engine as the Fabric backend hosts it (native/modern/engine_host.mm):
 * the deferred pipeline, ray tracing and the engine's terrain sections.
 */
public final class Eng {
    private Eng() {}

    private static final ValueLayout P = ValueLayout.JAVA_LONG, I = ValueLayout.JAVA_INT, J = ValueLayout.JAVA_LONG;
    private static final ValueLayout A = ValueLayout.ADDRESS;

    private static MethodHandle init, rtSupported, rtAccelerated, setEnabled, setFeatures, setParam, setTuning, setTables, texture, setPbr, setGeometry, setRainMap;
    private static MethodHandle pointerConfigure, pointerGrabbed, pointerStatus, registerFormat, addDraw;
    private static MethodHandle sectionUpload, sectionSolid, sectionDelete, render, frameDone, rtRelease;
    private static boolean ok, tried;

    private static FunctionDescriptor v(java.lang.foreign.MemoryLayout... a) { return FunctionDescriptor.ofVoid(a); }

    private static FunctionDescriptor r(java.lang.foreign.MemoryLayout ret, java.lang.foreign.MemoryLayout... a) { return FunctionDescriptor.of(ret, a); }

    /** Starts the engine on the backend's device (once); false when it cannot run. */
    public static synchronized boolean init(long backendDevice) {
        if (tried) return ok;
        tried = true;
        try {
            init = Mtl.downcall("mh_init", r(I, P, A, J), false);
            rtSupported = Mtl.downcall("mh_rt_supported", r(I), false);
            rtAccelerated = Mtl.downcall("mh_rt_accelerated", r(I), false);
            setEnabled = Mtl.downcall("mh_set_enabled", v(I), false);
            setFeatures = Mtl.downcall("mh_set_features", v(I), false);
            setParam = Mtl.downcall("mh_set_param", v(I, I), false);
            setTuning = Mtl.downcall("mh_set_tuning", v(A, I), true);
            setTables = Mtl.downcall("mh_set_tables", v(A, A, A), false);
            texture = Mtl.downcall("mh_texture", v(I, P), false);
            setPbr = Mtl.downcall("mh_set_pbr", v(I, I), false);
            setRainMap = Mtl.downcall("mh_set_rain_map", v(A), true);
            setGeometry = Mtl.downcall("mh_set_geometry", v(P, J, A, I), true);
            pointerConfigure = Mtl.downcall("m189PointerConfigure", v(A, I), true);
            registerFormat = Mtl.downcall("mh_register_format", v(I, I, A, I), true);
            addDraw = Mtl.downcall("mh_add_draw", v(P, J, I, I, I, I), false);
            pointerGrabbed = Mtl.downcall("m189PointerGrabbed", v(ValueLayout.JAVA_BOOLEAN), false);
            pointerStatus = Mtl.downcall("m189PointerStatus", v(A), true);
            sectionUpload = Mtl.downcall("mh_section_upload", v(I, I, P, J, I, I, I, I), false);
            sectionDelete = Mtl.downcall("mh_section_delete", v(I), false);
            sectionSolid = Mtl.downcall("mh_section_solid", v(I, P, I, I), false);
            render = Mtl.downcall("mh_render", r(P, P, P, P, A, A, A, I, A, I, A, A), true);
            frameDone = Mtl.downcall("mh_frame_done", v(P), false);
            rtRelease = Mtl.downcall("mh_rt_release", v(), false);
            Path lib = Mtl.libraryDir().resolve("metal189.metallib");
            byte[] bytes = Files.readAllBytes(lib);
            try (Arena a = Arena.ofConfined()) {
                MemorySegment data = a.allocateFrom(ValueLayout.JAVA_BYTE, bytes);
                ok = (int) init.invokeExact(backendDevice, data, (long) bytes.length) != 0;
            }
        } catch (IOException e) {
            Mtl.LOG.error("metal189: no shader library: {}", e.toString());
            ok = false;
        } catch (Throwable t) {
            Mtl.LOG.error("metal189: cannot start the engine", t);
            ok = false;
        }
        if (!ok) Mtl.LOG.warn("metal189: the advanced pipeline is unavailable");
        return ok;
    }

    public static boolean ok() { return ok; }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) return e;
        if (t instanceof Error e) throw e;
        return new IllegalStateException(t);
    }

    public static boolean rtSupported() {
        try { return ok && (int) rtSupported.invokeExact() != 0; } catch (Throwable t) { throw rethrow(t); }
    }

    public static boolean rtAccelerated() {
        try { return ok && (int) rtAccelerated.invokeExact() != 0; } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setEnabled(boolean on) {
        try { setEnabled.invokeExact(on ? 1 : 0); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setFeatures(int f) {
        try { setFeatures.invokeExact(f); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setParam(int key, int value) {
        try { setParam.invokeExact(key, value); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setTuning(float[] values) {
        try { setTuning.invokeExact(MemorySegment.ofArray(values), values.length); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setTables(MemorySegment materials, MemorySegment emissions, MemorySegment lightColors) {
        try { setTables.invokeExact(materials, emissions, lightColors); } catch (Throwable t) { throw rethrow(t); }
    }

    /** A backend texture (MTLTexture) under an engine texture id; 0 forgets it. */
    public static void texture(int id, long mtlTexture) {
        try { texture.invokeExact(id, mtlTexture); } catch (Throwable t) { throw rethrow(t); }
    }

    /** The material atlases (engine texture ids, 0: none); see metal189.world.PbrAtlas. */
    /** A vertex layout for addDraw: attrs {kind, GL type, count, offset, normalised} per element. */
    public static void registerFormat(int id, int stride, int[] attrs, int count) {
        try { registerFormat.invokeExact(id, stride, MemorySegment.ofArray(attrs), count); } catch (Throwable t) { throw rethrow(t); }
    }

    /** One of Minecraft's own draws for the engine (after setGeometry, before render): quads from a backend buffer. */
    public static void addDraw(long buffer, long offset, int vertices, int format, int texture, int flags) {
        try { addDraw.invokeExact(buffer, offset, vertices, format, texture, flags); } catch (Throwable t) { throw rethrow(t); }
    }

    /** The trackpad and mouse filter's settings (pointer.mm). The first call starts it (main thread). */
    public static void pointerConfigure(int[] values) {
        if (!ok) return;
        try { pointerConfigure.invokeExact(MemorySegment.ofArray(values), values.length); } catch (Throwable t) { throw rethrow(t); }
    }

    /** Whether the game has the pointer this frame (in game, not in a menu): the filter acts only then. */
    public static void pointerGrabbed(boolean grabbed) {
        if (!ok) return;
        try { pointerGrabbed.invokeExact(grabbed); } catch (Throwable t) { throw rethrow(t); }
    }

    /** {contacts touching, largest contact now, largest since the last call, trackpad movements ignored} */
    public static void pointerStatus(float[] out) {
        if (!ok) return;
        try { pointerStatus.invokeExact(MemorySegment.ofArray(out)); } catch (Throwable t) { throw rethrow(t); }
    }

    /** This frame's moving geometry (Geometry): format-9001 vertices at `data`, draws of 5 ints. Before render. */
    public static void setGeometry(long data, long bytes, int[] draws, int count) {
        try { setGeometry.invokeExact(data, bytes, MemorySegment.ofArray(draws), count); } catch (Throwable t) { throw rethrow(t); }
    }

    /** Minecraft's rain heightmap around the camera (metal189.world.RainMap). */
    public static void setRainMap(short[] heights) {
        try { setRainMap.invokeExact(MemorySegment.ofArray(heights)); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setPbr(int normalTex, int specularTex) {
        try { setPbr.invokeExact(normalTex, specularTex); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void sectionUpload(int sid, int layer, long data, long bytes, int vertices, int ox, int oy, int oz) {
        try { sectionUpload.invokeExact(sid, layer, data, bytes, vertices, ox, oy, oz); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void sectionSolid(int sid, long bits, boolean emits, boolean tinted) {
        try { sectionSolid.invokeExact(sid, bits, emits ? 1 : 0, tinted ? 1 : 0); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void sectionDelete(int sid) {
        try { sectionDelete.invokeExact(sid); } catch (Throwable t) { throw rethrow(t); }
    }

    /** See engine_host.mm mh_render. Returns a token for {@link #frameDone}, or 0. */
    public static long render(long frame, long color, long mcDepth, MemorySegment env, int[] ids, float[] offsets, int count, float[] depthAB,
                              int atlas, int[] samplers, float[] fog) {
        try {
            return (long) render.invokeExact(frame, color, mcDepth, env, MemorySegment.ofArray(ids), MemorySegment.ofArray(offsets), count,
                MemorySegment.ofArray(depthAB), atlas, MemorySegment.ofArray(samplers), MemorySegment.ofArray(fog));
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static void frameDone(long token) {
        try { frameDone.invokeExact(token); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void rtRelease() {
        try { rtRelease.invokeExact(); } catch (Throwable t) { throw rethrow(t); }
    }
}
