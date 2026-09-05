package mousemaster;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static mousemaster.ViewportFilter.AnyViewportFilter.ANY_VIEWPORT_FILTER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShiftedHintSelectionKeysTest {

    private static final String BASE_KEY_NAMES =
            "` 1 2 3 4 5 6 7 8 9 0 - = tab " +
            "q w e r t y u i o p [ ] backslash " +
            "a s d f g h j k l ; ' " +
            "z x c v b n m , . / space";
    private static final String SHIFTED_KEY_NAMES =
            "` 1 2 3 4 5 6 7 8 9 0 - = " +
            "q w e r t y u i o p [ ] backslash " +
            "a s d f g h j k l ; ' " +
            "z x c v b n m , . /";

    @Test
    void expandsTheMacAlphabetInTheConfiguredOrder() {
        HintMeshKeys keys = keys(BASE_KEY_NAMES, SHIFTED_KEY_NAMES);

        List<Key> resolved = keys.resolvedSelectionKeys();
        assertEquals(96, resolved.size());
        assertEquals(
                "`1234567890-=⇥qwertyuiop[]\\asdfghjkl;'zxcvbnm,./␣" +
                "~!@#$%^&*()_+QWERTYUIOP{}|ASDFGHJKL:\"ZXCVBNM<>?",
                resolved.stream().map(Key::hintLabel).reduce("", String::concat));
    }

    @Test
    void resolvesShiftedAndUnshiftedPressesToDifferentHintSymbols() {
        HintMeshKeys keys = keys(BASE_KEY_NAMES, SHIFTED_KEY_NAMES);
        Key a = Key.ofName("a");

        assertEquals("a", keys.resolveSelectionKey(a, false).hintLabel());
        assertEquals("A", keys.resolveSelectionKey(a, true).hintLabel());
        assertEquals("1", keys.resolveSelectionKey(Key.ofName("1"), false).hintLabel());
        assertEquals("!", keys.resolveSelectionKey(Key.ofName("1"), true).hintLabel());
        assertEquals("⇥", keys.resolveSelectionKey(Key.tab, true).hintLabel());
        assertEquals("␣", keys.resolveSelectionKey(Key.space, true).hintLabel());
    }

    @Test
    void configurationsWithoutShiftedKeysKeepTheirExistingKeysAndLabels() {
        List<Key> base = keyList("a b");
        HintMeshKeys keys = new HintMeshKeys.HintMeshKeysBuilder()
                .selectionKeys(base)
                .shiftedSelectionKeys(List.of())
                .rowKeyOffset(0)
                .build(null);

        assertEquals("AB", keys.resolvedSelectionKeys().stream()
                               .map(Key::hintLabel).reduce("", String::concat));
        assertSame(base.getFirst(), keys.resolveSelectionKey(base.getFirst(), true));
    }

    @Test
    void shiftedKeysMustAlsoBeBaseSelectionKeys() {
        assertThrows(IllegalArgumentException.class, () ->
                new HintMeshKeys(keyList("a b"), keyList("c d"), 0));
    }

    @Test
    void parserAcceptsShiftedSelectionKeysAndNone() {
        Configuration shifted = ConfigurationParser.parse(List.of(
                        "key-alias.base.us-qwerty=a b",
                        "key-alias.shifted.us-qwerty=a b",
                        "idle-mode.hint.type=ui",
                        "idle-mode.hint.selection-keys=base",
                        "idle-mode.hint.shifted-selection-keys=shifted"),
                KeyboardLayout.keyboardLayout("00000409", null));
        HintMeshKeys shiftedKeys = shifted.modeMap().get("idle-mode").hintMesh()
                                             .keysByFilter().get(ANY_VIEWPORT_FILTER);
        assertEquals("abAB", shiftedKeys.resolvedSelectionKeys().stream()
                                         .map(Key::hintLabel)
                                         .reduce("", String::concat));

        Configuration unshifted = ConfigurationParser.parse(List.of(
                        "idle-mode.hint.type=ui",
                        "idle-mode.hint.selection-keys=a b",
                        "idle-mode.hint.shifted-selection-keys=none"),
                KeyboardLayout.keyboardLayout("00000409", null));
        assertEquals(List.of(), unshifted.modeMap().get("idle-mode").hintMesh()
                                         .keysByFilter().get(ANY_VIEWPORT_FILTER)
                                         .shiftedSelectionKeys());
    }

    @Test
    void customConfigurationsUseTheFull96SymbolGrid()
            throws Exception {
        Configuration mac = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration/user-custom-macos.properties"))),
                KeyboardLayout.keyboardLayout("00000409", null));
        ViewportFilter retinaViewport = new ViewportFilter.FixedViewportFilter(
                new Viewport(2048, 1152, 2));
        Mode hintMode = mac.modeMap().get("hint1-mode");
        HintMeshKeys keys = hintMode.hintMesh().keysByFilter().get(retinaViewport);
        HintGridLayout layout = ((HintMeshType.HintGrid) hintMode.hintMesh().type())
                .layout(retinaViewport);

        assertEquals(49, keys.selectionKeys().size());
        assertEquals(47, keys.shiftedSelectionKeys().size());
        assertEquals(96, keys.resolvedSelectionKeys().size());
        assertEquals(12, layout.layoutRowCount());
        assertEquals(8, layout.layoutColumnCount());
        HintCellSizing.FixedCellSize cellSize =
                (HintCellSizing.FixedCellSize) layout.cellSizing();
        assertEquals(8, cellSize.cellWidth());
        assertEquals(8, cellSize.cellHeight());
        assertEquals(128, (int) (2048 / (cellSize.cellWidth() * 2)));
        assertEquals(72, (int) (1152 / (cellSize.cellHeight() * 2)));

        Configuration windows = ConfigurationParser.parse(
                PropertiesReader.readPropertiesFile(Files.newBufferedReader(
                        Path.of("configuration/user-custom.properties"))),
                KeyboardLayout.keyboardLayout("00000409", null));
        HintMeshConfiguration windowsHint =
                windows.modeMap().get("hint1-mode").hintMesh();
        ViewportFilter windowsViewport = new ViewportFilter.FixedViewportFilter(
                new Viewport(2560, 1600, 1.5));
        HintMeshKeys windowsKeys = windowsHint.keysByFilter()
                                              .get(windowsViewport);
        HintGridLayout windowsLayout =
                ((HintMeshType.HintGrid) windowsHint.type())
                        .layout(windowsViewport);
        assertEquals(49, windowsKeys.selectionKeys().size());
        assertEquals(47, windowsKeys.shiftedSelectionKeys().size());
        assertEquals(96, windowsKeys.resolvedSelectionKeys().size());
        assertEquals(12, windowsLayout.layoutRowCount());
        assertEquals(8, windowsLayout.layoutColumnCount());
        HintCellSizing.FixedCellSize windowsCellSize =
                (HintCellSizing.FixedCellSize) windowsLayout.cellSizing();
        int windowsColumnCount = (int) (2560 /
                (windowsCellSize.cellWidth() * 1.5));
        int windowsRowCount = (int) (1600 /
                (windowsCellSize.cellHeight() * 1.5));
        assertEquals(128, windowsColumnCount);
        assertEquals(72, windowsRowCount);
        assertEquals(96 * 96, windowsColumnCount * windowsRowCount);
        assertTrue(windowsCellSize.cellHeight() >= windowsCellSize.cellWidth());
        assertEquals(List.of(), windowsHint.keysByFilter()
                                                .get(ANY_VIEWPORT_FILTER)
                                                .shiftedSelectionKeys());
        HintMeshConfiguration windowsRefinementHint =
                windows.modeMap().get("hint2-mode").hintMesh();
        HintMeshKeys windowsRefinementKeys =
                windowsRefinementHint.keysByFilter().get(windowsViewport);
        HintGridLayout windowsRefinementLayout =
                ((HintMeshType.HintGrid) windowsRefinementHint.type())
                        .layout(windowsViewport);
        assertEquals(48, windowsRefinementKeys.selectionKeys().size());
        assertEquals(List.of(), windowsRefinementKeys.shiftedSelectionKeys());
        assertEquals(4, windowsRefinementLayout.layoutRowCount());
        assertEquals(11, windowsRefinementLayout.layoutColumnCount());
    }

    @Test
    void comboWatcherAttachesThePhysicalShiftStateToHintSelectionCommands() {
        Configuration configuration = ConfigurationParser.parse(List.of(
                        "key-alias.selection.us-qwerty=a b",
                        "idle-mode.hint.type=ui",
                        "idle-mode.hint.selection-keys=selection",
                        "idle-mode.hint.shifted-selection-keys=selection",
                        "idle-mode.hint.select=_{none | leftshift} +selection"),
                KeyboardLayout.keyboardLayout("00000409", null));
        List<Command.SelectHintKey> selections = new ArrayList<>();
        CommandRunner commandRunner = new CommandRunner(null, null, null, null) {
            @Override
            public boolean runningAtomicCommand() {
                return false;
            }

            @Override
            public void run(Command command, Key eventKey) {
                if (command instanceof Command.SelectHintKey selectHintKey)
                    selections.add(selectHintKey);
            }
        };
        HintManager hintManager = new HintManager(Map.of(), null, null, null,
                null, null) {
            @Override
            public boolean pollLastHintCommandSupercedesOtherCommands() {
                return false;
            }
        };
        ComboWatcher watcher = new ComboWatcher(commandRunner, hintManager,
                () -> new App("test"), () -> Instant.EPOCH,
                Set.of(), Set.of(Key.leftshift), false, configuration.modeMap(),
                configuration.initiallySetVariables(), configuration.virtualKeys(),
                configuration.initiallyPressedVirtualKeys());
        watcher.setModeListeners(List.of(new ModeListener() {
            @Override public void modeChanged(Mode newMode) {}
            @Override public void modeTimedOut() {}
        }));
        watcher.modeChanged(configuration.modeMap().get("idle-mode"));

        watcher.keyEvent(new KeyEvent.PressKeyEvent(Instant.EPOCH, Key.leftshift));
        watcher.keyEvent(new KeyEvent.PressKeyEvent(Instant.EPOCH, Key.ofName("a")));
        watcher.keyEvent(new KeyEvent.ReleaseKeyEvent(Instant.EPOCH, Key.ofName("a")));
        watcher.keyEvent(new KeyEvent.ReleaseKeyEvent(Instant.EPOCH, Key.leftshift));
        watcher.keyEvent(new KeyEvent.PressKeyEvent(Instant.EPOCH, Key.ofName("b")));

        assertEquals(2, selections.size());
        assertTrue(selections.get(0).shifted());
        assertEquals(false, selections.get(1).shifted());
    }

    private static HintMeshKeys keys(String base, String shifted) {
        return new HintMeshKeys.HintMeshKeysBuilder()
                .selectionKeys(keyList(base))
                .shiftedSelectionKeys(keyList(shifted))
                .rowKeyOffset(0)
                .build(null);
    }

    private static List<Key> keyList(String names) {
        return Arrays.stream(names.split("\\s+"))
                     .map(Key::ofName)
                     .toList();
    }
}
