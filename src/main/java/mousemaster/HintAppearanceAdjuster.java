package mousemaster;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static mousemaster.Command.HintAdjustmentProperty;
import static mousemaster.ViewportFilter.FixedViewportFilter;

final class HintAppearanceAdjuster {

    private static final Logger logger =
            LoggerFactory.getLogger(HintAppearanceAdjuster.class);
    private static final double SIZE_STEP = 0.5;
    private static final double OUTLINE_STEP = 0.5;
    private static final double MIN_SIZE = 1;
    private static final double MAX_SIZE = 72;
    private static final double MIN_OUTLINE = 0;
    private static final double MAX_OUTLINE = 3.5;
    private static final List<FontWeight> FONT_WEIGHTS = List.of(FontWeight.values());

    private final Path configurationPath;
    private Adjustment adjustment;

    private static final class Adjustment {
        private final String modeName;
        private final ViewportFilter filter;
        private final HintMeshStyle originalStyle;
        private final EnumSet<HintAdjustmentProperty> changedProperties =
                EnumSet.noneOf(HintAdjustmentProperty.class);
        private double fontSize;
        private FontWeight fontWeight;
        private double outlineThickness;

        private Adjustment(String modeName, ViewportFilter filter,
                           HintMeshStyle originalStyle) {
            this.modeName = modeName;
            this.filter = filter;
            this.originalStyle = originalStyle;
            FontStyle font = originalStyle.fontStyle().defaultFontStyle();
            fontSize = font.size();
            fontWeight = font.weight();
            outlineThickness = font.outlineThickness();
        }
    }

    HintAppearanceAdjuster(Path configurationPath) {
        this.configurationPath = configurationPath;
    }

    boolean start(String modeName, ViewportFilter activeFilter, HintMesh hintMesh) {
        if (hintMesh == null || activeFilter == null)
            return false;
        ViewportFilter filter = hintMesh.styleByFilter().closestFilter(activeFilter);
        HintMeshStyle style = hintMesh.styleByFilter().map().get(filter);
        if (style == null)
            return false;
        adjustment = new Adjustment(modeName, filter, style);
        logger.info("Hint appearance unlocked: " + status(adjustment));
        return true;
    }

    HintMesh adjust(HintMesh hintMesh, HintAdjustmentProperty property,
                    int direction) {
        if (adjustment == null || hintMesh == null || direction == 0)
            return hintMesh;
        HintMeshStyle currentStyle = hintMesh.styleByFilter().map().get(adjustment.filter);
        if (currentStyle == null)
            return hintMesh;

        Object newValue = adjustedValue(currentStyle, property, direction);
        HintMeshStyle newStyle = withProperty(currentStyle, property, newValue);
        if (newStyle.equals(currentStyle))
            return hintMesh;

        FontStyle font = newStyle.fontStyle().defaultFontStyle();
        adjustment.fontSize = font.size();
        adjustment.fontWeight = font.weight();
        adjustment.outlineThickness = font.outlineThickness();
        adjustment.changedProperties.add(property);
        logger.info("Hint appearance preview: " + status(adjustment));
        return withStyle(hintMesh, adjustment.filter, newStyle);
    }

    HintMesh cancel(HintMesh hintMesh) {
        if (adjustment == null)
            return hintMesh;
        HintMesh restored = hintMesh == null ? null :
                withStyle(hintMesh, adjustment.filter, adjustment.originalStyle);
        logger.info("Hint appearance changes cancelled");
        adjustment = null;
        return restored;
    }

    void lock() {
        if (adjustment == null)
            return;
        Adjustment completed = adjustment;
        adjustment = null;
        if (completed.changedProperties.isEmpty()) {
            logger.info("Hint appearance locked without changes");
            return;
        }
        if (configurationPath == null) {
            logger.warn("Hint appearance cannot be persisted without a configuration path");
            return;
        }
        try {
            persist(completed);
            logger.info("Hint appearance locked: " + status(completed));
        }
        catch (IOException e) {
            logger.error("Unable to save hint appearance to " + configurationPath, e);
        }
    }

    boolean active() {
        return adjustment != null;
    }

    private static double steppedValue(double value, double step, int direction,
                                       double min, double max) {
        double stepped = Math.round((value + direction * step) / step) * step;
        return Math.max(min, Math.min(max, stepped));
    }

    private static FontWeight steppedWeight(FontWeight weight, int direction) {
        int index = FONT_WEIGHTS.indexOf(weight);
        int newIndex = Math.max(0, Math.min(FONT_WEIGHTS.size() - 1,
                index + direction));
        return FONT_WEIGHTS.get(newIndex);
    }

    private static Object adjustedValue(HintMeshStyle style,
                                        HintAdjustmentProperty property,
                                        int direction) {
        FontStyle font = style.fontStyle().defaultFontStyle();
        return switch (property) {
            case FONT_SIZE -> steppedValue(font.size(), SIZE_STEP, direction,
                    MIN_SIZE, MAX_SIZE);
            case FONT_WEIGHT -> steppedWeight(font.weight(), direction);
            case OUTLINE_THICKNESS -> steppedValue(font.outlineThickness(),
                    OUTLINE_STEP, direction, MIN_OUTLINE, MAX_OUTLINE);
        };
    }

    private static HintMeshStyle withProperty(HintMeshStyle style,
                                              HintAdjustmentProperty property,
                                              Object value) {
        HintMeshStyle.HintMeshStyleBuilder builder = style.builder();
        setProperty(builder.fontStyle(), property, value);
        setProperty(builder.prefixFontStyle(), property, value);
        return builder.build(null);
    }

    private static void setProperty(HintFontStyle.HintFontStyleBuilder style,
                                    HintAdjustmentProperty property, Object value) {
        List<FontStyle.FontStyleBuilder> fonts = List.of(
                style.defaultFontStyle(), style.selectedFontStyle(), style.focusedFontStyle());
        for (FontStyle.FontStyleBuilder font : fonts) {
            switch (property) {
                case FONT_SIZE -> font.size((Double) value);
                case FONT_WEIGHT -> font.weight((FontWeight) value);
                case OUTLINE_THICKNESS -> font.outlineThickness((Double) value);
            }
        }
    }

    private static HintMesh withStyle(HintMesh hintMesh, ViewportFilter filter,
                                      HintMeshStyle style) {
        Map<ViewportFilter, HintMeshStyle> styles =
                new LinkedHashMap<>(hintMesh.styleByFilter().map());
        styles.put(filter, style);
        return hintMesh.builder()
                       .styleByFilter(new ViewportFilterMap<>(Map.copyOf(styles)))
                       .build();
    }

    private void persist(Adjustment completed) throws IOException {
        Path target = configurationPath.toAbsolutePath().normalize().toRealPath();
        String text = Files.readString(target, StandardCharsets.UTF_8);
        String newline = text.contains("\r\n") ? "\r\n" : "\n";
        boolean endedWithNewline = text.endsWith("\n") || text.endsWith("\r");
        List<String> lines = new ArrayList<>(List.of(text.split("\\R", -1)));
        if (endedWithNewline && !lines.isEmpty() && lines.getLast().isEmpty())
            lines.removeLast();

        String prefix = completed.modeName + ".hint.";
        String suffix = viewportSuffix(completed.filter);
        Map<String, String> values = new LinkedHashMap<>();
        if (completed.changedProperties.contains(HintAdjustmentProperty.FONT_SIZE)) {
            String value = formatDouble(completed.fontSize);
            values.put(prefix + "font-size" + suffix, value);
            values.put(prefix + "prefix-font-size" + suffix, value);
        }
        if (completed.changedProperties.contains(HintAdjustmentProperty.FONT_WEIGHT)) {
            String value = completed.fontWeight.name().toLowerCase().replace('_', '-');
            values.put(prefix + "font-weight" + suffix, value);
            values.put(prefix + "prefix-font-weight" + suffix, value);
        }
        if (completed.changedProperties.contains(
                HintAdjustmentProperty.OUTLINE_THICKNESS)) {
            String value = formatDouble(completed.outlineThickness);
            values.put(prefix + "font-outline-thickness" + suffix, value);
            values.put(prefix + "prefix-font-outline-thickness" + suffix, value);
        }
        for (Map.Entry<String, String> entry : values.entrySet())
            setProperty(lines, entry.getKey(), entry.getValue());

        String updated = String.join(newline, lines) + (endedWithNewline ? newline : "");
        Path temporary = Files.createTempFile(target.getParent(),
                target.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, updated, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void setProperty(List<String> lines, String key, String value) {
        Pattern pattern = Pattern.compile("^\\s*" + Pattern.quote(key) + "\\s*=.*$");
        for (int index = 0; index < lines.size(); index++) {
            if (pattern.matcher(lines.get(index)).matches()) {
                lines.set(index, key + "=" + value);
                return;
            }
        }
        lines.add(key + "=" + value);
    }

    private static String viewportSuffix(ViewportFilter filter) {
        if (!(filter instanceof FixedViewportFilter fixed))
            return "";
        Viewport viewport = fixed.viewport();
        String resolution = "." + viewport.width() + "x" + viewport.height();
        if (viewport.scale() < 0)
            return resolution;
        return resolution + "-" + Math.round(viewport.scale() * 100) + "%";
    }

    private static String formatDouble(double value) {
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static String status(Adjustment adjustment) {
        return "size=" + formatDouble(adjustment.fontSize) +
               ", weight=" + adjustment.fontWeight.name().toLowerCase().replace('_', '-') +
               ", outline=" + formatDouble(adjustment.outlineThickness);
    }
}
