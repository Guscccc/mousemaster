package mousemaster;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.OffsetDateTime;
import java.util.List;

public final class DiagnosticLogger {

    private static final Path PATH = Path.of("mousemaster-diagnostics.log");

    private DiagnosticLogger() {
    }

    public static synchronized void log(String message) {
        write(message, null);
    }

    public static synchronized void log(String message, Throwable throwable) {
        write(message, throwable);
    }

    /** Writes a timestamped batch with one filesystem append. */
    public static synchronized void logBatch(List<String> messages) {
        if (messages.isEmpty())
            return;
        try {
            StringBuilder builder = new StringBuilder();
            for (String message : messages)
                appendMessage(builder, message);
            Files.writeString(PATH, builder.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        catch (Throwable ignored) {
            // Diagnostics must never break Mousemaster.
        }
    }

    public static Path path() {
        return PATH.toAbsolutePath();
    }

    private static void write(String message, Throwable throwable) {
        try {
            StringBuilder builder = new StringBuilder();
            appendMessage(builder, message);
            if (throwable != null) {
                StringWriter stringWriter = new StringWriter();
                throwable.printStackTrace(new PrintWriter(stringWriter));
                builder.append(stringWriter);
            }
            Files.writeString(PATH, builder.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (Throwable ignored) {
            // Diagnostics must never break Mousemaster.
        }
    }

    private static void appendMessage(StringBuilder builder, String message) {
        builder.append(OffsetDateTime.now())
               .append(" [").append(Thread.currentThread().getName()).append("] ")
               .append(message)
               .append(System.lineSeparator());
    }
}
