package mousemaster;

import mousemaster.platform.ActiveAppFinder;
import mousemaster.platform.KeyboardController;
import mousemaster.platform.MouseController;
import mousemaster.platform.Overlay;
import mousemaster.platform.Screens;
import mousemaster.platform.UiAutomation;
import mousemaster.platform.windows.SimulatedWindowsKeyboard;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class ShortcutProfileTest {

    private static final KeyboardLayout LAYOUT = KeyboardLayout.keyboardLayout("00000409", null);
    private static Configuration profile;
    private static Configuration modifiedArrows;
    private final List<String> output = new ArrayList<>();
    private final Clock clock = () -> Instant.EPOCH;
    private final RuntimeMacroManager macros = new RuntimeMacroManager(clock);
    private KeyboardController keyboard = stub(KeyboardController.class, (proxy, method, args) -> {
        if (method.getName().equals("sendInputMoves"))
            ((List<?>) args[0]).forEach(move -> output.add(move.toString()));
        return null;
    });
    private final MouseController mouse = stub(MouseController.class, (proxy, method, args) -> {
        if (method.getName().startsWith("press") || method.getName().startsWith("release"))
            output.add(method.getName());
        return method.getReturnType() == boolean.class ? false : null;
    });
    private Set<?> keyboardHookPriorityApps;
    private final Platform platform = stub(Platform.class, (proxy, method, args) -> switch (method.getName()) {
        case "setKeyboardHookPriorityApps" -> keyboardHookPriorityApps = (Set<?>) args[0];
        case "clock" -> clock;
        case "activeAppFinder" -> (ActiveAppFinder) () -> new App("test.exe");
        case "screens" -> (Screens) () -> Set.of(new Screen(new Rectangle(0, 0, 1920, 1080), 96, 1));
        case "keyboard" -> keyboard;
        case "keyRegurgitator" -> new KeyRegurgitator(keyboard);
        case "mouse" -> mouse;
        case "overlay" -> stub(Overlay.class, (p, m, a) -> switch (m.getName()) {
            case "activeWindowRectangle" -> new Rectangle(0, 0, 1920, 1080);
            default -> m.getReturnType() == boolean.class ? false : null;
        });
        case "uiAutomation" -> stub(UiAutomation.class, (p, m, a) -> CompletableFuture.completedFuture(List.of()));
        default -> null;
    });
    private InputState input;

    private static <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    @BeforeAll
    static void loadProfile() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("configuration/user-custom.properties"))) {
            List<String> properties = PropertiesReader.readPropertiesFile(reader);
            profile = ConfigurationParser.parse(properties, LAYOUT);
            // Use the optional bindings when testing a profile that still has
            // the original single binding. Also test a fully installed profile as-is.
            if (properties.removeIf(line -> line.startsWith("_arrowremapping-mode.macro.pressarrow="))) {
                try (var variant = Files.newBufferedReader(Path.of("configuration/variants/modified-arrows.properties"))) {
                    properties.addAll(PropertiesReader.readPropertiesFile(variant));
                }
                modifiedArrows = ConfigurationParser.parse(properties, LAYOUT);
            }
            else
                modifiedArrows = profile;
        }
    }

    @BeforeEach
    void activate() {
        input = new InputState(platform, macros, null, profile, LAYOUT);
        input.activate(null);
        pass("+leftalt");
        eat("+e", "-e");
        pass("-leftalt");
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void onlyUuRemoteGetsKeyboardPriorityInTheWindowsProfile() {
        assertEquals(Set.of(new App("GameViewer.exe")), keyboardHookPriorityApps);
    }

    private void pass(String... events) {
        for (String event : events)
            check(event, false);
    }

    private void eat(String... events) {
        for (String event : events)
            check(event, true);
    }

    private void check(String event, boolean eaten) {
        Key key = Key.ofName(event.substring(1));
        KeyEvent keyEvent = event.startsWith("+") ? new KeyEvent.PressKeyEvent(clock.now(), key)
                : new KeyEvent.ReleaseKeyEvent(clock.now(), key);
        var result = input.keyboardManager.keyEvent(keyEvent);
        assertEquals(eaten, result.mustBeEaten(), event);
        assertEquals(List.of(), result.regurgitates(), event);
    }

    private SimulatedWindowsKeyboard windows(boolean activate) {
        return windows(activate, profile);
    }

    private SimulatedWindowsKeyboard windows(boolean activate, Configuration config) {
        var windows = new SimulatedWindowsKeyboard(LAYOUT);
        keyboard = windows;
        input = new InputState(platform, macros, null, config, LAYOUT);
        input.activate(null);
        if (activate) {
            windows.type(input.keyboardManager, "+leftalt", "+e", "-e", "-leftalt");
            assertEquals("normal-mode", input.modeController.currentModeName());
            assertTrue(windows.visible.isEmpty(), windows.visible::toString);
        }
        return windows;
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void altWasdOnlySendsArrowsWhileActivated(String alt) {
        var keyboard = windows(false);
        String[] keys = {"+" + alt, "+w", "-w", "+a", "-a", "+s", "-s", "+d", "-d", "-" + alt};
        keyboard.type(input.keyboardManager, keys);
        assertEquals(List.of(keys), keyboard.visible);
        assertEquals("idle-mode", input.modeController.currentModeName());

        keyboard.visible.clear();
        keyboard.type(input.keyboardManager, "+" + alt, "+e", "-e", "-" + alt);
        keyboard.type(input.keyboardManager, "+" + alt);
        for (String key : List.of("w", "a", "s", "d")) {
            keyboard.type(input.keyboardManager, "+" + key);
            assertFalse(input.mouseManager.moving());
            keyboard.type(input.keyboardManager, "-" + key);
        }
        keyboard.type(input.keyboardManager, "-" + alt);
        assertEquals(List.of("+uparrow", "-uparrow", "+leftarrow", "-leftarrow",
                "+downarrow", "-downarrow", "+rightarrow", "-rightarrow"), keyboard.visible);
        assertEquals("normal-mode", input.modeController.currentModeName());

        keyboard.visible.clear();
        keyboard.type(input.keyboardManager, "+i", "-i");
        keyboard.type(input.keyboardManager, keys);
        assertEquals(List.of(keys), keyboard.visible);
        assertEquals("idle-mode", input.modeController.currentModeName());
        assertTrue(input.canReload());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void leavingNormalModeReleasesHeldArrows(String alt) {
        for (Configuration config : List.of(profile, modifiedArrows)) {
            var keyboard = windows(true, config);
            keyboard.type(input.keyboardManager, "+" + alt, "+w", "+e", "-e", "-w", "-" + alt);
            keyboard.update(0.6);
            assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
            assertEquals("idle-mode", input.modeController.currentModeName());
            assertTrue(input.canReload());

            keyboard = windows(true, config);
            keyboard.type(input.keyboardManager, "+" + alt, "+a", "+tab", "-tab", "-" + alt, "-a");
            keyboard.update(0.6);
            assertEquals(List.of("+leftarrow", "-leftarrow", "+" + alt, "+tab", "-tab", "-" + alt),
                    keyboard.visible);
            assertTrue(input.canReload());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftctrl", "rightshift", "leftwin", "p", "v", ";", "/", "capslock"})
    void extraKeysCannotStrandArrowsAcrossAltTabOrAltRelease(String extra) {
        for (Configuration config : List.of(profile, modifiedArrows)) {
            for (boolean tab : List.of(false, true)) {
                var keyboard = windows(true, config);
                keyboard.type(input.keyboardManager, "+leftalt", "+w", "+a", "+" + extra);
                if (tab)
                    keyboard.type(input.keyboardManager, "+tab", "-tab");
                keyboard.type(input.keyboardManager, "-leftalt", "-w", "-a", "-" + extra);
                keyboard.update(0.6);
                for (String arrow : List.of("uparrow", "leftarrow")) {
                    assertEquals(List.of("+" + arrow, "-" + arrow),
                            keyboard.visible.stream().filter(key -> key.endsWith(arrow)).toList(),
                            keyboard.visible::toString);
                }
                assertFalse(input.mouseManager.moving());
                assertTrue(input.canReload());
            }
        }
    }

    @Test
    void clickThenDisableReleasesTheButtonAndAnyNewlyHeldArrow() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+b", "+rightalt", "+w", "-b");
        assertEquals("idle-mode", input.modeController.currentModeName());
        keyboard.update(0.6);
        keyboard.type(input.keyboardManager, "-w", "-rightalt");
        assertEquals(List.of("pressLeft", "releaseLeft"), output);
        assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void exitingAnArrowDoesNotReleaseAnUnrelatedPhysicalArrow() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+w", "+leftarrow", "-leftalt", "-w");
        assertEquals(List.of("+uparrow", "+leftalt", "+leftarrow", "-uparrow", "-leftalt"),
                keyboard.visible);
        keyboard.type(input.keyboardManager, "-leftarrow");
        assertEquals("-leftarrow", keyboard.visible.getLast());
        assertTrue(input.canReload());
    }

    @ParameterizedTest
    @ValueSource(strings = {"f", "c", "f10", "'", "tab"})
    void temporaryModesDoNotTrapAMouseButtonMovementOrScroll(String modeKey) {
        for (String key : List.of("m", ",", ".", "b", "w", "j")) {
            output.clear();
            var keyboard = windows(true);
            keyboard.type(input.keyboardManager, "+" + key);
            if (modeKey.equals("tab"))
                keyboard.type(input.keyboardManager, "+leftalt");
            keyboard.type(input.keyboardManager, "+" + modeKey, "-" + key, "-" + modeKey);
            if (modeKey.equals("tab"))
                keyboard.type(input.keyboardManager, "-leftalt");
            assertFalse(input.mouseManager.moving(), key);
            assertFalse(input.mouseManager.wheeling(), key);
            assertTrue(input.canReload(), key);
            String button = switch (key) {
                case "m", "b" -> "Left";
                case "," -> "Middle";
                case "." -> "Right";
                default -> null;
            };
            if (button != null)
                assertEquals(List.of("press" + button, "release" + button), output, key);
            else
                assertTrue(output.isEmpty(), output::toString);
        }
    }

    @Test
    void deliberateDragToggleSurvivesHintsButEndsOnExit() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+n", "-n", "+f", "-f", "+esc", "-esc");
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertTrue(input.mouseManager.leftPressing());
        keyboard.type(input.keyboardManager, "+i", "-i");
        assertEquals("idle-mode", input.modeController.currentModeName());
        assertEquals(List.of("pressLeft", "releaseLeft"), output);
        assertTrue(input.canReload());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void modifiedWasdPassesThroughInIdleAndPreservesModifiersOnArrowsInNormalMode(String alt) {
        List<String> modifiers = List.of("rightshift", "leftctrl", "rightwin");
        for (boolean normal : List.of(false, true)) {
            for (boolean includeAlt : List.of(false, true)) {
                for (int mask = 0; mask < 8; mask++) {
                    var keyboard = windows(normal, modifiedArrows);
                    List<String> chord = new ArrayList<>();
                    List<String> expected = new ArrayList<>();
                    for (int i = 0; i < modifiers.size(); i++) {
                        if ((mask & (1 << i)) != 0) {
                            chord.add(modifiers.get(i));
                            expected.add("+" + modifiers.get(i));
                        }
                    }
                    // Exercise both orders, including both Alt keys in either order.
                    chord.add(alt.equals("leftalt") ? 0 : chord.size(), alt);
                    if (includeAlt)
                        chord.add(alt.equals("leftalt") ? "rightalt" : "leftalt");
                    if (normal && includeAlt)
                        expected.add("+leftalt");
                    if (!normal) {
                        expected.add("+" + alt);
                        if (includeAlt)
                            expected.add("+" + chord.getLast());
                    }
                    for (String key : chord)
                        keyboard.type(input.keyboardManager, "+" + key);
                    String[] letters = {"+w", "-w", "+a", "-a", "+s", "-s", "+d", "-d"};
                    keyboard.type(input.keyboardManager, letters);
                    expected.addAll(normal ? List.of("+uparrow", "-uparrow", "+leftarrow", "-leftarrow",
                            "+downarrow", "-downarrow", "+rightarrow", "-rightarrow") : List.of(letters));
                    for (String key : chord.reversed()) {
                        keyboard.type(input.keyboardManager, "-" + key);
                        if (expected.contains("+" + key))
                            expected.add("-" + key);
                    }
                    assertEquals(expected, keyboard.visible, chord.toString());
                    assertEquals(normal ? "normal-mode" : "idle-mode", input.modeController.currentModeName());
                    assertFalse(input.mouseManager.moving());
                    assertTrue(input.canReload());
                }
            }
        }
    }

    @Test
    void bothRemoteAltKeysCanModifyArrows() {
        var keyboard = windows(true, modifiedArrows);
        keyboard.injected(input.keyboardManager, "+rightalt", "+leftalt", "+a", "-a", "-leftalt", "-rightalt");
        assertEquals(List.of("+leftalt", "+leftarrow", "-leftarrow", "-leftalt"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void canChangeModifiersDuringArrowsAndThenUseANativeShortcut() {
        var keyboard = windows(true, modifiedArrows);
        keyboard.type(input.keyboardManager, "+leftalt", "+a", "+leftshift");
        keyboard.update(0.55);
        keyboard.type(input.keyboardManager, "-a", "-leftshift", "+rightalt", "+d", "-d",
                "-rightalt", "+s", "-s", "+f", "-f", "-leftalt");
        assertEquals(List.of("+leftarrow", "+leftshift", "+leftarrow", "-leftarrow", "-leftshift",
                "+leftalt", "+rightarrow", "-rightarrow", "-leftalt", "+downarrow", "-downarrow",
                "+leftalt", "+f", "-f", "-leftalt"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void nativeKeyStopsRepeatingAnArrow() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+a", "+rightshift", "-rightshift", "+f", "-f");
        keyboard.update(0.6);
        keyboard.type(input.keyboardManager, "-a", "-leftalt");
        keyboard.update(0.6);
        assertEquals(List.of("+leftarrow", "+rightshift", "-rightshift", "+leftalt", "+f", "-f",
                "-leftarrow", "-leftalt"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void fastModifiedArrowsReleaseCleanlyWithAltUpFirst() {
        var keyboard = windows(true, modifiedArrows);
        keyboard.overlap(input.keyboardManager, "+leftctrl", "+leftalt", "+rightalt", "+d",
                "-rightalt", "-leftalt", "-d", "-leftctrl");
        keyboard.update(0.6);
        assertEquals(List.of("+leftctrl", "+leftalt", "+rightarrow", "-rightarrow", "-leftalt", "-leftctrl"),
                keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void addingWinToAHeldArrowStopsRepeatingBeforeTheWindowCanMove() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+a", "+leftwin");
        keyboard.update(0.6);
        keyboard.type(input.keyboardManager, "-leftwin", "-a", "-leftalt");
        assertEquals(List.of("+leftarrow", "+leftwin", "-leftwin", "-leftarrow"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void addingCtrlToARepeatingLetterDoesNotTurnItIntoAShortcut() {
        var keyboard = windows(false);
        var w = Key.ofName("w");
        keyboard.sendInputMoves(List.of(new ResolvedKeyMacroMove(w, true, MacroMoveDestination.OS)), true);
        keyboard.type(input.keyboardManager, "+leftctrl");
        keyboard.update(0.6);
        keyboard.sendInputMoves(List.of(new ResolvedKeyMacroMove(w, false, MacroMoveDestination.OS)), false);
        keyboard.type(input.keyboardManager, "-leftctrl");
        assertEquals(List.of("+w", "+leftctrl", "-w", "-leftctrl"), keyboard.visible);
    }

    @Test
    void rejectedAltShortcutCannotBecomeCtrlWOrAnUnmodifiedDelete() {
        for (int accepted : List.of(0, 1)) {
            var keyboard = windows(false);
            keyboard.type(input.keyboardManager, "+leftctrl", "+leftalt");
            keyboard.limitNextSend(accepted);
            keyboard.type(input.keyboardManager, "+w", "+w", "-leftalt", "+w", "-w", "-leftctrl");
            assertEquals(accepted == 0 ? List.of("+leftctrl", "-leftctrl") :
                    List.of("+leftctrl", "+leftalt", "-leftalt", "-leftctrl"), keyboard.visible);
            keyboard.visible.clear();
            keyboard.type(input.keyboardManager, "+rightalt");
            keyboard.limitNextSend(0);
            keyboard.type(input.keyboardManager, "+del", "-del", "-rightalt", "+w", "-w");
            assertEquals(List.of("+w", "-w"), keyboard.visible);
            assertTrue(input.canReload());
        }
    }

    @Test
    void failedNestedModifierCannotLeaveAnUnmodifiedActionOrTrapAnExistingDrag() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+m");
        keyboard.limitNextSend(0);
        keyboard.overlap(input.keyboardManager, "+leftalt", "+leftctrl", "+w", "-m");
        keyboard.mouse(0x0204, 0);
        keyboard.type(input.keyboardManager, "-leftctrl", "-leftalt", "+w", "-w");
        keyboard.mouse(0x0205, 0);
        assertTrue(keyboard.visible.isEmpty(), keyboard.visible::toString);
        assertEquals(List.of("pressLeft", "releaseLeft"), output);
        assertTrue(input.canReload());
        keyboard.type(input.keyboardManager, "+leftalt", "+w", "-w", "-leftalt");
        assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
    }

    @Test
    void rejectedAltClickDoesNotSendAPhysicalClickOrItsRelease() {
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+leftalt");
        keyboard.limitNextSend(0);
        keyboard.mouse(0x0201, 0);
        keyboard.type(input.keyboardManager, "-leftalt");
        keyboard.mouse(0x0202, 0);
        assertTrue(keyboard.visible.isEmpty());
        keyboard.mouse(0x0201, 0);
        keyboard.mouse(0x0202, 0);
        assertEquals(List.of("physical mouse", "physical mouse"), keyboard.visible);
    }

    @Test
    void rejectedAltLiftLeavesTheRealAltReleaseIntactAndNeverRepeatsAnArrow() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+f", "-f");
        keyboard.limitNextSend(0);
        keyboard.type(input.keyboardManager, "+a");
        for (int i = 0; i < 8; i++)
            keyboard.update(0.6);
        keyboard.type(input.keyboardManager, "-a", "-leftalt");
        assertEquals(List.of("+leftalt", "+f", "-f", "-leftalt"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void rejectedRepeatOrReleaseCannotLeaveAnArrowHeld() {
        for (boolean rejectRepeat : List.of(false, true)) {
            var keyboard = windows(true);
            keyboard.type(input.keyboardManager, "+leftalt", "+w");
            keyboard.limitNextSend(0);
            if (rejectRepeat)
                keyboard.update(0.6);
            keyboard.type(input.keyboardManager, "-w", "-leftalt");
            keyboard.update(0.6);
            assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
            assertTrue(input.canReload());
        }
    }

    @Test
    void rejectedNavigationModifierDoesNotSendTheRestOfTheMacro() {
        var keyboard = windows(true);
        keyboard.limitNextSend(0);
        keyboard.type(input.keyboardManager, "+t", "-t");
        keyboard.update(0.6);
        assertTrue(keyboard.visible.isEmpty(), keyboard.visible::toString);
        keyboard.type(input.keyboardManager, "+y", "-y");
        assertEquals(List.of("+leftalt", "+rightarrow", "-rightarrow", "-leftalt"), keyboard.visible);
    }

    @Test
    void anExplicitlyBoundPhysicalArrowStillReleasesItsOwnMacroOutput() {
        Configuration config = ConfigurationParser.parse(
                List.of("idle-mode.macro.tap=+uparrow -> +uparrow -uparrow"), LAYOUT);
        var keyboard = windows(false, config);
        keyboard.type(input.keyboardManager, "+uparrow", "-uparrow");
        keyboard.update(0.6);
        assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void aPhysicalArrowOverlappingTheSameRemapOwnsItsRelease() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+w", "+uparrow", "-leftalt", "-w");
        keyboard.update(0.6);
        assertEquals(List.of("+uparrow"), keyboard.visible);
        keyboard.type(input.keyboardManager, "-uparrow");
        assertEquals(List.of("+uparrow", "-uparrow"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void replacementDuringANativeShortcutDoesNotDisableTheNextBinding() {
        for (Configuration config : List.of(profile, modifiedArrows)) {
            var keyboard = windows(true, config);
            keyboard.type(input.keyboardManager, "+rightalt", "+b");
            keyboard.injected(input.keyboardManager, "+leftalt");
            keyboard.type(input.keyboardManager, "-b", "+w", "-w", "-rightalt");
            keyboard.injected(input.keyboardManager, "-leftalt");
            assertEquals(List.of("+rightalt", "+b", "-b", "-rightalt",
                    "+uparrow", "-uparrow"), keyboard.visible);
            assertTrue(output.isEmpty(), output::toString);
            assertTrue(input.canReload());
        }
    }

    @Test
    void delayedAltReplacementAfterAnArrowDoesNotActivateTheMenu() {
        var keyboard = windows(true, modifiedArrows);
        keyboard.type(input.keyboardManager, "+rightalt", "+a");
        keyboard.injected(input.keyboardManager, "+leftalt");
        keyboard.type(input.keyboardManager, "-a", "-rightalt");
        keyboard.injected(input.keyboardManager, "-leftalt");
        assertEquals(List.of("+leftarrow", "-leftarrow"), keyboard.visible);
    }

    @Test
    void standaloneModifierChordStillSendsAlt() {
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+leftalt", "+leftshift", "-leftshift", "-leftalt");
        assertEquals(List.of("+leftshift", "+leftalt", "-leftshift", "-leftalt"), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void altIjklPassesThroughInIdleAndNormalModes(String alt) {
        for (boolean activate : List.of(false, true)) {
            var keyboard = windows(activate);
            for (String key : List.of("i", "j", "k", "l")) {
                String[] events = {"+" + alt, "+" + key, "-" + key, "-" + alt};
                keyboard.type(input.keyboardManager, events);
                assertEquals(List.of(events), keyboard.visible);
                keyboard.visible.clear();
            }
            assertEquals(activate ? "normal-mode" : "idle-mode", input.modeController.currentModeName());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"w", "a", "s", "d"})
    void plainWasdStillMovesTheMouseInNormalMode(String key) {
        eat("+" + key);
        assertTrue(input.mouseManager.moving());
        eat("-" + key);
        assertFalse(input.mouseManager.moving());
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void windowsDefersOnlyModifiersUsedByTheCurrentProfile() {
        var keyboard = new SimulatedWindowsKeyboard(LAYOUT);
        this.keyboard = keyboard;
        Configuration custom = ConfigurationParser.parse(
                List.of("idle-mode.noop.shortcut=_{leftalt} +z"), LAYOUT);
        input = new InputState(platform, macros, null, custom, LAYOUT);
        input.activate(null);
        keyboard.type(input.keyboardManager, "+leftalt", "+z", "-z", "-leftalt", "+rightalt");
        assertEquals(List.of("+rightalt"), keyboard.visible);
        keyboard.type(input.keyboardManager, "-rightalt", "+leftalt", "+w", "-w", "-leftalt");
        assertEquals(List.of("+rightalt", "-rightalt", "+leftalt", "+w", "-w", "-leftalt"), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void fastAltShortcutsReachAppsInOrderEvenWhenTheHookIsBusy(String alt) {
        var keyboard = windows(false);
        for (String key : List.of("b", "f", "j", "x", "leftarrow")) {
            for (boolean altUpFirst : List.of(false, true)) {
                String up = "-" + (altUpFirst ? alt : key);
                String last = "-" + (altUpFirst ? key : alt);
                keyboard.overlap(input.keyboardManager, "+" + alt, "+" + key, up, last);
                assertEquals(List.of("+" + alt, "+" + key, up, last), keyboard.visible);
                assertTrue(input.canReload());
                keyboard.visible.clear();
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void nestedAltBindingsStillConsumeTheLetterAndKeepAltHidden(String alt) {
        var keyboard = windows(false);
        keyboard.overlap(input.keyboardManager, "+" + alt, "+e", "-e", "-" + alt);
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertTrue(keyboard.visible.isEmpty(), keyboard.visible::toString);
        keyboard.overlap(input.keyboardManager, "+" + alt, "+a", "-a", "+b", "-b", "-" + alt);
        assertEquals(List.of("+leftarrow", "-leftarrow", "+" + alt, "+b", "-b", "-" + alt), keyboard.visible);
        assertTrue(input.canReload());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void busyHookCannotReorderNativeShortcutsAroundAnArrow(String alt) {
        var keyboard = windows(true, modifiedArrows);
        keyboard.overlap(input.keyboardManager, "+" + alt, "+b", "-b", "+leftctrl", "+a", "-a",
                "-leftctrl", "+f", "-f", "-" + alt);
        keyboard.update(0.6);
        assertEquals(List.of("+" + alt, "+b", "-b", "+leftctrl", "-" + alt, "+leftarrow",
                "-leftarrow", "-leftctrl", "+" + alt, "+f", "-f", "-" + alt), keyboard.visible);
        assertTrue(input.canReload());
    }

    @Test
    void overlappingPhysicalPressesStayInOrderAndOnlyRepeatWhatWasForwarded() {
        var keyboard = windows(false);
        keyboard.overlap(input.keyboardManager, "+leftctrl", "+x", "+x", "-x", "-leftctrl");
        assertEquals(List.of("+leftctrl", "+x", "+x", "-x", "-leftctrl"), keyboard.visible);
        assertTrue(input.canReload());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void altTabStaysDownThroughRepeatedTabsUntilPhysicalRelease(String alt) {
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+" + alt, "+tab", "-tab");
        keyboard.update(3);
        keyboard.type(input.keyboardManager, "+tab", "-tab");
        assertEquals(List.of("+" + alt, "+tab", "-tab", "+tab", "-tab"), keyboard.visible);
        keyboard.type(input.keyboardManager, "-" + alt);
        assertEquals(List.of("+" + alt, "+tab", "-tab", "+tab", "-tab", "-" + alt), keyboard.visible);
    }

    @Test
    void overlappingPhysicalAndRemappedAltStayHiddenForBindings() {
        var keyboard = windows(false, modifiedArrows);
        keyboard.type(input.keyboardManager, "+rightalt");
        keyboard.injected(input.keyboardManager, "+leftalt");
        keyboard.type(input.keyboardManager, "+e", "-e", "+a", "-a", "-rightalt");
        keyboard.injected(input.keyboardManager, "-leftalt");
        assertEquals(List.of("+leftarrow", "-leftarrow"), keyboard.visible);
        assertEquals("normal-mode", input.modeController.currentModeName());
    }

    @Test
    void physicalAltAndItsInjectedReplacementBehaveLikeOneHoldAcrossShortcuts() {
        for (boolean replacementFirst : List.of(false, true)) {
            var keyboard = windows(true, modifiedArrows);
            if (replacementFirst)
                keyboard.injected(input.keyboardManager, "+leftalt");
            keyboard.type(input.keyboardManager, "+rightalt");
            if (!replacementFirst)
                keyboard.injected(input.keyboardManager, "+leftalt");
            keyboard.type(input.keyboardManager, "+b", "-b", "+a", "-a", "+f", "-f");
            if (replacementFirst)
                keyboard.injected(input.keyboardManager, "-leftalt");
            keyboard.type(input.keyboardManager, "-rightalt");
            if (!replacementFirst)
                keyboard.injected(input.keyboardManager, "-leftalt");
            assertEquals(List.of("+leftalt", "+b", "-b", "-leftalt", "+leftarrow", "-leftarrow",
                    "+leftalt", "+f", "-f", "-leftalt"), keyboard.visible);
            assertTrue(input.canReload());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void windowsGetsAltOnlyOnceWhenSwitchingFromRemapToShortcut(String alt) {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+" + alt, "+a", "-a", "+j", "-j",
                "+tab", "-tab", "+tab", "-tab", "-" + alt);
        assertEquals(List.of("+leftarrow", "-leftarrow", "+" + alt, "+j", "-j",
                "+tab", "-tab", "+tab", "-tab", "-" + alt), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void alternatingNativeShortcutsAndRemapsKeepsThePhysicalHold(String alt) {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+" + alt, "+j", "-j", "+a", "-a", "+d", "-d",
                "+j", "-j", "+w", "-w", "-" + alt);
        assertEquals(List.of("+" + alt, "+j", "-j", "-" + alt,
                "+leftarrow", "-leftarrow", "+rightarrow", "-rightarrow",
                "+" + alt, "+j", "-j", "-" + alt, "+uparrow", "-uparrow"), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftshift", "leftctrl", "rightwin"})
    void extraModifierShortcutsAreNativeInEitherOrder(String modifier) {
        var keyboard = windows(true);
        for (String first : List.of("leftalt", modifier)) {
            String second = first.equals(modifier) ? "leftalt" : modifier;
            keyboard.type(input.keyboardManager, "+" + first, "+" + second, "+j", "-j", "-" + second, "-" + first);
            assertEquals(List.of("+" + modifier, "+leftalt", "+j", "-j", "-" + second, "-" + first),
                    keyboard.visible);
            keyboard.visible.clear();
        }
    }

    @Test
    void firstKeyInIdleAfterIIsStillVisibleAfterRemapping() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+w", "-w", "-leftalt",
                "+i", "+j", "-i", "-j");
        assertEquals("idle-mode", input.modeController.currentModeName());
        assertEquals(List.of("+uparrow", "-uparrow", "+j", "-j"), keyboard.visible);
    }

    @Test
    void changingFromAnExistingCtrlAltChordToArrowsDoesNotRestoreAlt() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftctrl", "+rightalt", "+e", "-e", "-leftctrl",
                "+a", "-a", "-rightalt");
        assertEquals(List.of("+leftctrl", "+rightalt", "+e", "-e", "-leftctrl",
                "-rightalt", "+leftarrow", "-leftarrow"), keyboard.visible);
    }

    @Test
    void heldAltWithTwoArrowKeysAndRepeatsNeverEscapes() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+a", "+a", "+s", "-a", "-s", "-leftalt");
        assertEquals(List.of("+leftarrow", "+downarrow", "-leftarrow", "-downarrow"), keyboard.visible);
    }

    @Test
    void actualAltNavigationMacrosStillEmitTheirOwnModifiedArrows() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+t", "-t", "+y", "-y");
        assertEquals(List.of("+leftalt", "+leftarrow", "-leftarrow", "-leftalt",
                "+leftalt", "+rightarrow", "-rightarrow", "-leftalt"), keyboard.visible);
    }

    @Test
    void windowsGetsOnlyOneReleaseOnAltFirstAndARepeatingArrow() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+rightalt", "+w");
        keyboard.update(0.55);
        keyboard.type(input.keyboardManager, "-rightalt", "-w");
        keyboard.update(0.55);
        assertEquals(List.of("+uparrow", "+uparrow", "-uparrow"), keyboard.visible);
    }

    @Test
    void windowsGetsAltTapsAndAltFButNoActivationAlt() {
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+leftalt", "-leftalt", "+rightalt", "+e",
                "-rightalt", "-e", "+leftalt", "+f", "-f", "-leftalt");
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertEquals(List.of("+leftalt", "-leftalt", "+leftalt", "+f", "-f", "-leftalt"), keyboard.visible);
    }

    @Test
    void windowsGetsAltBeforeMouseInputAndKeepsShiftClicksPhysical() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+a", "-a");
        keyboard.mouse(0x0201, 0);
        keyboard.type(input.keyboardManager, "-leftalt", "+rightalt");
        keyboard.mouse(0x020a, -120 << 16);
        keyboard.type(input.keyboardManager, "-rightalt", "+leftshift");
        keyboard.mouse(0x0201, 0);
        keyboard.type(input.keyboardManager, "-leftshift");
        assertEquals(List.of("+leftarrow", "-leftarrow", "+leftalt", "mouse 2 0", "-leftalt",
                "+rightalt", "mouse 2048 -120", "-rightalt", "+leftshift", "physical mouse",
                "-leftshift"), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "leftshift tab", "rightshift w", "leftshift f", "leftshift enter", "rightshift f10",
            "leftctrl c", "rightctrl v", "rightctrl q", "leftctrl f", "leftctrl b",
            "leftalt j", "rightalt p", "leftalt h", "rightalt f4", "leftalt m", "leftalt f", "rightalt f",
            "leftctrl leftshift t", "rightshift rightctrl esc", "leftctrl leftalt e",
            "leftshift rightalt f", "leftwin rightshift s", "rightalt leftctrl j",
            "leftctrl leftshift 2", "leftalt leftshift j", "rightctrl rightshift g"
    })
    void shortcutAndRepeatStayNativeEvenIfModifiersComeUpFirst(String chord) {
        List<String> keys = List.of(chord.split(" "));
        for (String key : keys)
            pass("+" + key);
        pass("+" + keys.getLast());
        for (String key : keys.subList(0, keys.size() - 1))
            pass("-" + key);
        pass("+" + keys.getLast(), "-" + keys.getLast());
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertFalse(input.mouseManager.moving());
        assertFalse(input.mouseManager.wheeling());
        assertFalse(macros.recording());
        assertTrue(output.isEmpty(), output::toString);
        for (String key : keys)
            pass("+" + key);
        for (String key : keys.reversed())
            pass("-" + key);
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertTrue(output.isEmpty(), output::toString);
        eat("+w");
        assertTrue(input.mouseManager.moving());
        eat("-w");
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftshift", "rightshift", "leftctrl", "rightctrl", "leftalt", "rightalt"})
    void physicalClickHasItsModifierBeforeTheMouseHookRuns(String modifier) {
        pass("+" + modifier);
        assertTrue(input.keyboardManager.isPressedKeyNotEaten(Key.ofName(modifier)));
        input.keyboardManager.regurgitatePressedKeys();
        pass("-" + modifier);
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void modifiedMClicksAndDragReleasesEvenWithAnExtraModifier() {
        pass("+rightshift");
        eat("+m", "+m", "-m");
        pass("+leftctrl");
        eat("+m");
        pass("-rightshift", "-leftctrl", "+leftalt");
        eat("-m");
        pass("-leftalt");
        assertEquals(List.of("pressLeft", "releaseLeft", "pressLeft", "releaseLeft"), output);
    }

    @Test
    void explicitShortcutsStillTakePriority() {
        pass("+rightshift");
        eat("+g", "-g");
        pass("-rightshift");
        assertEquals(List.of("-rightshift", "+leftctrl", "+end", "-end", "-leftctrl", "+rightshift"), output);
        output.clear();
        pass("+leftalt");
        eat("+a", "-a");
        pass("-leftalt");
        assertEquals(List.of("-leftalt", "+leftarrow", "-leftarrow", "+leftalt"), output);
        pass("+rightalt", "+f", "-f", "-rightalt");
        assertEquals("normal-mode", input.modeController.currentModeName());
        eat("+f", "-f");
        assertEquals("hint1-mode", input.modeController.currentModeName());
    }

    @Test
    void arrowRemapRestoresAltForTheNextShortcut() {
        pass("+leftalt");
        eat("+a");
        pass("+leftctrl");
        eat("-a");
        assertEquals(List.of("-leftalt", "+leftarrow", "-leftarrow", "+leftalt"), output);
        output.clear();
        pass("-leftctrl", "+j", "-j", "-leftalt");
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void releasingAltBeforeArrowEndsTheRemap() {
        pass("+leftalt");
        eat("+w");
        pass("+rightshift", "-leftalt");
        eat("-w");
        pass("+w", "-w", "-rightshift");
        assertEquals(List.of("-leftalt", "+uparrow", "-uparrow"), output);
        assertEquals("normal-mode", input.modeController.currentModeName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void altTabPassesAndRecoversTheOriginalMode(String alt) {
        pass("+" + alt, "+tab", "-tab", "+tab", "-tab");
        assertTrue(input.keyboardManager.isPressedKeyNotEaten(Key.ofName(alt)));
        assertEquals("begin-alt-tab-mode", input.modeController.currentModeName());
        pass("-" + alt);
        for (int i = 0; i < 3; i++)
            input.keyboardManager.update(0.01);
        assertEquals("normal-mode", input.modeController.currentModeName());
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void iExitPassesTheVeryNextKeyEvenWhenTheReleasesOverlap() {
        eat("+w", "-w", "+i");
        assertEquals("idle-mode", input.modeController.currentModeName());
        assertTrue(input.keyboardManager.isPressedKeyEaten(Key.ofName("i")));
        assertFalse(input.keyboardManager.isPressedKeyEaten(Key.ofName("w")));
        pass("+w");
        eat("-i");
        assertFalse(input.keyboardManager.isPressedKeyEaten(Key.ofName("i")));
        pass("-w", "+i", "-i", "+j", "-j");
        assertFalse(input.mouseManager.moving());
        assertTrue(output.isEmpty(), output::toString);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void togglingWithAltELeavesTheFirstIdleKeyAlone(String alt) {
        pass("+" + alt);
        eat("+e", "+e");
        pass("-" + alt);
        eat("-e");
        assertEquals("idle-mode", input.modeController.currentModeName());
        pass("+i", "-i", "+e", "-e");
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void altRemapperCanReportBothTheOriginalAndReplacementKey() {
        // If Mousemaster is first in the hook chain, it sees both the
        // physical RAlt and the LAlt that the VS Code remap sends in its place.
        pass("+rightalt", "+leftalt");
        eat("+e", "-e");
        pass("-rightalt", "-leftalt");
        assertEquals("idle-mode", input.modeController.currentModeName());
        pass("+w", "-w");
        pass("+rightalt", "+leftalt");
        eat("+e", "-e");
        pass("-rightalt", "-leftalt");
        assertEquals("normal-mode", input.modeController.currentModeName());
        eat("+w", "-w");
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void toggledLeftButtonDelaysReloadUntilReleased() {
        eat("+n", "-n");
        assertFalse(input.canReload());
        eat("+n", "-n");
        assertTrue(input.canReload());
        assertEquals(List.of("pressLeft", "releaseLeft"), output);
    }

    @Test
    void replayLastWaitsForThePhysicalShiftRelease() {
        macros.startRecording("x", null);
        macros.physicalKeyEvent(new KeyEvent.PressKeyEvent(clock.now(), Key.ofName("a")));
        macros.physicalKeyEvent(new KeyEvent.ReleaseKeyEvent(clock.now(), Key.ofName("a")));
        macros.stopRecording();
        macros.replay("x");
        macros.update(1, ignored -> {});
        pass("+leftshift");
        eat("+2", "-2", "+2", "-2");
        assertFalse(macros.replaying());
        pass("-leftshift");
        assertTrue(macros.replaying());
    }

    @Test
    void shortcutWhileSelectingAScreenDoesNotSelectIt() {
        eat("+c", "-c");
        pass("+leftctrl", "+d", "-d", "-leftctrl");
        assertEquals("screen-selection-mode", input.modeController.currentModeName());
        eat("+esc", "-esc");
        assertEquals("normal-mode", input.modeController.currentModeName());
    }

    @Test
    void reloadInHintModeReturnsToNormal() {
        eat("+f", "-f");
        assertEquals("hint1-mode", input.modeController.currentModeName());
        pass("+leftalt", "+d", "-d", "-leftalt");
        assertEquals("hint1-mode", input.modeController.currentModeName());
        InputState replacement = new InputState(platform, macros, null, profile, LAYOUT);
        replacement.activate(input);
        input = replacement;
        assertEquals("normal-mode", input.modeController.currentModeName());
        pass("+leftctrl", "+c", "-c", "-leftctrl");
        eat("+w", "-w");
    }

    @Test
    void changingProfilesWaitsForQueuedMacroAndReleasesItsHeldModifier() {
        Configuration other = ConfigurationParser.parse(
                List.of("idle-mode.macro.hold=+a -> wait-50 +leftshift"), LAYOUT);
        InputState replacement = new InputState(platform, macros, null, other, LAYOUT);
        replacement.activate(input);
        input = replacement;
        assertEquals("idle-mode", input.modeController.currentModeName());
        eat("+a", "-a");
        assertFalse(input.canReload());
        // The wait, key press and completion each take a separate update.
        input.macroPlayer.update(0.1);
        assertFalse(input.canReload());
        input.macroPlayer.update(0.1);
        assertEquals(List.of("+leftshift"), output);
        input.macroPlayer.update(0.1);
        assertTrue(input.canReload());
        new InputState(platform, macros, null, profile, LAYOUT).activate(input);
        assertEquals(List.of("+leftshift", "-leftshift"), output);
    }

    @Test
    void reloadWaitsForKeysAndDragAndKeepsNormalMode() {
        pass("+leftshift");
        assertFalse(input.canReload());
        eat("+m");
        pass("-leftshift");
        assertFalse(input.canReload());
        eat("-m");
        assertTrue(input.canReload());
        InputState replacement = new InputState(platform, macros, null, profile, LAYOUT);
        replacement.activate(input);
        input = replacement;
        assertEquals("normal-mode", input.modeController.currentModeName());
        eat("+w", "-w");
        input.modeController.switchMode(Mode.PREVIOUS_MODE_FROM_HISTORY_STACK_IDENTIFIER);
        assertEquals("idle-mode", input.modeController.currentModeName());
        pass("+w", "-w");
    }
}
