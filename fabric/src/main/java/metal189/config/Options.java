package metal189.config;

import metal189.backend.Mtl;

/** metal189's settings registry. */
public final class Options {
    private Options() {}

    /** Sets a setting by key from text (tests, commands). */
    public static void set(String key, String value) {
        Mtl.LOG.warn("metal189: no setting {}", key);
    }
}
