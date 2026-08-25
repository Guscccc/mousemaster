package mousemaster.platform.macos;

import mousemaster.Key;

import java.util.HashSet;
import java.util.Set;

/** Keeps every physical key on the route chosen for its press until its matching release. */
final class MacosKeyRouting {

    enum Route {
        MOUSEMASTER,
        OPERATING_SYSTEM
    }

    private final Set<Key> mousemasterPressedKeys = new HashSet<>();
    private final Set<Key> operatingSystemPressedKeys = new HashSet<>();

    Route press(Key key, boolean operatingSystemRoute) {
        if (mousemasterPressedKeys.contains(key))
            return Route.MOUSEMASTER;
        if (operatingSystemPressedKeys.contains(key))
            return Route.OPERATING_SYSTEM;
        Route route = operatingSystemRoute ? Route.OPERATING_SYSTEM : Route.MOUSEMASTER;
        pressedKeys(route).add(key);
        return route;
    }

    Route repeat(Key key, boolean operatingSystemRoute) {
        if (mousemasterPressedKeys.contains(key))
            return Route.MOUSEMASTER;
        if (operatingSystemPressedKeys.contains(key))
            return Route.OPERATING_SYSTEM;
        return operatingSystemRoute ? Route.OPERATING_SYSTEM : Route.MOUSEMASTER;
    }

    Route release(Key key, boolean operatingSystemRoute) {
        if (mousemasterPressedKeys.remove(key))
            return Route.MOUSEMASTER;
        if (operatingSystemPressedKeys.remove(key))
            return Route.OPERATING_SYSTEM;
        return operatingSystemRoute ? Route.OPERATING_SYSTEM : Route.MOUSEMASTER;
    }

    private Set<Key> pressedKeys(Route route) {
        return route == Route.MOUSEMASTER ? mousemasterPressedKeys :
                operatingSystemPressedKeys;
    }

    void clear() {
        mousemasterPressedKeys.clear();
        operatingSystemPressedKeys.clear();
    }
}
