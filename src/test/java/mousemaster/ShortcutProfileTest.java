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
    private final Platform platform = stub(Platform.class, (proxy, method, args) -> switch (method.getName()) {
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
            profile = ConfigurationParser.parse(PropertiesReader.readPropertiesFile(reader), LAYOUT);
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
        var windows = new SimulatedWindowsKeyboard(LAYOUT);
        keyboard = windows;
        input = new InputState(platform, macros, null, profile, LAYOUT);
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
    void windowsOnlySeesArrowsThroughAnEntireAltHold(String alt) {
        for (boolean activate : List.of(false, true)) {
            var keyboard = windows(activate);
            keyboard.type(input.keyboardManager, "+" + alt, "+i", "-i", "+j", "-j",
                    "+k", "-k", "+l", "-l", "-" + alt);
            assertEquals(List.of("+uparrow", "-uparrow", "+leftarrow", "-leftarrow",
                    "+downarrow", "-downarrow", "+rightarrow", "-rightarrow"), keyboard.visible);
            assertEquals(activate ? "normal-mode" : "idle-mode", input.modeController.currentModeName());
            assertTrue(input.canReload());
        }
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
        keyboard.type(input.keyboardManager, "-rightalt", "+leftalt", "+i", "-i", "-leftalt");
        assertEquals(List.of("+rightalt", "-rightalt", "+leftalt", "+i", "-i", "-leftalt"), keyboard.visible);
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
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+rightalt", "+leftalt", "+e", "-e",
                "+j", "-j", "-rightalt", "-leftalt");
        assertEquals(List.of("+leftarrow", "-leftarrow"), keyboard.visible);
        assertEquals("normal-mode", input.modeController.currentModeName());
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void windowsGetsAltOnlyOnceWhenSwitchingFromRemapToShortcut(String alt) {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+" + alt, "+j", "-j", "+d", "-d",
                "+tab", "-tab", "+tab", "-tab", "-" + alt);
        assertEquals(List.of("+leftarrow", "-leftarrow", "+" + alt, "+d", "-d",
                "+tab", "-tab", "+tab", "-tab", "-" + alt), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftalt", "rightalt"})
    void alternatingNativeShortcutsAndRemapsKeepsThePhysicalHold(String alt) {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+" + alt, "+d", "-d", "+j", "-j", "+l", "-l",
                "+d", "-d", "+i", "-i", "-" + alt);
        assertEquals(List.of("+" + alt, "+d", "-d", "-" + alt,
                "+leftarrow", "-leftarrow", "+rightarrow", "-rightarrow",
                "+" + alt, "+d", "-d", "-" + alt, "+uparrow", "-uparrow"), keyboard.visible);
    }

    @ParameterizedTest
    @ValueSource(strings = {"leftshift", "leftctrl", "rightwin"})
    void extraModifierShortcutsAreNativeInEitherOrder(String modifier) {
        var keyboard = windows(true);
        for (String first : List.of("leftalt", modifier)) {
            String second = first.equals(modifier) ? "leftalt" : modifier;
            String[] events = {"+" + first, "+" + second, "+i", "-i", "-" + second, "-" + first};
            keyboard.type(input.keyboardManager, events);
            assertEquals(List.of(events), keyboard.visible);
            keyboard.visible.clear();
        }
    }

    @Test
    void firstKeyInIdleAfterIIsStillVisibleAfterRemapping() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+i", "-i", "-leftalt",
                "+i", "+j", "-i", "-j");
        assertEquals("idle-mode", input.modeController.currentModeName());
        assertEquals(List.of("+uparrow", "-uparrow", "+j", "-j"), keyboard.visible);
    }

    @Test
    void changingFromAnExistingCtrlAltChordToArrowsDoesNotRestoreAlt() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftctrl", "+rightalt", "+e", "-e", "-leftctrl",
                "+j", "-j", "-rightalt");
        assertEquals(List.of("+leftctrl", "+rightalt", "+e", "-e", "-leftctrl",
                "-rightalt", "+leftarrow", "-leftarrow"), keyboard.visible);
    }

    @Test
    void heldAltWithTwoArrowKeysAndRepeatsNeverEscapes() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+j", "+j", "+k", "-j", "-k", "-leftalt");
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
        keyboard.type(input.keyboardManager, "+rightalt", "+i");
        keyboard.update(0.55);
        keyboard.type(input.keyboardManager, "-rightalt", "-i");
        keyboard.update(0.55);
        assertEquals(List.of("+uparrow", "+uparrow", "-uparrow"), keyboard.visible);
    }

    @Test
    void windowsGetsTapsAndUnboundKeysButNoActivationOrHintAlt() {
        var keyboard = windows(false);
        keyboard.type(input.keyboardManager, "+leftalt", "-leftalt", "+rightalt", "+e",
                "-rightalt", "-e", "+leftalt", "+f", "-f", "-leftalt");
        assertEquals("ui-hint-mode", input.modeController.currentModeName());
        assertEquals(List.of("+leftalt", "-leftalt"), keyboard.visible);
    }

    @Test
    void windowsGetsAltBeforeMouseInputAndKeepsShiftClicksPhysical() {
        var keyboard = windows(true);
        keyboard.type(input.keyboardManager, "+leftalt", "+j", "-j");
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
            "leftalt d", "rightalt p", "leftalt h", "rightalt f4", "leftalt m",
            "leftctrl leftshift t", "rightshift rightctrl esc", "leftctrl leftalt e",
            "leftshift rightalt f", "leftwin rightshift s", "rightalt leftctrl j",
            "leftctrl leftshift 2", "leftalt leftshift i", "rightctrl rightshift g"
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
        eat("+j", "-j");
        pass("-leftalt");
        assertEquals(List.of("-leftalt", "+leftarrow", "-leftarrow", "+leftalt"), output);
        pass("+rightalt");
        eat("+f", "-f");
        pass("-rightalt");
        assertEquals("ui-hint-mode", input.modeController.currentModeName());
    }

    @Test
    void arrowRemapRestoresAltForTheNextShortcut() {
        pass("+leftalt");
        eat("+j");
        pass("+leftctrl");
        eat("-j");
        assertEquals(List.of("-leftalt", "+leftarrow", "-leftarrow", "+leftalt"), output);
        output.clear();
        pass("-leftctrl", "+d", "-d", "-leftalt");
        assertTrue(output.isEmpty(), output::toString);
    }

    @Test
    void releasingAltBeforeArrowEndsTheRemap() {
        pass("+leftalt");
        eat("+i");
        pass("+rightshift", "-leftalt");
        eat("-i");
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
