package metal189.backend;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FFM bindings to libmetal189 (native/modern/backend.mm). Native objects travel as longs; arrays
 * go to critical calls as heap segments.
 */
public final class Mtl {
    public static final Logger LOG = LoggerFactory.getLogger("metal189");

    private static final Linker LINKER = Linker.nativeLinker();
    private static final Linker.Option CRITICAL = Linker.Option.critical(true);
    private static final ValueLayout P = ValueLayout.JAVA_LONG;   // a native pointer, by value
    private static final ValueLayout I = ValueLayout.JAVA_INT;
    private static final ValueLayout J = ValueLayout.JAVA_LONG;
    private static final ValueLayout F = ValueLayout.JAVA_FLOAT;
    private static final ValueLayout D = ValueLayout.JAVA_DOUBLE;
    private static final ValueLayout A = ValueLayout.ADDRESS;

    private static SymbolLookup lookup;
    private static Path libraryDir;

    private Mtl() {}

    /** Unpacks the native library (and the shader library next to it) and binds its functions. */
    public static synchronized void load() throws IOException {
        if (lookup != null) return;
        String version = Mtl.class.getPackage().getImplementationVersion();
        Path dir = Path.of(System.getProperty("user.home"), "Library", "Caches", "metal189", "fabric-" + (version != null ? version : "dev"));
        Files.createDirectories(dir);
        Path lib = unpack(dir, "libmetal189.dylib", true);
        unpack(dir, "metal189.metallib", false);
        libraryDir = dir;
        lookup = SymbolLookup.libraryLookup(lib, Arena.global());
        H.init();
    }

    private static Path unpack(Path dir, String name, boolean required) throws IOException {
        Path out = dir.resolve(name);
        try (InputStream in = Mtl.class.getResourceAsStream("/natives/" + name)) {
            if (in == null) {
                if (required) throw new IOException(name + " is missing from the mod jar");
                return out;
            }
            // a temporary name first: another game instance may be using the old file
            Path tmp = Files.createTempFile(dir, name, ".tmp");
            Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            Files.move(tmp, out, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        return out;
    }

    /** Where the shader library was unpacked to. */
    public static Path libraryDir() { return libraryDir; }

    /** A downcall into libmetal189 (for the engine bindings, metal189.engine.Eng). */
    public static MethodHandle downcall(String name, FunctionDescriptor desc, boolean critical) {
        return critical ? fn(name, desc, CRITICAL) : fn(name, desc);
    }

    private static MethodHandle fn(String name, FunctionDescriptor desc, Linker.Option... options) {
        MemorySegment symbol = lookup.find(name).orElseThrow(() -> new UnsatisfiedLinkError("missing native symbol " + name));
        return LINKER.downcallHandle(symbol, desc, options);
    }

    private static FunctionDescriptor v(MemoryLayout... args) { return FunctionDescriptor.ofVoid(args); }

    private static FunctionDescriptor r(MemoryLayout ret, MemoryLayout... args) { return FunctionDescriptor.of(ret, args); }

    private static final class H {
        static MethodHandle deviceCreate, deviceDestroy, deviceName, deviceLimits, completed, waitFor, release, releaseResource;
        static MethodHandle bufferCreate, bufferContents, bufferAddress, setLabel, textureCreate, textureView, texelView, texelAlignment;
        static MethodHandle samplerCreate, library, pipeline, depthState;
        static MethodHandle frameBegin, frameCommit, frameCommandBuffer, copyBuffer, writeBuffer, copyBufferToTexture, writeTexture;
        static MethodHandle copyTextureToBuffer, copyTextureToTexture, clearTexture, clearRegion;
        static MethodHandle passBegin, passEnd, passPushDebug, passPopDebug, passSetPipeline, passScissor, passViewport, passBind;
        static MethodHandle passVertexBuffer, passPushConstants, passDraw, passDrawIndexed, passMultiDrawIndexed, passMultiDraw;
        static MethodHandle passDrawIndexedIndirect, passDrawIndirect;
        static MethodHandle layerSetup, layerConfigure, layerNextDrawable, presentBlit, poolPush, poolPop, deviceHandle;

        static void init() {
            deviceCreate = fn("mb_device_create", r(P, A, I));
            deviceDestroy = fn("mb_device_destroy", v(P));
            deviceName = fn("mb_device_name", v(P, A, I));
            deviceLimits = fn("mb_device_limits", v(P, A));
            deviceHandle = fn("mb_device_handle_mtl", r(P, P));
            completed = fn("mb_completed", r(J, P), CRITICAL);
            waitFor = fn("mb_wait", r(I, P, J, J));
            release = fn("mb_release", v(P));
            releaseResource = fn("mb_release_resource", v(P, P));
            bufferCreate = fn("mb_buffer_create", r(P, P, J));
            bufferContents = fn("mb_buffer_contents", r(P, P), CRITICAL);
            bufferAddress = fn("mb_buffer_address", r(J, P), CRITICAL);
            setLabel = fn("mb_set_label", v(P, A));
            textureCreate = fn("mb_texture_create", r(P, P, I, I, I, I, I, I));
            textureView = fn("mb_texture_view", r(P, P, I, I));
            texelView = fn("mb_texel_view", r(P, P, J, J, I));
            texelAlignment = fn("mb_texel_alignment", r(J, P, I));
            samplerCreate = fn("mb_sampler_create", r(P, P, I, I, I, I, I, F, I));
            library = fn("mb_library", r(P, P, A, A, A, I));
            pipeline = fn("mb_pipeline", r(P, P, P, A, P, A, A, A, A, I));
            depthState = fn("mb_depth_state", r(P, P, I, I));
            frameBegin = fn("mb_frame_begin", r(P, P, J));
            frameCommit = fn("mb_frame_commit", v(P));
            frameCommandBuffer = fn("mb_frame_command_buffer", r(P, P));
            copyBuffer = fn("mb_copy_buffer", v(P, P, J, P, J, J), CRITICAL);
            writeBuffer = fn("mb_write_buffer", v(P, A, J, P, J), CRITICAL);
            copyBufferToTexture = fn("mb_copy_buffer_to_texture", v(P, P, J, J, J, P, I, I, I, I, I, I), CRITICAL);
            writeTexture = fn("mb_write_texture", v(P, A, J, P, I, I, I, I, I, I), CRITICAL);
            copyTextureToBuffer = fn("mb_copy_texture_to_buffer", v(P, P, I, I, I, I, I, P, J, J), CRITICAL);
            copyTextureToTexture = fn("mb_copy_texture_to_texture", v(P, P, P, I, I, I, I, I, I, I), CRITICAL);
            clearTexture = fn("mb_clear_texture", v(P, P, I, F, F, F, F, D));
            clearRegion = fn("mb_clear_region", v(P, P, P, I, I, I, I, I, F, F, F, F, F));
            passBegin = fn("mb_pass_begin", r(P, P, I, A, A, I, A, P, I, I, D, I, I, A));
            passEnd = fn("mb_pass_end", v(P));
            passPushDebug = fn("mb_pass_push_debug", v(P, A));
            passPopDebug = fn("mb_pass_pop_debug", v(P));
            passSetPipeline = fn("mb_pass_set_pipeline", v(P, P, P, I, I, F, F), CRITICAL);
            passScissor = fn("mb_pass_scissor", v(P, I, I, I, I), CRITICAL);
            passViewport = fn("mb_pass_viewport", v(P, I, I, I, I), CRITICAL);
            passBind = fn("mb_pass_bind", v(P, I, A, A, A, A), CRITICAL);
            passVertexBuffer = fn("mb_pass_vertex_buffer", v(P, I, P, J), CRITICAL);
            passPushConstants = fn("mb_pass_push_constants", v(P, A, I), CRITICAL);
            passDraw = fn("mb_pass_draw", v(P, I, I, I, I, I), CRITICAL);
            passDrawIndexed = fn("mb_pass_draw_indexed", v(P, I, I, I, P, J, I, I, I), CRITICAL);
            passMultiDrawIndexed = fn("mb_pass_multi_draw_indexed", v(P, I, A, I, I, P, I, I), CRITICAL);
            passMultiDraw = fn("mb_pass_multi_draw", v(P, I, A, I, I, I), CRITICAL);
            passDrawIndexedIndirect = fn("mb_pass_draw_indexed_indirect", v(P, I, I, P, P, J, I, I), CRITICAL);
            passDrawIndirect = fn("mb_pass_draw_indirect", v(P, I, P, J, I, I), CRITICAL);
            layerSetup = fn("mb_layer_setup", v(P, P));
            layerConfigure = fn("mb_layer_configure", v(P, I, I, I));
            layerNextDrawable = fn("mb_layer_next_drawable", r(P, P));
            presentBlit = fn("mb_present_blit", v(P, P, P, I, I));
            poolPush = fn("mb_pool_push", r(P));
            poolPop = fn("mb_pool_pop", v(P));
        }
    }

    private static RuntimeException rethrow(Throwable t) {
        if (t instanceof RuntimeException e) return e;
        if (t instanceof Error e) throw e;
        return new IllegalStateException(t);
    }

    private static String cString(MemorySegment s) { return s.getString(0); }

    // ---- device ----

    public static long deviceCreate() {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment err = a.allocate(512);
            long d = (long) H.deviceCreate.invokeExact(err, 512);
            if (d == 0L) throw new IllegalStateException(cString(err));
            return d;
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static void deviceDestroy(long d) {
        try { H.deviceDestroy.invokeExact(d); } catch (Throwable t) { throw rethrow(t); }
    }

    public static String deviceName(long d) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment buf = a.allocate(256);
            H.deviceName.invokeExact(d, buf, 256);
            return cString(buf);
        } catch (Throwable t) { throw rethrow(t); }
    }

    /** maxBufferLength, recommended working set, hardware ray tracing (0/1), max texture size */
    public static long[] deviceLimits(long d) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment out = a.allocate(8 * 4);
            H.deviceLimits.invokeExact(d, out);
            return out.toArray(ValueLayout.JAVA_LONG);
        } catch (Throwable t) { throw rethrow(t); }
    }

    /** The MTLDevice behind a device, for the engine. */
    public static long deviceHandle(long d) {
        try { return (long) H.deviceHandle.invokeExact(d); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long completed(long d) {
        try { return (long) H.completed.invokeExact(d); } catch (Throwable t) { throw rethrow(t); }
    }

    public static boolean waitFor(long d, long index, long timeoutNs) {
        try { return (int) H.waitFor.invokeExact(d, index, timeoutNs) != 0; } catch (Throwable t) { throw rethrow(t); }
    }

    public static void release(long obj) {
        try { H.release.invokeExact(obj); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void releaseResource(long d, long obj) {
        try { H.releaseResource.invokeExact(d, obj); } catch (Throwable t) { throw rethrow(t); }
    }

    // ---- resources ----

    public static long bufferCreate(long d, long size) {
        try { return (long) H.bufferCreate.invokeExact(d, size); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long bufferContents(long b) {
        try { return (long) H.bufferContents.invokeExact(b); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long bufferAddress(long b) {
        try { return (long) H.bufferAddress.invokeExact(b); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void setLabel(long obj, String label) {
        try (Arena a = Arena.ofConfined()) {
            H.setLabel.invokeExact(obj, a.allocateFrom(label));
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static long textureCreate(long d, int format, int w, int h, int layers, int mips, int usage) {
        try { return (long) H.textureCreate.invokeExact(d, format, w, h, layers, mips, usage); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long textureView(long tex, int baseMip, int mips) {
        try { return (long) H.textureView.invokeExact(tex, baseMip, mips); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long texelView(long buf, long offset, long length, int format) {
        try { return (long) H.texelView.invokeExact(buf, offset, length, format); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long texelAlignment(long d, int format) {
        try { return (long) H.texelAlignment.invokeExact(d, format); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long samplerCreate(long d, int addrU, int addrV, int minF, int magF, int mipF, float maxLod, int aniso) {
        try { return (long) H.samplerCreate.invokeExact(d, addrU, addrV, minF, magF, mipF, maxLod, aniso); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long library(long d, String source, String name) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment err = a.allocate(8192);
            long lib = (long) H.library.invokeExact(d, a.allocateFrom(source), a.allocateFrom(name), err, 8192);
            if (lib == 0L) throw new IllegalStateException(cString(err));
            return lib;
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static long pipeline(long d, long vlib, String ventry, long flib, String fentry, int[] desc, String label) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment err = a.allocate(4096);
            long p = (long) H.pipeline.invokeExact(d, vlib, a.allocateFrom(ventry), flib, a.allocateFrom(fentry != null ? fentry : ""),
                a.allocateFrom(ValueLayout.JAVA_INT, desc), a.allocateFrom(label), err, 4096);
            if (p == 0L) throw new IllegalStateException(cString(err));
            return p;
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static long depthState(long d, int compare, boolean write) {
        try { return (long) H.depthState.invokeExact(d, compare, write ? 1 : 0); } catch (Throwable t) { throw rethrow(t); }
    }

    // ---- frames and copies ----

    public static long frameBegin(long d, long index) {
        try { return (long) H.frameBegin.invokeExact(d, index); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void frameCommit(long frame) {
        try { H.frameCommit.invokeExact(frame); } catch (Throwable t) { throw rethrow(t); }
    }

    /** The frame's MTL4CommandBuffer (any open copy encoder is ended first), for the engine. */
    public static long frameCommandBuffer(long frame) {
        try { return (long) H.frameCommandBuffer.invokeExact(frame); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void copyBuffer(long frame, long src, long srcOff, long dst, long dstOff, long size) {
        try { H.copyBuffer.invokeExact(frame, src, srcOff, dst, dstOff, size); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void writeBuffer(long frame, ByteBuffer data, long dst, long dstOff) {
        try {
            H.writeBuffer.invokeExact(frame, MemorySegment.ofBuffer(data), (long) data.remaining(), dst, dstOff);
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static void copyBufferToTexture(long frame, long src, long srcOff, long bytesPerRow, long bytesPerImage, long tex,
                                           int slice, int mip, int x, int y, int w, int h) {
        try { H.copyBufferToTexture.invokeExact(frame, src, srcOff, bytesPerRow, bytesPerImage, tex, slice, mip, x, y, w, h); }
        catch (Throwable t) { throw rethrow(t); }
    }

    public static void writeTexture(long frame, ByteBuffer data, long bytesPerRow, long tex, int slice, int mip, int x, int y, int w, int h) {
        try { H.writeTexture.invokeExact(frame, MemorySegment.ofBuffer(data), bytesPerRow, tex, slice, mip, x, y, w, h); }
        catch (Throwable t) { throw rethrow(t); }
    }

    public static void copyTextureToBuffer(long frame, long tex, int mip, int x, int y, int w, int h, long dst, long dstOff, long bytesPerRow) {
        try { H.copyTextureToBuffer.invokeExact(frame, tex, mip, x, y, w, h, dst, dstOff, bytesPerRow); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void copyTextureToTexture(long frame, long src, long dst, int mip, int sx, int sy, int dx, int dy, int w, int h) {
        try { H.copyTextureToTexture.invokeExact(frame, src, dst, mip, sx, sy, dx, dy, w, h); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void clearTexture(long frame, long tex, int mip, float r, float g, float b, float a, double depth) {
        try { H.clearTexture.invokeExact(frame, tex, mip, r, g, b, a, depth); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void clearRegion(long frame, long color, long depth, int mip, int x, int y, int w, int h,
                                   float r, float g, float b, float a, float depthValue) {
        try { H.clearRegion.invokeExact(frame, color, depth, mip, x, y, w, h, r, g, b, a, depthValue); } catch (Throwable t) { throw rethrow(t); }
    }

    // ---- passes ----

    public static long passBegin(long frame, long[] colors, int[] mips, int clearMask, float[] clears, long depth, int depthMip,
                                 boolean clearDepth, double depthValue, int w, int h, String label) {
        try (Arena a = Arena.ofConfined()) {
            MemorySegment name = label != null ? a.allocateFrom(label) : MemorySegment.NULL;
            return (long) H.passBegin.invokeExact(frame, colors.length, a.allocateFrom(ValueLayout.JAVA_LONG, colors),
                a.allocateFrom(ValueLayout.JAVA_INT, mips), clearMask, a.allocateFrom(ValueLayout.JAVA_FLOAT, clears), depth, depthMip,
                clearDepth ? 1 : 0, depthValue, w, h, name);
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passEnd(long pass) {
        try { H.passEnd.invokeExact(pass); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passPushDebug(long pass, String label) {
        try (Arena a = Arena.ofConfined()) { H.passPushDebug.invokeExact(pass, a.allocateFrom(label)); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passPopDebug(long pass) {
        try { H.passPopDebug.invokeExact(pass); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passSetPipeline(long pass, long pso, long depthState, boolean cull, boolean wireframe, float bias, float slope) {
        try { H.passSetPipeline.invokeExact(pass, pso, depthState, cull ? 1 : 0, wireframe ? 1 : 0, bias, slope); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passScissor(long pass, int x, int y, int w, int h) {
        try { H.passScissor.invokeExact(pass, x, y, w, h); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passViewport(long pass, int x, int y, int w, int h) {
        try { H.passViewport.invokeExact(pass, x, y, w, h); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passBind(long pass, int count, int[] kinds, long[] objs, long[] samplers, long[] offsets) {
        try {
            H.passBind.invokeExact(pass, count, MemorySegment.ofArray(kinds), MemorySegment.ofArray(objs), MemorySegment.ofArray(samplers),
                MemorySegment.ofArray(offsets));
        } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passVertexBuffer(long pass, int slot, long buf, long offset) {
        try { H.passVertexBuffer.invokeExact(pass, slot, buf, offset); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passPushConstants(long pass, ByteBuffer data) {
        try { H.passPushConstants.invokeExact(pass, MemorySegment.ofBuffer(data), data.remaining()); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passDraw(long pass, int prim, int first, int count, int instances, int baseInstance) {
        try { H.passDraw.invokeExact(pass, prim, first, count, instances, baseInstance); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passDrawIndexed(long pass, int prim, int indexCount, int indexType, long ib, long ibOffset, int instances,
                                       int baseVertex, int baseInstance) {
        try { H.passDrawIndexed.invokeExact(pass, prim, indexCount, indexType, ib, ibOffset, instances, baseVertex, baseInstance); }
        catch (Throwable t) { throw rethrow(t); }
    }

    public static void passMultiDrawIndexed(long pass, int prim, MemorySegment params, int drawCount, int indexType, long ib,
                                            int instances, int baseInstance) {
        try { H.passMultiDrawIndexed.invokeExact(pass, prim, params, drawCount, indexType, ib, instances, baseInstance); }
        catch (Throwable t) { throw rethrow(t); }
    }

    public static void passMultiDraw(long pass, int prim, MemorySegment params, int drawCount, int instances, int baseInstance) {
        try { H.passMultiDraw.invokeExact(pass, prim, params, drawCount, instances, baseInstance); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void passDrawIndexedIndirect(long pass, int prim, int indexType, long ib, long args, long argOffset, int drawCount, int stride) {
        try { H.passDrawIndexedIndirect.invokeExact(pass, prim, indexType, ib, args, argOffset, drawCount, stride); }
        catch (Throwable t) { throw rethrow(t); }
    }

    public static void passDrawIndirect(long pass, int prim, long args, long argOffset, int drawCount, int stride) {
        try { H.passDrawIndirect.invokeExact(pass, prim, args, argOffset, drawCount, stride); } catch (Throwable t) { throw rethrow(t); }
    }

    // ---- presentation ----

    public static void layerSetup(long d, long layer) {
        try { H.layerSetup.invokeExact(d, layer); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void layerConfigure(long layer, int w, int h, boolean vsync) {
        try { H.layerConfigure.invokeExact(layer, w, h, vsync ? 1 : 0); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long layerNextDrawable(long layer) {
        try { return (long) H.layerNextDrawable.invokeExact(layer); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void presentBlit(long frame, long drawable, long srcView, int w, int h) {
        try { H.presentBlit.invokeExact(frame, drawable, srcView, w, h); } catch (Throwable t) { throw rethrow(t); }
    }

    public static long poolPush() {
        try { return (long) H.poolPush.invokeExact(); } catch (Throwable t) { throw rethrow(t); }
    }

    public static void poolPop(long token) {
        try { H.poolPop.invokeExact(token); } catch (Throwable t) { throw rethrow(t); }
    }
}
