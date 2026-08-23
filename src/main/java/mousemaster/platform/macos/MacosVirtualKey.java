package mousemaster.platform.macos;

import mousemaster.Key;
import mousemaster.KeyboardLayout;

import java.util.HashMap;
import java.util.Map;

/**
 * Translation between Quartz virtual key codes and USB HID usages. Quartz event taps use the
 * former, while Mousemaster's keyboard-layout model and the virtual keyboard use the latter.
 */
public final class MacosVirtualKey {

    private static final long deviceLeftControl = 0x00000001L;
    private static final long deviceLeftShift = 0x00000002L;
    private static final long deviceRightShift = 0x00000004L;
    private static final long deviceLeftCommand = 0x00000008L;
    private static final long deviceRightCommand = 0x00000010L;
    private static final long deviceLeftOption = 0x00000020L;
    private static final long deviceRightOption = 0x00000040L;
    private static final long deviceRightControl = 0x00002000L;

    private static final Map<Integer, Integer> hidUsageByVirtualKey = new HashMap<>();
    private static final Map<Integer, Integer> virtualKeyByHidUsage = new HashMap<>();

    static {
        // ANSI alphanumeric block.
        map(0, 0x04);   map(1, 0x16);   map(2, 0x07);   map(3, 0x09);
        map(4, 0x0B);   map(5, 0x0A);   map(6, 0x1D);   map(7, 0x1B);
        map(8, 0x06);   map(9, 0x19);   map(10, 0x64);  map(11, 0x05);
        map(12, 0x14);  map(13, 0x1A);  map(14, 0x08);  map(15, 0x15);
        map(16, 0x1C);  map(17, 0x17);  map(18, 0x1E);  map(19, 0x1F);
        map(20, 0x20);  map(21, 0x21);  map(22, 0x23);  map(23, 0x22);
        map(24, 0x2E);  map(25, 0x26);  map(26, 0x24);  map(27, 0x2D);
        map(28, 0x25);  map(29, 0x27);  map(30, 0x30);  map(31, 0x12);
        map(32, 0x18);  map(33, 0x2F);  map(34, 0x0C);  map(35, 0x13);
        map(36, 0x28);  map(37, 0x0F);  map(38, 0x0D);  map(39, 0x34);
        map(40, 0x0E);  map(41, 0x33);  map(42, 0x31);  map(43, 0x36);
        map(44, 0x38);  map(45, 0x11);  map(46, 0x10);  map(47, 0x37);
        map(48, 0x2B);  map(49, 0x2C);  map(50, 0x35);  map(51, 0x2A);
        map(53, 0x29);

        // Modifiers.
        map(54, 0xE7);  map(55, 0xE3);  map(56, 0xE1);  map(57, 0x39);
        map(58, 0xE2);  map(59, 0xE0);  map(60, 0xE5);  map(61, 0xE6);
        map(62, 0xE4);

        // Keypad.
        map(65, 0x63);  map(67, 0x55);  map(69, 0x57);  map(71, 0x53);
        map(75, 0x54);  map(76, 0x58);  map(78, 0x56);  map(82, 0x62);
        map(83, 0x59);  map(84, 0x5A);  map(85, 0x5B);  map(86, 0x5C);
        map(87, 0x5D);  map(88, 0x5E);  map(89, 0x5F);  map(91, 0x60);
        map(92, 0x61);

        // Function/navigation block.
        map(64, 0x6C);   map(79, 0x6D);   map(80, 0x6E);   map(96, 0x3E);
        map(97, 0x3F);   map(98, 0x40);   map(99, 0x3C);   map(100, 0x41);
        map(101, 0x42);  map(103, 0x44);  map(105, 0x68);  map(106, 0x6B);
        map(107, 0x69);  map(109, 0x43);  map(111, 0x45);  map(113, 0x6A);
        map(114, 0x49);  map(115, 0x4A);  map(116, 0x4B);  map(117, 0x4C);
        map(118, 0x3D);  map(119, 0x4D);  map(120, 0x3B);  map(121, 0x4E);
        map(122, 0x3A);  map(123, 0x50);  map(124, 0x4F);  map(125, 0x51);
        map(126, 0x52);
    }

    private MacosVirtualKey() {
    }

    private static void map(int virtualKey, int hidUsage) {
        hidUsageByVirtualKey.put(virtualKey, hidUsage);
        virtualKeyByHidUsage.putIfAbsent(hidUsage, virtualKey);
    }

    public static Key keyFromVirtualKey(int virtualKey, KeyboardLayout keyboardLayout) {
        Integer usage = hidUsageByVirtualKey.get(virtualKey);
        return usage == null ? null : MacosHidUsage.keyFromHidEvent(
                MacosHidUsage.keyboardPage, usage, keyboardLayout);
    }

    public static Integer virtualKeyFromKey(Key key, KeyboardLayout keyboardLayout) {
        MacosHidUsage usage = MacosHidUsage.hidUsageFromKey(key, keyboardLayout);
        return usage == null ? null : virtualKeyByHidUsage.get(usage.usage);
    }

    public static boolean isModifier(Key key) {
        return key.equals(Key.leftshift) || key.equals(Key.rightshift) ||
               key.equals(Key.leftctrl) || key.equals(Key.rightctrl) ||
               key.equals(Key.leftalt) || key.equals(Key.rightalt) ||
               key.equals(Key.leftwin) || key.equals(Key.rightwin);
    }

    /**
     * A flags-changed event carries the state after the change. Device-dependent bits
     * distinguish left and right; the generic family bit is a fallback for event sources
     * which omit them.
     */
    public static boolean modifierPressed(Key key, long flags) {
        ModifierMasks masks = modifierMasks(key);
        return (flags & masks.familyDeviceMask) != 0 ?
                (flags & masks.sideMask) != 0 : (flags & masks.familyMask) != 0;
    }

    /** Removes one modifier side while retaining the other side of the same family. */
    public static long flagsWithoutModifier(Key key, long flags) {
        ModifierMasks masks = modifierMasks(key);
        flags &= ~masks.sideMask;
        if ((flags & masks.familyDeviceMask) == 0)
            flags &= ~masks.familyMask;
        return flags;
    }

    private static ModifierMasks modifierMasks(Key key) {
        if (key.equals(Key.leftshift) || key.equals(Key.rightshift)) {
            return new ModifierMasks(
                    key.equals(Key.leftshift) ? deviceLeftShift : deviceRightShift,
                    deviceLeftShift | deviceRightShift, CoreGraphics.eventFlagMaskShift);
        }
        else if (key.equals(Key.leftctrl) || key.equals(Key.rightctrl)) {
            return new ModifierMasks(
                    key.equals(Key.leftctrl) ? deviceLeftControl : deviceRightControl,
                    deviceLeftControl | deviceRightControl, CoreGraphics.eventFlagMaskControl);
        }
        else if (key.equals(Key.leftalt) || key.equals(Key.rightalt)) {
            return new ModifierMasks(
                    key.equals(Key.leftalt) ? deviceLeftOption : deviceRightOption,
                    deviceLeftOption | deviceRightOption, CoreGraphics.eventFlagMaskAlternate);
        }
        else if (key.equals(Key.leftwin) || key.equals(Key.rightwin)) {
            return new ModifierMasks(
                    key.equals(Key.leftwin) ? deviceLeftCommand : deviceRightCommand,
                    deviceLeftCommand | deviceRightCommand, CoreGraphics.eventFlagMaskCommand);
        }
        throw new IllegalArgumentException(key + " is not a modifier");
    }

    private record ModifierMasks(long sideMask, long familyDeviceMask, long familyMask) {}
}
