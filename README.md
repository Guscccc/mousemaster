# mousemaster

- Control your mouse from the keyboard and remap your keys
- Heavily inspired by [warpd](https://github.com/rvaiya/warpd), [mouseable](https://github.com/wirekang/mouseable/), [neru](https://github.com/y3owk1n/neru) and [kanata](https://github.com/jtroo/kanata)

<div align="center">
  <a href="https://discord.gg/GSB6MaKb2R">
    <img src="https://img.shields.io/badge/Join%20%20The%20%20Discord%20%20Server-5865F2?style=for-the-badge&logo=discord&logoColor=white" alt="Join the mousemaster Discord Server"/>
  </a>
</div>

<p align="center">
<a href="#demo">Demo</a> •
<a href="#windows">Install on Windows</a> •
<a href="#macos">Install on macOS</a> •
<a href="#usage">Usage</a> •
<a href="#features">Features</a> •
<a href="#contributing">Contributing</a>
</p>

## Demo

### Hints
https://github.com/user-attachments/assets/cfba2c70-7edd-44bf-b63e-ded1613368da

### Recursive hints
https://github.com/user-attachments/assets/9140b3be-6109-4a90-a842-0a22c7e0e562

### UI hints
https://github.com/user-attachments/assets/91eef554-bf68-44a7-8d16-5e4d5d353fe0

### Recursive grid
https://github.com/user-attachments/assets/b395505e-9a06-4ec8-b361-81323c7b3fb4

### Continuous mouse movement
https://github.com/petoncle/mousemaster/assets/39304282/2dadbfa0-1270-41ff-9e18-3fb3a28d5b6f

## Installation

### Windows

1. Download **mousemaster.exe** (a portable executable) from the [Release page](https://github.com/petoncle/mousemaster/releases/latest), or build it from source.
2. In the same Release page, choose and download one of the existing configuration files:
   - **neo-mousekeys-ijkl.properties** (***recommended***): an IJKL configuration ([see documentation](configuration/neo-mousekeys-ijkl.md))
   - **neru.properties**: a recursive hint configuration ([see documentation](configuration/neru.md))
   - **neo-mousekeys-wasd.properties**: a WASD configuration ([see documentation](configuration/neo-mousekeys-wasd.md))
   - **warpd.properties**: an HKJL configuration ([see documentation](configuration/warpd.md))
   - **mouseable.properties**: another HKJL configuration ([see documentation](configuration/mouseable.md))
   - **author.properties**: an IJKL configuration designed to control everything with the right hand only ([see documentation](configuration/author.md))
3. Place the executable and the configuration file of your choice in the same directory.
4. Rename the configuration file to **mousemaster.properties**.
5. Run **mousemaster.exe**: make sure to run it as administrator if you want the
   mousemaster overlay to be displayed on top of everything else.
6. Feel free to open a [GitHub Issue](https://github.com/petoncle/mousemaster/issues)
   or join the [Discord](https://discord.gg/GSB6MaKb2R) if you need help creating your own
   configuration. If you have ideas for a better configuration that
   you would like to share, I'd love to hear from you.

If a remote desktop client takes over keyboard input when its window gains focus,
add its executable name to your Windows profile. For example, UU Remote uses
`windows.keyboard-hook-priority-apps=GameViewer.exe`. Multiple names or app aliases
can be separated with spaces. The list is empty by default. Mousemaster gives
its local bindings priority while a listed window is in front and passes
unmatched keys on to the client. The previous hook order returns on focus loss.

Some clients take keyboard control again when the connection finishes. Mousemaster
checks for a change to the top child window and retries at increasing intervals
for 32 seconds after the window gains focus or its top child changes. Moving
with the keyboard during connection setup keeps these retries active. A key
pressed before recovery may reach the remote desktop. If a slow connection
still takes control, refocus the remote window.

### macOS

macOS support is new and testers are wanted: if you try it, please report what does and does not
work in an [issue](https://github.com/petoncle/mousemaster/issues).

The setup below is more involved than it should be. mousemaster is not signed or notarized, which
needs an Apple developer account I do not have yet, so macOS treats the app as unidentified and it
has to be allowed by hand.

mousemaster reads the keyboard through the Karabiner virtual HID device, so that driver and a few
permissions are needed.

1. Install [Karabiner-Elements](https://karabiner-elements.pqrs.org), which installs the virtual HID
   device, and allow its system extension when macOS asks.
2. Download and unzip **mousemaster-macos.zip** into **/Applications**, so that **mousemaster.app**
   sits next to a **mousemaster.properties**:
   ```
   curl -L -o mousemaster-macos.zip https://github.com/petoncle/mousemaster/releases/download/nightly/mousemaster-macos.zip
   unzip mousemaster-macos.zip -d /Applications
   ```
   Downloading it in a browser instead marks the app as quarantined, and macOS refuses to start a
   quarantined app that is not notarized. Clear it before the first run:
   ```
   xattr -dr com.apple.quarantine /Applications/mousemaster.app
   ```
   Or let macOS refuse it once, then allow it under **System Settings > Privacy & Security >
   Security**, where an **Open Anyway** button appears for it.
3. Run it from a terminal, as root, which the virtual HID device requires. The configuration is
   read from the working directory, so start it from where you put it:
   ```
   cd /Applications && sudo mousemaster.app/Contents/MacOS/mousemaster
   ```
4. Grant the permissions macOS asks for, under **System Settings > Privacy & Security**. They are
   granted to the terminal you run mousemaster from rather than to mousemaster itself, so they
   survive replacing mousemaster.app with a new build. Quit and reopen that terminal after
   granting, then run mousemaster again.
   - **Input Monitoring**, to read the keys you press. Always needed.
   - **Accessibility**, only for UI hints (`hint.type=ui`).
   - **Screen Recording**, only for zoom (`mode.zoom`).

## Usage

### Default configuration (neo-mousekeys-ijkl)

The recommended configuration uses the following key bindings:

- **Activate**: Press _leftalt + e_
- **Target practice**: Press _leftalt + capslock_ to open/close
- **Deactivate**: Press _q_ or _p_
- **Mouse movement**: Use _i_ (up), _j_ (left), _k_ (down), _l_ (right)
- **Mouse buttons**: _;_ (left), _rightshift_ (middle), _'_ (right)
- **Grid mode**: Press _g_
- **Hint mode**: Press _f_
- **UI Hint mode**: Press _leftalt + f_
- **Screen selection**: Press _c_

![neo-mousekeys-ijkl layout](https://github.com/user-attachments/assets/5e0aa96d-96f2-4349-9b2f-26dcca4933c0)

For a complete reference, see the [neo-mousekeys-ijkl documentation](configuration/neo-mousekeys-ijkl.md).

### Target Practice Side Program

The repository also includes a small standalone trainer for practicing
Mousemaster's hint mode (`f`). It opens a transparent full-screen overlay, randomly
places and sizes target boxes, and shows compact timing/accuracy feedback near the box.

With the bundled configurations, _leftalt + capslock_ opens target practice (and closes it again if it is already open). The practice overlay does not capture practice-specific keyboard shortcuts; use Mousemaster's configured shortcuts normally while practicing. The binding is configurable with the `target-practice` command, for example:

```properties
key-alias.targetpractice.us-qwerty=capslock
target-practice-mode=normal-mode
idle-mode.target-practice=+enablemod +targetpractice | _{enablemod} +targetpractice
normal-mode.target-practice=+enablemod +targetpractice | _{enablemod} +targetpractice
```

The macOS custom configuration also binds _alt + shift + capslock_ to
`target-benchmark`. Benchmark mode runs 40 matched targets with the physical mouse,
then repeats a mirrored copy of the same path with Mousemaster. Mirroring preserves
target sizes and travel distances without revealing the second round's exact target
locations in advance. Move into the target labeled `S` to start each round; the setup
move is not timed. A side-by-side timing and accuracy comparison appears when both
rounds finish. Set `target-practice.benchmark-trials` to change the number of targets
in each round.

Build the standard jar, then run the trainer entry point:

```powershell
$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.11.10-hotspot'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
.\mvnw.cmd package
java -cp target\mousemaster-91-jar-with-dependencies.jar mousemaster.TargetPracticeApplication
```

Useful options:

```powershell
java -cp target\mousemaster-91-jar-with-dependencies.jar mousemaster.TargetPracticeApplication --trials=30 --target-size=96 --csv=target-practice.csv
java -cp target\mousemaster-91-jar-with-dependencies.jar mousemaster.TargetPracticeApplication --benchmark --trials=40 --csv=target-benchmark.csv
```

While it is running, use Mousemaster's normal shortcuts (for example `f` for hint mode) to reach each target. The overlay is a normal frameless transparent full-screen window with only the target box and compact stats visible. It captures mouse clicks while it is in front, but it is not topmost by default, so switching focus to another window lets that window receive the mouse. There are no practice-specific keyboard shortcuts to conflict with your configuration. `--target-size` is the maximum box size; each target is randomized up to that size.

## Features

1. **Combos and key remapping**: Define combos (key sequences, chords, timed holds, taps, tap-dances, and more) to trigger commands, switch modes, or remap keys. See the [combo reference](configuration/combo-reference.md).
2. **Modes**: Each mode has its own combos and its own hint, grid, indicator and zoom settings, and can inherit properties from other modes.
3. **Continuous mouse movement**: Move the cursor, click, scroll, and drag, all from the keyboard.
4. **Hint navigation**: Cover the screen with a grid of labeled hints, type a label to jump the cursor there.
5. **UI hint navigation**: Label buttons, links, and text fields in the active window.
6. **Recursive grid navigation**: Divide the screen into 2x2 sections, shrink with each key press or snap to the grid's edges to reach a precise position.
7. **Zoom**.
8. **App-specific behavior**: Restrict combos to specific apps, so the same keys behave differently depending on the focused app.
9. **Cursor indicator**: Custom shape, color, outline, shadow, text label, changes per mouse state.
10. **Position history**: Save cursor positions, jump back to them later.
11. **Live configuration**: All configuration lives in a single file that is automatically reloaded when saved.

mousemaster provides low-level primitives (modes, combos, commands, macros, key aliases) that you compose to build the exact behavior you want. See the [configuration reference](configuration/configuration-reference.md).

## Contributing

Contributions to mousemaster are welcome! 

- **Share a configuration**: If you have ideas for a new or improved configuration that you would like to share, open an issue or join the [Discord](https://discord.gg/GSB6MaKb2R).

- **Cross-platform support:** mousemaster supports Windows and macOS. The remaining work is Linux, for which the overlay is already cross-platform and only input handling is left.
  If you're interested in helping extend mousemaster to these platforms, your contributions are very welcome. Please open an issue or join the Discord to get involved.

If you enjoy mousemaster, consider making a [donation](https://ko-fi.com/petoncle) or stop by the Discord to show your support!
