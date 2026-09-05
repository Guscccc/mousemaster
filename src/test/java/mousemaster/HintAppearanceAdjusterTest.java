package mousemaster;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static mousemaster.Command.HintAdjustmentProperty.FONT_SIZE;
import static mousemaster.Command.HintAdjustmentProperty.FONT_WEIGHT;
import static mousemaster.Command.HintAdjustmentProperty.OUTLINE_THICKNESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HintAppearanceAdjusterTest {

    private static final ViewportFilter FILTER = new ViewportFilter.FixedViewportFilter(
            new Viewport(2560, 1600, 1.5));

    @TempDir
    Path temporaryDirectory;

    @Test
    void userConfigurationUsesFullAppearancePreview() throws Exception {
        Configuration configuration = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration/user-custom.properties"))),
                KeyboardLayout.keyboardLayout("00000409", null));
        Mode mode = configuration.modeMap().get("hint-adjust-mode");
        Mode targetMode = configuration.modeMap().get("hint1-mode");
        HintGridLayout layout = ((HintMeshType.HintGrid) mode.hintMesh().type())
                .layout(FILTER);
        HintGridLayout targetLayout =
                ((HintMeshType.HintGrid) targetMode.hintMesh().type()).layout(FILTER);

        assertEquals("hint1-mode", mode.hintAdjustmentTargetMode());
        assertEquals(targetLayout.maxRowCount(), layout.maxRowCount());
        assertEquals(targetLayout.maxColumnCount(), layout.maxColumnCount());
        assertEquals(targetLayout.layoutRowCount(), layout.layoutRowCount());
        assertEquals(targetLayout.layoutColumnCount(), layout.layoutColumnCount());
        assertEquals(96, mode.hintMesh().keysByFilter().get(FILTER)
                .resolvedSelectionKeys().size());
    }

    @Test
    void adjustmentTargetModeIsConfigurable() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                "idle-mode.to.hint-mode=+f1",
                "hint-mode.hint-adjustment-target-mode=idle-mode"
        ), KeyboardLayout.keyboardLayout("00000409", null));

        assertEquals("idle-mode", configuration.modeMap().get("hint-mode")
                .hintAdjustmentTargetMode());
    }

    @Test
    void repeatedOutlineIncreaseStopsAtMaximum() {
        HintMesh mesh = hintMesh();
        HintAppearanceAdjuster adjuster = new HintAppearanceAdjuster(null);
        assertTrue(adjuster.start("hint-mode", FILTER, mesh));

        HintMesh adjusted = mesh;
        for (int press = 0; press < 100; press++)
            adjusted = adjuster.adjust(adjusted, OUTLINE_THICKNESS, 1);

        assertEquals(3.5, style(adjusted).fontStyle().defaultFontStyle()
                                         .outlineThickness());
        assertSame(adjusted, adjuster.adjust(adjusted, OUTLINE_THICKNESS, 1));
    }

    @Test
    void adjustmentCommandsAreConfigurable() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                "idle-mode.start-hint-adjustment=+enter",
                "idle-mode.increase-hint-font-size=+uparrow",
                "idle-mode.decrease-hint-font-size=+downarrow",
                "idle-mode.increase-hint-font-weight=+rightarrow",
                "idle-mode.decrease-hint-font-weight=+leftarrow",
                "idle-mode.increase-hint-outline-thickness=+pageup",
                "idle-mode.decrease-hint-outline-thickness=+pagedown",
                "idle-mode.lock-hint-adjustment=+enter",
                "idle-mode.cancel-hint-adjustment=+esc"
        ), KeyboardLayout.keyboardLayout("00000409", null));

        List<Command> commands = configuration.modeMap().get("idle-mode").comboMap()
                                              .commandsByCombo().values().stream()
                                              .flatMap(List::stream).toList();
        assertTrue(commands.contains(new Command.StartHintAdjustment()));
        assertTrue(commands.contains(new Command.AdjustHintAppearance(FONT_SIZE, 1)));
        assertTrue(commands.contains(new Command.AdjustHintAppearance(FONT_SIZE, -1)));
        assertTrue(commands.contains(new Command.AdjustHintAppearance(FONT_WEIGHT, 1)));
        assertTrue(commands.contains(new Command.AdjustHintAppearance(FONT_WEIGHT, -1)));
        assertTrue(commands.contains(
                new Command.AdjustHintAppearance(OUTLINE_THICKNESS, 1)));
        assertTrue(commands.contains(
                new Command.AdjustHintAppearance(OUTLINE_THICKNESS, -1)));
        assertTrue(commands.contains(new Command.LockHintAdjustment()));
        assertTrue(commands.contains(new Command.CancelHintAdjustment()));
    }

    @Test
    void propertiesAdjustIndependentlyAndLockToActiveViewport() throws Exception {
        Path configurationPath = temporaryDirectory.resolve("mousemaster.properties");
        Files.writeString(configurationPath, String.join("\r\n", List.of(
                "hint-mode.hint.font-size.2560x1600-150%=7",
                "hint-mode.hint.prefix-font-size.2560x1600-150%=7",
                "hint-mode.hint.font-weight.2560x1600-150%=extra-bold",
                "hint-mode.hint.prefix-font-weight.2560x1600-150%=extra-bold",
                "hint-mode.hint.font-outline-thickness.2560x1600-150%=2",
                "hint-mode.hint.prefix-font-outline-thickness.2560x1600-150%=2",
                "unchanged=value",
                ""
        )), StandardCharsets.UTF_8);

        HintMesh mesh = hintMesh();
        HintAppearanceAdjuster adjuster = new HintAppearanceAdjuster(configurationPath);
        assertTrue(adjuster.start("hint-mode", FILTER, mesh));

        HintMesh sizeAdjusted = adjuster.adjust(mesh, FONT_SIZE, 1);
        FontStyle afterSize = style(sizeAdjusted).fontStyle().defaultFontStyle();
        assertEquals(7.5, afterSize.size());
        assertEquals(FontWeight.EXTRA_BOLD, afterSize.weight());
        assertEquals(2, afterSize.outlineThickness());

        HintMesh weightAdjusted = adjuster.adjust(sizeAdjusted, FONT_WEIGHT, 1);
        FontStyle afterWeight = style(weightAdjusted).fontStyle().defaultFontStyle();
        assertEquals(7.5, afterWeight.size());
        assertEquals(FontWeight.BLACK, afterWeight.weight());
        assertEquals(2, afterWeight.outlineThickness());

        HintMesh outlineAdjusted =
                adjuster.adjust(weightAdjusted, OUTLINE_THICKNESS, 1);
        FontStyle afterOutline = style(outlineAdjusted).fontStyle().defaultFontStyle();
        assertEquals(7.5, afterOutline.size());
        assertEquals(FontWeight.BLACK, afterOutline.weight());
        assertEquals(2.5, afterOutline.outlineThickness());
        assertEquals(7.5, style(outlineAdjusted).prefixFontStyle()
                                                .defaultFontStyle().size());

        adjuster.lock();

        String saved = Files.readString(configurationPath, StandardCharsets.UTF_8);
        assertTrue(saved.contains("hint-mode.hint.font-size.2560x1600-150%=7.5"));
        assertTrue(saved.contains("hint-mode.hint.prefix-font-size.2560x1600-150%=7.5"));
        assertTrue(saved.contains("hint-mode.hint.font-weight.2560x1600-150%=black"));
        assertTrue(saved.contains("hint-mode.hint.prefix-font-weight.2560x1600-150%=black"));
        assertTrue(saved.contains(
                "hint-mode.hint.font-outline-thickness.2560x1600-150%=2.5"));
        assertTrue(saved.contains(
                "hint-mode.hint.prefix-font-outline-thickness.2560x1600-150%=2.5"));
        assertTrue(saved.contains("unchanged=value"));
    }

    @Test
    void cancellingRestoresTheOriginalStyleWithoutWriting() throws Exception {
        Path configurationPath = temporaryDirectory.resolve("mousemaster.properties");
        Files.writeString(configurationPath, "unchanged=value\n", StandardCharsets.UTF_8);
        HintMesh mesh = hintMesh();
        HintAppearanceAdjuster adjuster = new HintAppearanceAdjuster(configurationPath);
        adjuster.start("hint-mode", FILTER, mesh);
        HintMesh adjusted = adjuster.adjust(mesh, FONT_SIZE, 1);

        HintMesh restored = adjuster.cancel(adjusted);

        assertEquals(style(mesh), style(restored));
        assertEquals("unchanged=value\n",
                Files.readString(configurationPath, StandardCharsets.UTF_8));
    }

    private static HintMesh hintMesh() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                "idle-mode.stop-commands-from-previous-mode=true",
                "idle-mode.to.hint-mode=+f1",
                "hint-mode.hint.type=grid",
                "hint-mode.hint.font-size.2560x1600-150%=7",
                "hint-mode.hint.prefix-font-size.2560x1600-150%=7",
                "hint-mode.hint.font-weight.2560x1600-150%=extra-bold",
                "hint-mode.hint.prefix-font-weight.2560x1600-150%=extra-bold",
                "hint-mode.hint.font-outline-thickness.2560x1600-150%=2",
                "hint-mode.hint.prefix-font-outline-thickness.2560x1600-150%=2"
        ), KeyboardLayout.keyboardLayout("00000409", null));
        return new HintMesh(true, List.of(), 0, List.of(),
                configuration.modeMap().get("hint-mode").hintMesh().styleByFilter(),
                new Rectangle(0, 0, 2560, 1600), null, null);
    }

    private static HintMeshStyle style(HintMesh mesh) {
        return mesh.styleByFilter().get(FILTER);
    }
}
