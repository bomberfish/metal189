package metal189.backend;

/** Something released once the GPU has finished every frame that may use it. */
@FunctionalInterface
public interface Destroyable {
    void destroy();
}
