package metal189.backend;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.ColorTargetState;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;
import com.mojang.renderpearl.api.pipeline.PolygonMode;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.backend.api.BackendRenderPipeline;
import com.mojang.renderpearl.backend.api.SpvModule;
import com.mojang.renderpearl.util.ShaderCompileException;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** A render pipeline state compiled from the pipeline's translated shaders (MSL 4.0, MTL4Compiler). */
public class MtlPipeline implements BackendRenderPipeline {
    private static final boolean DUMP = Boolean.getBoolean("metal189.dumpShaders");

    private final MtlDevice device;
    private final String name;
    private final long state;
    private final long vertexLibrary, fragmentLibrary;
    private final long depthState;
    private final List<BindGroupLayout.UniformDescription> uniforms;
    private final boolean[] uniformUsed;
    private final int pushConstantSize;
    private final boolean cull, wireframe, fan;
    private final int primitive;
    private final float depthBias, depthSlope;
    private final BackendRenderPipeline.CreateInfo info;
    private final boolean engineDrawn;

    /** What the engine draws itself when the advanced pipeline is on: terrain and clouds. */
    private static final java.util.Set<String> ENGINE_DRAWN = java.util.Set.of(
        "minecraft:pipeline/solid_terrain", "minecraft:pipeline/solid_terrain_multidraw", "minecraft:pipeline/cutout_terrain",
        "minecraft:pipeline/cutout_terrain_multidraw", "minecraft:pipeline/translucent_terrain", "minecraft:pipeline/translucent_terrain_multidraw",
        "minecraft:pipeline/clouds", "minecraft:pipeline/flat_clouds");
    private boolean closed;

    private MtlPipeline(MtlDevice device, CreateInfo info, long state, long vlib, long flib, boolean[] used) {
        this.device = device;
        this.info = info;
        this.name = info.name();
        this.state = state;
        this.vertexLibrary = vlib;
        this.fragmentLibrary = flib;
        this.uniforms = info.uniforms();
        this.uniformUsed = used;
        this.pushConstantSize = info.pushConstantsSize();
        DepthStencilState d = info.depthStencilState();
        this.depthState = d != null ? device.depthState(MtlFormats.compare(d.depthTest()), d.writeDepth()) : device.depthState(0, false);
        this.depthBias = d != null ? d.depthBiasConstant() : 0f;
        this.depthSlope = d != null ? d.depthBiasScaleFactor() : 0f;
        this.cull = info.cull();
        this.wireframe = info.polygonMode() == PolygonMode.WIREFRAME;
        this.primitive = MtlFormats.primitive(info.primitiveTopology());
        this.fan = info.primitiveTopology() == PrimitiveTopology.TRIANGLE_FAN;
        this.engineDrawn = ENGINE_DRAWN.contains(info.name());
    }

    public static MtlPipeline compile(MtlDevice device, CreateInfo info) {
        int uniformCount = info.uniforms().size();
        if (uniformCount > MtlPass.MAX_UNIFORMS) throw new IllegalStateException(info.name() + " has more uniforms than Metal binds");
        boolean[] used = new boolean[uniformCount];
        long vlib = 0L, flib = 0L;
        String ventry = null, fentry = null;
        boolean points = info.primitiveTopology() == PrimitiveTopology.POINTS;
        try {
            for (CreateInfo.Shader shader : info.shaders()) {
                SpvModule module = shader.module();
                SpvModule.Reflection reflection;
                try {
                    reflection = module.reflect();
                } catch (ShaderCompileException e) {
                    throw new IllegalStateException("cannot reflect " + shader.name(), e);
                }
                for (SpvModule.Reflection.Descriptor d : reflection.descriptors()) {
                    if (d.binding() < uniformCount) used[d.binding()] = true;
                }
                MtlShaders.Result msl = MtlShaders.translate(module, uniformCount, points);
                boolean vertex = module.type() == ShaderType.VERTEX;
                if (DUMP) Mtl.LOG.info("metal189: {} {} shader:\n{}", info.name(), vertex ? "vertex" : "fragment", msl.source());
                long lib;
                try {
                    lib = Mtl.library(device.handle(), msl.source(), info.name() + (vertex ? " vertex" : " fragment"));
                } catch (IllegalStateException e) {
                    Mtl.LOG.error("metal189: Metal rejected the {} shader {} of {}:\n{}", vertex ? "vertex" : "fragment", shader.name(), info.name(),
                        msl.source());
                    throw e;
                }
                if (vertex) {
                    vlib = lib;
                    ventry = msl.entryPoint();
                } else {
                    flib = lib;
                    fentry = msl.entryPoint();
                }
            }
            if (vlib == 0L) throw new IllegalStateException(info.name() + " has no vertex shader");
            long state = Mtl.pipeline(device.handle(), vlib, ventry, flib, fentry, describe(info), info.name());
            return new MtlPipeline(device, info, state, vlib, flib, used);
        } catch (RuntimeException e) {
            if (vlib != 0L) Mtl.release(vlib);
            if (flib != 0L) Mtl.release(flib);
            throw e;
        }
    }

    /** The descriptor backend.mm's mb_pipeline reads. */
    static int[] describe(CreateInfo info) {
        IntArrayList d = new IntArrayList();
        d.add(info.vertexBuffers().size());
        for (CreateInfo.VertexBuffer vb : info.vertexBuffers()) {
            d.add(vb.bufferSlot());
            d.add(vb.stride());
            d.add(vb.stepRate());
        }
        d.add(info.attribBindings().size());
        for (CreateInfo.AttribBinding a : info.attribBindings()) {
            d.add(a.location());
            d.add(a.bufferSlot());
            d.add(a.offset());
            d.add(MtlFormats.format(a.format()));
        }
        List<ColorTargetState> targets = info.colorTargetStates();
        d.add(targets.size());
        for (ColorTargetState t : targets) {
            if (t == null) {
                for (int i = 0; i < 9; i++) d.add(i == 0 ? -1 : 0);
                continue;
            }
            d.add(MtlFormats.format(t.format()));
            d.add(t.writeMask());
            BlendFunction b = t.blendFunction().orElse(null);
            d.add(b != null ? 1 : 0);
            if (b != null) {
                d.add(MtlFormats.blendFactor(b.color().sourceFactor()));
                d.add(MtlFormats.blendFactor(b.color().destFactor()));
                d.add(MtlFormats.blendOp(b.color().op()));
                d.add(MtlFormats.blendFactor(b.alpha().sourceFactor()));
                d.add(MtlFormats.blendFactor(b.alpha().destFactor()));
                d.add(MtlFormats.blendOp(b.alpha().op()));
            } else {
                for (int i = 0; i < 6; i++) d.add(0);
            }
        }
        d.add(MtlFormats.primitive(info.primitiveTopology()));
        return d.toIntArray();
    }

    public String name() { return this.name; }
    public CreateInfo info() { return this.info; }
    public long state() { return this.state; }
    public long depthState() { return this.depthState; }
    public boolean cull() { return this.cull; }
    public boolean wireframe() { return this.wireframe; }
    public boolean fan() { return this.fan; }
    public boolean engineDrawn() { return this.engineDrawn; }
    public int primitive() { return this.primitive; }
    public float depthBias() { return this.depthBias; }
    public float depthSlope() { return this.depthSlope; }
    public int pushConstantSize() { return this.pushConstantSize; }
    public int uniformCount() { return this.uniforms.size(); }
    public boolean uniformUsed(int i) { return this.uniformUsed[i]; }
    public String uniformName(int i) { return this.uniforms.get(i).name(); }
    public UniformType uniformType(int i) { return this.uniforms.get(i).type(); }
    public @Nullable GpuFormat uniformFormat(int i) { return this.uniforms.get(i).gpuFormat(); }

    /** Index of the uniform with this name, or -1. */
    public int uniformIndex(String name) {
        for (int i = 0; i < this.uniforms.size(); i++) if (this.uniforms.get(i).name().equals(name)) return i;
        return -1;
    }

    @Override
    public boolean isClosed() { return this.closed; }

    @Override
    public void close() {
        if (this.closed) return;
        this.closed = true;
        this.device.encoder().destroyLater(() -> {
            Mtl.release(this.state);
            Mtl.release(this.vertexLibrary);
            if (this.fragmentLibrary != 0L) Mtl.release(this.fragmentLibrary);
        });
    }
}
