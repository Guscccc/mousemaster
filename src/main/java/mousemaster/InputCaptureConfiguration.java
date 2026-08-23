package mousemaster;

import java.util.List;
import java.util.Set;

/** Policy for applications that take ownership of physical mouse and keyboard input. */
public record InputCaptureConfiguration(Set<App> apps,
                                        List<Set<Key>> releaseComboKeyGroups) {

    public static final InputCaptureConfiguration EMPTY =
            new InputCaptureConfiguration(Set.of(), List.of());

    public InputCaptureConfiguration {
        apps = Set.copyOf(apps);
        releaseComboKeyGroups = releaseComboKeyGroups.stream()
                                                     .map(Set::copyOf)
                                                     .toList();
    }
}
