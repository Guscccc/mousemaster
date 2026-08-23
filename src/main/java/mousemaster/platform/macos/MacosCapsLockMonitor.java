package mousemaster.platform.macos;

import com.sun.jna.Pointer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** Observes only physical Caps Lock values without seizing or replacing the keyboard. */
final class MacosCapsLockMonitor {

    private static final Logger logger =
            LoggerFactory.getLogger(MacosCapsLockMonitor.class);
    private static final int genericDesktopUsagePage = 0x01;
    private static final int keyboardUsage = 0x06;
    private static final int keyboardUsagePage = 0x07;
    private static final int capsLockUsage = 0x39;
    /** Prevent manager operations from being propagated to every enumerated device. */
    private static final int independentDevices = 0x08;

    private final Consumer<Boolean> listener;
    private final IOKit.IOHIDDeviceCallback deviceMatchingCallback = this::deviceMatched;
    private final IOKit.IOHIDDeviceCallback deviceRemovalCallback = this::deviceRemoved;
    private final IOKit.IOHIDValueCallback inputValueCallback = this::inputValue;
    /** Accessed only by the monitor run-loop thread. */
    private final Set<Pointer> openedDevices = new HashSet<>();
    /** Combines Caps Lock state if more than one physical keyboard is attached. */
    private final Set<Pointer> pressedDevices = new HashSet<>();
    private volatile boolean monitoringKeyboard;
    private volatile Pointer runLoop;
    private Thread thread;

    MacosCapsLockMonitor(Consumer<Boolean> listener) {
        this.listener = listener;
    }

    void start() {
        if (thread != null)
            return;
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        thread = new Thread(() -> run(started, failure));
        thread.setName("macos-caps-lock-monitor");
        thread.setDaemon(true);
        thread.start();
        try {
            if (!started.await(5, TimeUnit.SECONDS))
                throw new IllegalStateException("Timed out starting the Caps Lock monitor");
        }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted starting the Caps Lock monitor", e);
        }
        if (failure.get() != null)
            throw new IllegalStateException("Unable to monitor physical Caps Lock", failure.get());
    }

    private void run(CountDownLatch started, AtomicReference<Throwable> failure) {
        Pointer localManager = null;
        Pointer localRunLoop = null;
        boolean scheduled = false;
        try {
            localManager = IOKit.INSTANCE.IOHIDManagerCreate(null, independentDevices);
            if (localManager == null)
                throw new IllegalStateException("IOHIDManagerCreate returned null");
            // Restrict enumeration to keyboards. Independent-device mode also prevents a
            // virtual keyboard that rejects IOHIDDeviceOpen from failing the entire manager.
            Pointer deviceMatching = keyboardDeviceMatchingDictionary();
            try {
                IOKit.INSTANCE.IOHIDManagerSetDeviceMatching(localManager, deviceMatching);
            }
            finally {
                CoreFoundation.INSTANCE.CFRelease(deviceMatching);
            }
            IOKit.INSTANCE.IOHIDManagerRegisterDeviceMatchingCallback(
                    localManager, deviceMatchingCallback, null);
            IOKit.INSTANCE.IOHIDManagerRegisterDeviceRemovalCallback(
                    localManager, deviceRemovalCallback, null);
            localRunLoop = CoreFoundation.INSTANCE.CFRunLoopGetCurrent();
            runLoop = localRunLoop;
            IOKit.INSTANCE.IOHIDManagerScheduleWithRunLoop(localManager, localRunLoop,
                    CoreFoundation.commonModes);
            scheduled = true;
            int result = IOKit.INSTANCE.IOHIDManagerOpen(localManager, 0);
            if (result != 0)
                throw new IllegalStateException("IOHIDManagerOpen returned 0x" +
                        Integer.toHexString(result));
            started.countDown();
            CoreFoundation.INSTANCE.CFRunLoopRun();
        }
        catch (Throwable e) {
            failure.set(e);
            started.countDown();
        }
        finally {
            if (localManager != null) {
                for (Pointer device : Set.copyOf(openedDevices))
                    closeDevice(device, localRunLoop, false);
                if (scheduled && localRunLoop != null) {
                    IOKit.INSTANCE.IOHIDManagerUnscheduleFromRunLoop(localManager,
                            localRunLoop, CoreFoundation.commonModes);
                }
                IOKit.INSTANCE.IOHIDManagerClose(localManager, 0);
                CoreFoundation.INSTANCE.CFRelease(localManager);
            }
            runLoop = null;
        }
    }

    private void deviceMatched(Pointer context, int result, Pointer sender, Pointer device) {
        if (result != 0 || device == null || openedDevices.contains(device))
            return;
        Pointer localRunLoop = runLoop;
        if (localRunLoop == null)
            return;
        boolean scheduled = false;
        try {
            Pointer matching = capsLockMatchingDictionary();
            try {
                IOKit.INSTANCE.IOHIDDeviceSetInputValueMatching(device, matching);
            }
            finally {
                CoreFoundation.INSTANCE.CFRelease(matching);
            }
            IOKit.INSTANCE.IOHIDDeviceRegisterInputValueCallback(
                    device, inputValueCallback, null);
            IOKit.INSTANCE.IOHIDDeviceScheduleWithRunLoop(device, localRunLoop,
                    CoreFoundation.commonModes);
            scheduled = true;
            int openResult = IOKit.INSTANCE.IOHIDDeviceOpen(device, 0);
            if (openResult != 0) {
                logger.debug("Skipping a keyboard that cannot be monitored (0x" +
                        Integer.toHexString(openResult) + ")");
                return;
            }
            openedDevices.add(device);
            monitoringKeyboard = true;
        }
        catch (Throwable e) {
            logger.warn("Unable to monitor one macOS keyboard", e);
        }
        finally {
            if (!openedDevices.contains(device)) {
                IOKit.INSTANCE.IOHIDDeviceRegisterInputValueCallback(device, null, null);
                if (scheduled) {
                    IOKit.INSTANCE.IOHIDDeviceUnscheduleFromRunLoop(device, localRunLoop,
                            CoreFoundation.commonModes);
                }
            }
        }
    }

    private void deviceRemoved(Pointer context, int result, Pointer sender, Pointer device) {
        if (result == 0 && device != null && openedDevices.contains(device))
            closeDevice(device, runLoop, true);
    }

    private void closeDevice(Pointer device, Pointer localRunLoop,
                             boolean releasePressedCapsLock) {
        if (!openedDevices.remove(device))
            return;
        monitoringKeyboard = !openedDevices.isEmpty();
        boolean wasPressed = pressedDevices.remove(device);
        if (releasePressedCapsLock && wasPressed && pressedDevices.isEmpty())
            listener.accept(false);
        IOKit.INSTANCE.IOHIDDeviceRegisterInputValueCallback(device, null, null);
        if (localRunLoop != null) {
            IOKit.INSTANCE.IOHIDDeviceUnscheduleFromRunLoop(device, localRunLoop,
                    CoreFoundation.commonModes);
        }
        IOKit.INSTANCE.IOHIDDeviceClose(device, 0);
    }

    private static Pointer keyboardDeviceMatchingDictionary() {
        return matchingDictionary("DeviceUsagePage", genericDesktopUsagePage,
                "DeviceUsage", keyboardUsage, "keyboard device");
    }

    private static Pointer capsLockMatchingDictionary() {
        return matchingDictionary("UsagePage", keyboardUsagePage,
                "Usage", capsLockUsage, "Caps Lock value");
    }

    private static Pointer matchingDictionary(String usagePageKeyName, int usagePageValue,
                                              String usageKeyName, int usageValue,
                                              String description) {
        CoreFoundation cf = CoreFoundation.INSTANCE;
        Pointer dictionary = cf.CFDictionaryCreateMutable(null, 2,
                CoreFoundation.typeDictionaryKeyCallbacks,
                CoreFoundation.typeDictionaryValueCallbacks);
        if (dictionary == null)
            throw new IllegalStateException("Unable to create " + description +
                    " matching dictionary");
        Pointer usagePageKey = cf.CFStringCreateWithCString(null, usagePageKeyName,
                CoreFoundation.utf8Encoding);
        Pointer usageKey = cf.CFStringCreateWithCString(null, usageKeyName,
                CoreFoundation.utf8Encoding);
        Pointer usagePage = cf.CFNumberCreate(null, CoreFoundation.intType,
                new int[] {usagePageValue});
        Pointer usage = cf.CFNumberCreate(null, CoreFoundation.intType,
                new int[] {usageValue});
        try {
            cf.CFDictionarySetValue(dictionary, usagePageKey, usagePage);
            cf.CFDictionarySetValue(dictionary, usageKey, usage);
            return dictionary;
        }
        catch (Throwable e) {
            cf.CFRelease(dictionary);
            throw e;
        }
        finally {
            cf.CFRelease(usage);
            cf.CFRelease(usagePage);
            cf.CFRelease(usageKey);
            cf.CFRelease(usagePageKey);
        }
    }

    private void inputValue(Pointer context, int result, Pointer sender, Pointer value) {
        try {
            if (result != 0 || value == null)
                return;
            Pointer element = IOKit.INSTANCE.IOHIDValueGetElement(value);
            if (element == null ||
                IOKit.INSTANCE.IOHIDElementGetUsagePage(element) != keyboardUsagePage ||
                IOKit.INSTANCE.IOHIDElementGetUsage(element) != capsLockUsage)
                return;
            boolean pressed = IOKit.INSTANCE.IOHIDValueGetIntegerValue(value) != 0;
            boolean changed = pressed ? pressedDevices.add(sender) : pressedDevices.remove(sender);
            if (!changed)
                return;
            logger.trace("Physical Caps Lock " + (pressed ? "pressed" : "released"));
            listener.accept(!pressedDevices.isEmpty());
        }
        catch (Throwable e) {
            logger.error("Unable to read a physical Caps Lock value", e);
        }
    }

    void stop() {
        Pointer loop = runLoop;
        if (loop != null)
            CoreFoundation.INSTANCE.CFRunLoopStop(loop);
        Thread monitorThread = thread;
        if (monitorThread != null && monitorThread != Thread.currentThread()) {
            try {
                monitorThread.join(1_000);
            }
            catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        thread = null;
    }

    boolean monitoringKeyboard() {
        return monitoringKeyboard;
    }
}
