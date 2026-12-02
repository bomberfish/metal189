package metal189.gui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import metal189.config.Config;
import metal189.config.Options;
import metal189.config.Options.Opt;
import metal189.world.Pipeline;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.OptionsList;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/**
 * The metal189 settings, generated from the shared option table (common/java Options) like
 * the 1.8.9 mod's menu: the main page holds the shaders switch, the quality profile and links
 * to one page per topic. In a world the menu leaves the view clear so changes show live.
 */
public class SettingsScreen extends OptionsSubScreen {
    private static final String MAIN = "main";

    private final String page;
    private final Map<AbstractWidget, Opt> widgets = new LinkedHashMap<>();
    private Button profile;
    private static Component status = Component.empty();   // the last export or import

    public SettingsScreen(Screen parent) { this(parent, MAIN); }

    /** One page of the settings. */
    public static SettingsScreen page(Screen parent, String page) { return new SettingsScreen(parent, page); }

    private SettingsScreen(Screen parent, String page) {
        super(parent, Minecraft.getInstance().options, title(page));
        this.page = page;
    }

    private static Component title(String page) {
        Component t = Component.translatable("metal189.gui.title");
        return MAIN.equals(page) ? t : Component.empty().append(t).append(" - ").append(Component.translatable("metal189.page." + page));
    }

    /** Pages with at least one option on this platform. */
    private static boolean hasOptions(String page) {
        for (Opt o : Options.page(page)) if (Config.supports(o.key)) return true;
        return false;
    }

    @Override
    protected void addOptions() {
        this.widgets.clear();
        List<AbstractWidget> cells = new ArrayList<>();
        for (Opt o : Options.page(this.page)) {
            if (!Config.supports(o.key)) continue;
            AbstractWidget w = o.kind == Options.Kind.SLIDER ? new Slider(o) : Button.builder(Component.empty(), b -> this.pressed(o)).width(150).build();
            String desc = "metal189.opt." + o.key + ".desc";
            if (has(desc)) w.setTooltip(Tooltip.create(Component.translatable(desc)));
            this.widgets.put(w, o);
            cells.add(w);
        }
        if (MAIN.equals(this.page)) {
            this.profile = Button.builder(Component.empty(), b -> this.cycleProfile()).width(150)
                .tooltip(Tooltip.create(Component.translatable("metal189.gui.profile.desc"))).build();
            cells.add(this.profile);
            this.list.addSmall(cells);
            cells.clear();
            for (String p : Options.PAGES) {
                if (!hasOptions(p)) continue;
                cells.add(Button.builder(Component.translatable("metal189.page." + p).append("..."),
                    b -> this.minecraft.gui.setScreen(new SettingsScreen(this, p))).width(150).build());
            }
            this.list.addSmall(cells);   // export and import get a row of their own
            cells.clear();
            cells.add(Button.builder(Component.translatable("metal189.gui.export"), b -> this.exportSettings()).width(150)
                .tooltip(Tooltip.create(Component.translatable("metal189.gui.export.desc"))).build());
            cells.add(Button.builder(Component.translatable("metal189.gui.import"), b -> this.importSettings()).width(150)
                .tooltip(Tooltip.create(Component.translatable("metal189.gui.import.desc"))).build());
        }
        this.list.addSmall(cells);
        this.refresh();
    }

    @Override
    protected void addFooter() {
        if (MAIN.equals(this.page)) {
            super.addFooter();
            return;
        }
        var footer = this.layout.addToFooter(net.minecraft.client.gui.layouts.LinearLayout.horizontal().spacing(8));
        footer.addChild(Button.builder(Component.translatable("metal189.gui.reset"), b -> this.reset()).width(150).build());
        footer.addChild(Button.builder(CommonComponents.GUI_DONE, b -> this.onClose()).width(150).build());
    }

    /** Export Settings: to the clipboard, and a file next to the settings file. */
    private void exportSettings() {
        this.minecraft.keyboardHandler.setClipboard(Config.exportSettings());
        try {
            java.io.File f = Config.exportToFile();
            status = Component.translatable("metal189.gui.exported", f.getName());
        } catch (java.io.IOException e) {
            status = Component.translatable("metal189.gui.exportedClipboard");
        }
    }

    /** Import Settings: from the clipboard, or the import file when the clipboard holds none. */
    private void importSettings() {
        int n = Config.importSettings(this.minecraft.keyboardHandler.getClipboard());
        String from = "clipboard";
        if (n == 0 && Config.importFile().isFile()) {
            try {
                n = Config.importSettings(new String(java.nio.file.Files.readAllBytes(Config.importFile().toPath()), java.nio.charset.StandardCharsets.UTF_8));
                from = Config.importFile().getName();
            } catch (java.io.IOException ignored) {
            }
        }
        if (n > 0) {
            Pipeline.apply();
            status = Component.translatable("metal189.gui.imported", n, from);
            this.rebuildWidgets();
        } else {
            status = Component.translatable("metal189.gui.importNothing", Config.importFile().getName());
        }
    }

    private void reset() {
        boolean hw = Pipeline.rtAccelerated();
        for (Opt o : Options.page(this.page)) o.set(Options.defaultValue(o, hw));
        Pipeline.apply();
        Config.save();
        this.refresh();
    }

    private void cycleProfile() {
        boolean hw = Pipeline.rtAccelerated();
        int n = Options.PROFILES.length, p = Options.currentProfile(hw);
        Options.applyProfile(p < 0 ? 0 : (p + 1) % n, hw);
        Pipeline.apply();
        Config.save();
        this.refresh();
    }

    private void pressed(Opt o) {
        if (Options.isPreset(o.key)) o.set(Math.max(0, Options.presetLevel(o.key)));   // cycle from what is in effect
        o.cycle(false);
        this.changed(o);
        this.refresh();
    }

    private void changed(Opt o) {
        if (Options.isPreset(o.key)) Options.applyPreset(o);
        Pipeline.apply();
    }

    private void refresh() {
        if (this.profile != null) {
            int p = Options.currentProfile(Pipeline.rtAccelerated());
            this.profile.setMessage(Component.translatable("metal189.gui.profile").append(": ")
                .append(Component.translatable("metal189.profile." + (p < 0 ? "custom" : Options.PROFILES[p]))));
            this.profile.active = Config.shaders;
        }
        for (Map.Entry<AbstractWidget, Opt> e : this.widgets.entrySet()) {
            Opt o = e.getValue();
            AbstractWidget w = e.getKey();
            boolean noRt = (o.needs & Options.NEEDS_RT) != 0 && !Pipeline.rtSupported();
            w.active = !noRt && ((o.needs & Options.NEEDS_SHADERS) == 0 || Config.shaders);
            if (w instanceof Slider s) s.sync();
            else w.setMessage(Component.literal(name(o) + ": " + (noRt ? I18n.get("metal189.gui.unsupported") : value(o))));
        }
    }

    private static boolean has(String key) { return net.minecraft.locale.Language.getInstance().has(key); }

    private static String name(Opt o) { return I18n.get("metal189.opt." + o.key); }

    private static String value(Opt o) {
        if (Options.isPreset(o.key)) {
            int l = Options.presetLevel(o.key);   // the level the individual settings add up to
            return I18n.get(l < 0 ? "metal189.profile.custom" : "metal189.opt." + o.key + "." + l);
        }
        int v = o.get();
        String named = "metal189.opt." + o.key + "." + v;
        if (has(named)) return I18n.get(named);
        return o.kind == Options.Kind.TOGGLE ? I18n.get(v != 0 ? "options.on" : "options.off") : shown(o, v);
    }

    /** A number as shown: units starting with "/10" keep the value in tenths ("/10 blocks": 2.5 blocks). */
    private static String shown(Opt o, int v) {
        if ("palmSize".equals(o.key) && metal189.engine.Eng.ok()) {   // what touches the trackpad now, to set it by
            float[] st = new float[4];
            metal189.engine.Eng.pointerStatus(st);
            return v + (st[0] > 0 ? String.format(Locale.ROOT, " (now %.0f)", st[1]) : " (now \u2013)");
        }
        String named = "metal189.opt." + o.key + ".v" + v;
        if (has(named)) return I18n.get(named);
        if (o.unit.startsWith("/10")) return String.format(Locale.ROOT, "%.1f", v / 10f) + o.unit.substring(3);
        return v + o.unit;
    }

    @Override
    public void tick() {
        super.tick();
        if ("input".equals(this.page)) this.refresh();   // Palm Size shows the trackpad's contacts live
    }

    @Override
    public void removed() {
        Config.save();
        super.removed();
    }

    /** In a world: only light panels behind the header, list and footer, so changes preview live. */
    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        if (this.minecraft.level == null) {
            super.extractBackground(g, mouseX, mouseY, a);
            return;
        }
        int top = this.layout.getHeaderHeight(), bottom = this.height - this.layout.getFooterHeight();
        g.fill(0, 0, this.width, top, 0x60000000);
        g.fill(this.width / 2 - 162, top, this.width / 2 + 162, bottom, 0x50000000);
        g.fill(0, bottom, this.width, this.height, 0x60000000);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor g, int mouseX, int mouseY, float a) {
        super.extractRenderState(g, mouseX, mouseY, a);
        if (MAIN.equals(this.page)) {
            String dev = (metal189.backend.MtlDevice.current() != null ? metal189.backend.MtlDevice.current().getDeviceInfo().name() : "") + (Pipeline.rtSupported() ? " - " + I18n.get("metal189.gui.rtAvailable") : "");
            g.centeredText(this.font, dev, this.width / 2, this.layout.getHeaderHeight() - 11, 0xFFA0A0A0);
            if (!status.getString().isEmpty())
                g.centeredText(this.font, status, this.width / 2, this.height - this.layout.getFooterHeight() - 10, 0xFFFFFF80);
        }
    }

    private final class Slider extends AbstractSliderButton {
        private final Opt o;

        Slider(Opt o) {
            super(0, 0, 150, 20, Component.empty(), 0);
            this.o = o;
            this.sync();
        }

        void sync() {
            this.value = (this.o.get() - this.o.min) / (double) (this.o.max - this.o.min);
            this.updateMessage();
        }

        @Override
        protected void updateMessage() { this.setMessage(Component.literal(name(this.o) + ": " + shown(this.o, this.o.get()))); }

        @Override
        protected void applyValue() {
            int v = this.o.sanitize((int) Math.round(this.o.min + this.value * (this.o.max - this.o.min)));
            if (v != this.o.get()) {
                this.o.set(v);
                SettingsScreen.this.changed(this.o);
            }
            this.value = (v - this.o.min) / (double) (this.o.max - this.o.min);   // snap the knob to the option's step
            this.updateMessage();
        }
    }
}
