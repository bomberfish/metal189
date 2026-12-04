package metal189.world;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import metal189.backend.Mtl;
import metal189.backend.MtlBuffer;
import metal189.backend.MtlTextureView;
import metal189.config.Config;
import metal189.engine.Eng;
import metal189.mixin.DrawAccessor;
import metal189.mixin.FeatureRenderDispatcherAccessor;
import metal189.mixin.RenderGroupAccessor;
import metal189.mixin.RenderTypeFeatureRendererAccessor;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;

/**
 * Entities in Engine on 26.3: the engine draws Minecraft's own entity draws. metal189 is
 * Minecraft's GPU backend, and Minecraft builds every model draw of the frame (mobs, players,
 * block entities: ModelFeatureRenderer) into vertex buffers before the frame's passes run. So once
 * the level's frame is prepared, its solid and cutout entity draws are handed to the engine as
 * they are (buffer, offset, vertex format, texture), drawn with the world (lit, shadowed, in
 * ray-traced reflections), and Minecraft skips exactly those draws when it executes the frame.
 * Nothing is built twice. Layers over a model's surface (banner patterns, armor trims, wolf armor
 * cracks) go to the engine as decals, enchanted armor with its glint; translucent and other
 * layers stay Minecraft's. Players are drawn alpha-tested while this is on (PlayerRenderTypeMixin).
 */
public final class EntityDraws {
    private EntityDraws() {}

    private static final Set<StagedVertexBuffer.ExecuteInfo> CLAIMED = new HashSet<>();
    private static final List<long[]> DRAWS = new ArrayList<>();   // {buffer, byte offset, vertices, format, texture, flags}
    private static final Map<Long, Integer> TEXTURE_IDS = new HashMap<>();
    private static final Map<Integer, Long> USED = new HashMap<>();   // engine texture id -> texture handle, this frame
    private static final Map<VertexFormat, Integer> FORMATS = new IdentityHashMap<>();   // 0: not drawable
    private static final Map<String, Integer> KINDS = new HashMap<>();
    private static int nextTexture = 0x51000000, nextFormat = 9100;
    private static Object frame;          // the level's prepared frame the draws came from
    private static boolean drawn;         // the engine drew them this frame
    private static int executing;         // Minecraft is executing that frame (nesting depth)
    private static boolean warned;

    public static boolean active() { return Config.entitiesInEngine && Pipeline.advanced(); }

    /** Engine texture ids of Minecraft's glint textures (advanced.h kGlintTexArmor, kGlintTexItem). */
    public static final int GLINT_ARMOR = 0x51FFFF00, GLINT_ITEM = 0x51FFFF01;

    /** LevelRenderer.render, after its frame is prepared (vertices uploaded). */
    public static void collect(FeatureRenderDispatcher dispatcher, Object preparedFrame) {
        CLAIMED.clear();
        DRAWS.clear();
        USED.clear();
        frame = null;
        drawn = false;
        executing = 0;
        if (!active()) return;
        try {
            FeatureRenderDispatcherAccessor acc = (FeatureRenderDispatcherAccessor) dispatcher;
            Object renderer = acc.metal189$renderers().get(ModelFeatureRenderer.TYPE);
            if (!(renderer instanceof RenderTypeFeatureRendererAccessor rr)) return;
            StagedVertexBuffer staged = acc.metal189$stagedVertexBuffer();
            for (Object group : rr.metal189$groups()) {
                RenderGroupAccessor g = (RenderGroupAccessor) group;
                List<StagedVertexBuffer.Draw> draws = g.metal189$draws();
                List<PreparedRenderType> types = g.metal189$drawRenderTypes();
                for (int i = 0; i < draws.size() && i < types.size(); i++) {
                    PreparedRenderType type = types.get(i);
                    int flags = kind(type.name());
                    StagedVertexBuffer.Draw draw = draws.get(i);
                    if (flags < 0 || draw.isEmpty()) continue;
                    VertexFormat vf = ((DrawAccessor) draw).metal189$format();
                    int format = format(vf);
                    if (format == 0) continue;
                    GpuTextureView view = null, glint = null;
                    for (PreparedRenderType.Texture t : type.textures()) {
                        if ("Sampler0".equals(t.name())) view = t.textureView();
                        else if ("GlintSampler".equals(t.name())) glint = t.textureView();
                    }
                    if (!(view instanceof MtlTextureView mv)) continue;
                    if ((flags & (16 | 32)) != 0) {
                        if (!(glint instanceof MtlTextureView gv)) continue;
                        USED.put((flags & 16) != 0 ? GLINT_ARMOR : GLINT_ITEM, gv.texture().handle());
                    }
                    StagedVertexBuffer.ExecuteInfo info = staged.getExecuteInfo(draw);
                    if (info.topology() != PrimitiveTopology.QUADS || info.indexCount() % 6 != 0 || !(info.vertexBuffer() instanceof MtlBuffer vb))
                        continue;
                    // the draw's first vertex: its quads in order, or (sorted on upload: banner patterns) in an
                    // index buffer of its own, in some order. Decals are drawn in any order, from their first vertex
                    long first;
                    if (info.customIndexBuffer() == null) {
                        if (info.firstIndex() % 6 != 0) continue;
                        first = info.baseVertex() + info.firstIndex() / 6 * 4;
                    } else {
                        int min = (flags & 8) != 0 ? lowestIndex(info) : -1;
                        if (min < 0 || min % 4 != 0) continue;
                        first = info.baseVertex() + min;
                    }
                    long handle = mv.texture().handle();
                    int tex = TEXTURE_IDS.computeIfAbsent(handle, h -> nextTexture++);
                    USED.put(tex, handle);
                    DRAWS.add(new long[] {vb.handle(), first * vf.getVertexSize(), info.indexCount() / 6 * 4, format, tex, flags});
                    CLAIMED.add(info);
                }
            }
            frame = preparedFrame;
        } catch (Throwable t) {
            CLAIMED.clear();
            DRAWS.clear();
            if (!warned) {
                warned = true;
                Mtl.LOG.warn("metal189: entities in engine failed (left to Minecraft)", t);
            }
        }
    }

    /** The lowest vertex a draw with its own (CPU-visible) index buffer uses, or -1. */
    private static int lowestIndex(StagedVertexBuffer.ExecuteInfo info) {
        if (!(info.customIndexBuffer() instanceof MtlBuffer ib) || ib.contents() == 0) return -1;
        int size = info.indexType().bytes;
        long from = (long) info.firstIndex() * size, bytes = (long) info.indexCount() * size;
        if (from < 0 || from + bytes > ib.size()) return -1;
        java.lang.foreign.MemorySegment m = java.lang.foreign.MemorySegment.ofAddress(ib.contents() + from).reinterpret(bytes);
        int min = Integer.MAX_VALUE;
        for (int i = 0; i < info.indexCount(); i++) {
            int v = size == 2 ? Short.toUnsignedInt(m.get(java.lang.foreign.ValueLayout.JAVA_SHORT_UNALIGNED, (long) i * 2))
                              : m.get(java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED, (long) i * 4);
            if (v < min) min = v;
        }
        return min == Integer.MAX_VALUE ? -1 : min;
    }

    /** Before the engine renders (WorldRender), after PlayerCapture.submit: the draws and their textures, to it. */
    public static void submit() {
        for (Map.Entry<Integer, Long> e : USED.entrySet()) Eng.texture(e.getKey(), e.getValue());
        for (long[] d : DRAWS) Eng.addDraw(d[0], d[1], (int) d[2], (int) d[3], (int) d[4], (int) d[5]);
    }

    /** The engine drew this frame (its draws included). */
    public static void rendered(boolean ok) { drawn = ok && !DRAWS.isEmpty(); }

    /** PreparedFrame.executePhase (any phase), start and end. */
    public static void executing(Object preparedFrame, boolean on) {
        if (preparedFrame == frame) executing = Math.max(0, executing + (on ? 1 : -1));
    }

    /** Minecraft is about to draw this: skipped when the engine drew it. */
    public static boolean skip(StagedVertexBuffer.ExecuteInfo info) { return executing > 0 && drawn && CLAIMED.contains(info); }

    /**
     * Entity render types the engine draws, as its draw flags: solid (0) and alpha-tested (1); decals
     * over the model's surface (8: blended, 9: alpha-tested), which Minecraft draws depth-equal;
     * enchanted armor (16: armor glint) and solid enchanted models (32: item glint). -1: Minecraft's.
     */
    private static int kind(String name) {
        Integer k = KINDS.get(name);
        if (k != null) return k;
        int v = switch (name) {
            case "banner_pattern", "wolf_armor_cracks" -> 8;
            case "armor_trim", "armor_trim_decal" -> 9;
            case "armor_cutout_no_cull_glint" -> 1 | 16;
            case "entity_solid_glint" -> 32;
            default -> -1;
        };
        if (v < 0 && !name.contains("glint") && !name.contains("translucent") && !name.contains("emissive") && !name.contains("outline")
            && (name.startsWith("entity_solid") || name.startsWith("entity_cutout") || name.startsWith("entity_smooth_cutout")
                || name.equals("armor_cutout_no_cull")))
            v = name.contains("cutout") ? 1 : 0;
        KINDS.put(name, v);
        return v;
    }

    /** The engine's id for a vertex format (registered the first time), or 0 when it has no position, uv or normal. */
    private static int format(VertexFormat vf) {
        Integer id = FORMATS.get(vf);
        if (id != null) return id;
        int[] attrs = new int[30];
        int n = 0;
        boolean pos = false, uv = false;
        for (VertexFormatElement e : vf.getElements()) {
            int kind = switch (e.name()) {
                case "Position" -> 0;
                case "Color" -> 1;
                case "UV0" -> 2;
                case "UV2" -> 3;
                case "Normal" -> 4;
                case "UV1" -> 5;   // the overlay (hurt flash)
                default -> -1;
            };
            int[] gl = glType(e.format());
            if (kind < 0 || gl == null) continue;
            attrs[n * 5] = kind;
            attrs[n * 5 + 1] = gl[0];
            attrs[n * 5 + 2] = gl[1];
            attrs[n * 5 + 3] = e.offset();
            attrs[n * 5 + 4] = gl[2];
            n++;
            pos |= kind == 0;
            uv |= kind == 2;
        }
        int v = 0;
        if (pos && uv) {
            v = nextFormat++;
            Eng.registerFormat(v, vf.getVertexSize(), java.util.Arrays.copyOf(attrs, n * 5), n);
        }
        FORMATS.put(vf, v);
        return v;
    }

    /** {GL type, components, normalised} for a vertex element's format, or null. */
    private static int[] glType(GpuFormat f) {
        String s = f.name();
        int comps = s.startsWith("RGBA") ? 4 : s.startsWith("RGB") ? 3 : s.startsWith("RG") ? 2 : s.startsWith("R") ? 1 : 0;
        if (comps == 0) return null;
        if (s.endsWith("32_FLOAT")) return new int[] {0x1406, comps, 0};
        if (s.endsWith("8_UNORM")) return new int[] {0x1401, comps, 1};
        if (s.endsWith("8_SNORM")) return new int[] {0x1400, comps, 1};
        if (s.endsWith("8_UINT")) return new int[] {0x1401, comps, 0};
        if (s.endsWith("8_SINT")) return new int[] {0x1400, comps, 0};
        if (s.endsWith("16_UNORM")) return new int[] {0x1403, comps, 1};
        if (s.endsWith("16_SNORM")) return new int[] {0x1402, comps, 1};
        if (s.endsWith("16_UINT")) return new int[] {0x1403, comps, 0};
        if (s.endsWith("16_SINT")) return new int[] {0x1402, comps, 0};
        return null;
    }
}
