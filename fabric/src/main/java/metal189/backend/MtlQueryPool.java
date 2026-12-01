package metal189.backend;

import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.OptionalLong;

/** Timestamp queries are not recorded (the GPU timer shows no value). */
public class MtlQueryPool implements GpuQueryPool {
    private final int size;

    MtlQueryPool(int size) { this.size = size; }

    @Override public int size() { return this.size; }
    @Override public OptionalLong getValue(int index) { return OptionalLong.empty(); }

    @Override
    public OptionalLong[] getValues(int index, int count) {
        OptionalLong[] out = new OptionalLong[count];
        java.util.Arrays.fill(out, OptionalLong.empty());
        return out;
    }

    @Override public void close() {}
}
