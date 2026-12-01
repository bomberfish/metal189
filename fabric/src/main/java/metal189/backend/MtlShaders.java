package metal189.backend;

import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.backend.api.SpvModule;
import java.nio.IntBuffer;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslResourceBinding;

/**
 * Translates the SPIR-V renderpearl compiles Minecraft's GLSL into to Metal Shading Language,
 * with SPIRV-Cross (shipped with the game's LWJGL).
 *
 * Binding layout (backend.mm): descriptor set 0 binding i -> [[buffer(i)]], [[texture(i)]],
 * [[sampler(i)]]; push constants -> [[buffer(15)]]; vertex buffer slot s -> [[buffer(16 + s)]]
 * (the vertex descriptor's buffer index, so the shaders never name it).
 *
 * The vertex stage flips Y: Metal's framebuffer rows run opposite to GL's, and with the flip a
 * render target holds its rows in GL order, so everything the game samples back reads as it
 * would on the other backends. Presenting flips once more.
 */
public final class MtlShaders {
    public static final int PUSH_CONSTANT_BUFFER = 15;
    private static final int MSL_VERSION = 3 << 16 | 2 << 8;   // SPIRV-Cross output for MSL 3.2; compiled as Metal 4
    private static final int EXEC_VERTEX = 0, EXEC_FRAGMENT = 4;

    public record Result(String source, String entryPoint) {}

    private MtlShaders() {}

    public static Result translate(SpvModule module, int uniformCount, boolean points) {
        int model = module.type() == ShaderType.VERTEX ? EXEC_VERTEX : EXEC_FRAGMENT;
        IntBuffer spirv = module.spv().asIntBuffer();
        long context = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer ptr = stack.callocPointer(1);
            check(Spvc.spvc_context_create(ptr), "create a context");
            context = ptr.get(0);
            check(Spvc.spvc_context_parse_spirv(context, spirv, spirv.remaining(), ptr), "parse SPIR-V");
            long ir = ptr.get(0);
            check(Spvc.spvc_context_create_compiler(context, Spvc.SPVC_BACKEND_MSL, ir, Spvc.SPVC_CAPTURE_MODE_TAKE_OWNERSHIP, ptr), "create a compiler");
            long compiler = ptr.get(0);
            check(Spvc.spvc_compiler_create_compiler_options(compiler, ptr), "create options");
            long options = ptr.get(0);
            Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, MSL_VERSION);
            Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM, Spvc.SPVC_MSL_PLATFORM_MACOS);
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_TEXTURE_BUFFER_NATIVE, true);
            // Metal rejects a point size output on pipelines that do not draw points
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_POINT_SIZE_BUILTIN, points);
            Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_POINT_SIZE_DEFAULT, points);
            if (model == EXEC_VERTEX) Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, true);
            check(Spvc.spvc_compiler_install_compiler_options(compiler, options), "install options");

            SpvcMslResourceBinding b = SpvcMslResourceBinding.calloc(stack);
            for (int i = 0; i < uniformCount; i++) {
                Spvc.spvc_msl_resource_binding_init(b);
                b.stage(model).desc_set(0).binding(i).msl_buffer(i).msl_texture(i).msl_sampler(i);
                check(Spvc.spvc_compiler_msl_add_resource_binding(compiler, b), "add a resource binding");
            }
            Spvc.spvc_msl_resource_binding_init(b);
            b.stage(model).desc_set(Spvc.SPVC_MSL_PUSH_CONSTANT_DESC_SET).binding(Spvc.SPVC_MSL_PUSH_CONSTANT_BINDING).msl_buffer(PUSH_CONSTANT_BUFFER);
            check(Spvc.spvc_compiler_msl_add_resource_binding(compiler, b), "bind push constants");

            check(Spvc.spvc_compiler_set_entry_point(compiler, "main", model), "set the entry point");
            check(Spvc.spvc_compiler_compile(compiler, ptr), "compile to MSL");
            String source = MemoryUtil.memUTF8(ptr.get(0));
            String entry = Spvc.spvc_compiler_get_cleansed_entry_point_name(compiler, "main", model);
            return new Result(source, entry);
        } finally {
            if (context != 0L) Spvc.spvc_context_destroy(context);
        }
    }

    private static void check(int result, String what) {
        if (result != Spvc.SPVC_SUCCESS) throw new IllegalStateException("SPIRV-Cross could not " + what + " (" + result + ")");
    }
}
