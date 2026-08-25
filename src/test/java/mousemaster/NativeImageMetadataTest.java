package mousemaster;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeImageMetadataTest {

    private static final String STATUS_WIDGET =
            "mousemaster.renderer.IndicatorRenderer$IndicatorStatusWidget";

    @Test
    void indicatorStatusWidgetPaintEventIsRegisteredForNativeQtDispatch()
            throws IOException {
        Path metadataDirectory = Path.of("src", "main", "resources", "META-INF",
                "native-image");
        assertRegistered(metadataDirectory.resolve("jni-config.json"));
        assertRegistered(metadataDirectory.resolve("reflect-config.json"));
        assertRegistered(metadataDirectory.resolve("reachability-metadata.json"));
    }

    @Test
    void targetPracticeWindowDoesNotDispatchMouseEventsThroughQtJambi()
            throws IOException {
        String source = Files.readString(Path.of("src", "main", "java",
                "mousemaster", "TargetPracticeApplication.java"));
        assertFalse(source.contains("QMouseEvent"));
        assertFalse(source.contains("QPushButton"));
    }

    private static void assertRegistered(Path metadataPath) throws IOException {
        String metadata = Files.readString(metadataPath);
        int classIndex = metadata.indexOf(STATUS_WIDGET);
        assertTrue(classIndex >= 0, STATUS_WIDGET + " missing from " + metadataPath);
        int nextClassIndex = metadata.indexOf("mousemaster.renderer.",
                classIndex + STATUS_WIDGET.length());
        String classEntry = metadata.substring(classIndex,
                nextClassIndex < 0 ? metadata.length() : nextClassIndex);
        assertTrue(classEntry.contains("paintEvent"),
                "paintEvent missing for " + STATUS_WIDGET + " in " + metadataPath);
    }

}
