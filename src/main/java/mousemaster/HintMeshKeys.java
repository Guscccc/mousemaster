package mousemaster;

import java.util.List;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;

public record HintMeshKeys(List<Key> selectionKeys, List<Key> shiftedSelectionKeys,
                           int rowKeyOffset) {

    public HintMeshKeys {
        selectionKeys = List.copyOf(selectionKeys);
        shiftedSelectionKeys = List.copyOf(shiftedSelectionKeys);
        if (new HashSet<>(selectionKeys).size() != selectionKeys.size())
            throw new IllegalArgumentException("Hint selection keys must be unique");
        if (new HashSet<>(shiftedSelectionKeys).size() != shiftedSelectionKeys.size())
            throw new IllegalArgumentException("Shifted hint selection keys must be unique");
        if (!selectionKeys.containsAll(shiftedSelectionKeys))
            throw new IllegalArgumentException(
                    "Shifted hint selection keys must also be selection keys");
        // Validate labels while parsing the configuration, rather than on the first key press.
        shiftedSelectionKeys.forEach(HintMeshKeys::shiftedLabel);
    }

    /**
     * Keys used in generated hint sequences. Existing configurations keep their physical keys,
     * and therefore their historical uppercase labels. A mode that opts into shifted keys gets
     * display-only keys so that (for example) {@code a} and {@code Shift+a} can render as distinct
     * {@code a} and {@code A} symbols while still coming from the same physical key.
     */
    public List<Key> resolvedSelectionKeys() {
        if (shiftedSelectionKeys.isEmpty())
            return selectionKeys;
        List<Key> resolvedKeys = new ArrayList<>(
                selectionKeys.size() + shiftedSelectionKeys.size());
        selectionKeys.stream()
                     .map(key -> displayKey(key, false))
                     .forEach(resolvedKeys::add);
        shiftedSelectionKeys.stream()
                            .map(key -> displayKey(key, true))
                            .forEach(resolvedKeys::add);
        return List.copyOf(resolvedKeys);
    }

    /** Resolves a physical key press to the display key stored in hint sequences. */
    public Key resolveSelectionKey(Key physicalKey, boolean shiftPressed) {
        if (!selectionKeys.contains(physicalKey))
            return null;
        if (shiftedSelectionKeys.isEmpty())
            return physicalKey;
        if (shiftPressed && shiftedSelectionKeys.contains(physicalKey))
            return displayKey(physicalKey, true);
        // Shift+Tab and Shift+Space deliberately retain their unshifted symbols when only the
        // other physical keys have shifted variants configured.
        return displayKey(physicalKey, false);
    }

    private static Key displayKey(Key physicalKey, boolean shifted) {
        String variant = shifted ? "shifted" : "unshifted";
        String label = shifted ? shiftedLabel(physicalKey) : unshiftedLabel(physicalKey);
        return new Key("hint-" + variant + "-" + physicalKey.name(), label, null);
    }

    private static String unshiftedLabel(Key key) {
        return key.character() == null ? key.hintLabel() : key.character();
    }

    /** Shift labels for the US-QWERTY symbols accepted by shifted-selection-keys. */
    private static String shiftedLabel(Key key) {
        String character = key.character();
        if (character == null)
            throw new IllegalArgumentException(
                    "No shifted hint label is known for key " + key.name());
        return switch (character) {
            case "`" -> "~";
            case "1" -> "!";
            case "2" -> "@";
            case "3" -> "#";
            case "4" -> "$";
            case "5" -> "%";
            case "6" -> "^";
            case "7" -> "&";
            case "8" -> "*";
            case "9" -> "(";
            case "0" -> ")";
            case "-" -> "_";
            case "=" -> "+";
            case "[" -> "{";
            case "]" -> "}";
            case "\\" -> "|";
            case ";" -> ":";
            case "'" -> "\"";
            case "," -> "<";
            case "." -> ">";
            case "/" -> "?";
            default -> {
                String upper = character.toUpperCase(Locale.ROOT);
                if (upper.equals(character))
                    throw new IllegalArgumentException(
                            "No shifted hint label is known for key " + key.name());
                yield upper;
            }
        };
    }

    public HintMeshKeysBuilder builder() {
        return new HintMeshKeysBuilder(this);
    }

    public static class HintMeshKeysBuilder {

        private List<Key> selectionKeys;
        private List<Key> shiftedSelectionKeys;
        private Integer rowKeyOffset;

        public HintMeshKeysBuilder() {

        }

        public HintMeshKeysBuilder(HintMeshKeys keys) {
            this.selectionKeys = keys.selectionKeys();
            this.shiftedSelectionKeys = keys.shiftedSelectionKeys();
            this.rowKeyOffset = keys.rowKeyOffset();
        }

        public HintMeshKeysBuilder selectionKeys(List<Key> selectionKeys) {
            this.selectionKeys = selectionKeys;
            return this;
        }

        public HintMeshKeysBuilder shiftedSelectionKeys(List<Key> shiftedSelectionKeys) {
            this.shiftedSelectionKeys = shiftedSelectionKeys;
            return this;
        }

        public HintMeshKeysBuilder rowKeyOffset(Integer rowKeyOffset) {
            this.rowKeyOffset = rowKeyOffset;
            return this;
        }

        public List<Key> selectionKeys() {
            return selectionKeys;
        }

        public List<Key> shiftedSelectionKeys() {
            return shiftedSelectionKeys;
        }

        public Integer rowKeyOffset() {
            return rowKeyOffset;
        }

        public HintMeshKeys build(HintMeshKeys defaultKeys) {
            return new HintMeshKeys(
                    selectionKeys == null ? defaultKeys.selectionKeys() : selectionKeys,
                    shiftedSelectionKeys == null ?
                            defaultKeys.shiftedSelectionKeys() : shiftedSelectionKeys,
                    rowKeyOffset == null ? defaultKeys.rowKeyOffset : rowKeyOffset
            );
        }

    }

}
