# User custom configuration for mousemaster ([user-custom.properties](user-custom.properties))

(Refer to [configuration-reference.md](configuration-reference.md) for documentation on the complete list of configuration properties.)

## Overview

- Press _alt + e_ to activate.
- Press _alt + capslock_ to open/close target practice.
- Press _w_, _a_, _s_, _d_ to move the mouse. Hold _alt_ with the same keys to send arrow keys.
- Press _i_ to deactivate.
- The active keyboard layout is forced to _us-qwerty_ to prevent focus changes from reloading the configuration.

![User custom key map](user-custom-keymap.svg)

## Windows shortcuts

Shift, Ctrl and the Windows key reach the active app immediately. In modes with Alt bindings,
Mousemaster waits for the next key or mouse action before sending Alt to Windows. Hold either
Alt and press W, A, S or D for plain arrow keys. Keep holding Alt and press Tab or click to
use the native shortcut. Tapping Alt on its own still activates the app's menu.

Other shortcuts such as Ctrl+C, Shift+Tab, Ctrl+Shift+T and Alt+I/J/K/L pass through. Explicit bindings
such as Shift+M, Shift+G, Alt+E, Alt+F, Alt+W/A/S/D and the @ macro commands take priority.

## Normal Mode (hold _alt_ then press _e_)

- Press mouse buttons with _m_ (left button), _,_ (middle button), _._ (right button).
- Hold _shift_, _ctrl_ or both while pressing _m_ for a modified left click. Hold _m_ to drag.
- Toggle left mouse button with _n_.
- Click then deactivate with _b_.
- Scroll vertically with _j_ (down) and _k_ (up).
- Scroll horizontally with _h_ (left) and _l_ (right).
- Tap _g_ twice within 400 ms to jump to the beginning of the active page or document. Press _Shift + G_ to jump to the end.
- Jump forward (teleport) by holding _'_ while moving.
- Slow down mouse and scroll movement by holding _capslock_ or _;_ while moving.
- Hold _/_ for extra-slow movement and scrolling.
- Accelerate mouse and scroll movement by holding _tab_, _p_, or _v_.
- Hold _tab + p_ together to scroll twice as fast as either key alone. Release either key to return to fast scrolling.

## Key remappings
- In idle and normal modes, _Alt + W_ sends ↑, _Alt + A_ sends ←, _Alt + S_ sends ↓ and _Alt + D_ sends →.
- Navigate back and forward using _t_ (back) and _y_ (forward). These keys send 
_leftalt + leftarrow_ (for back) and _leftalt + rightarrow_ (for forward) to the active application. 

## Hint Mode (_f_ in normal mode)

- Display labels on the screen for direct mouse warping.
- Similar to Vimium-like browser extensions, but applicable to the entire screen.
- Trigger a second hint pass with a smaller hint grid centered around the mouse by holding _ctrl_ while selecting a hint.
- Hold _shift_ to select uppercase hint labels.
- Undo an accidental key press with _backspace_.
- A balance between hint size, number and screen space is crucial and can be configured: see `hint.font-size`, `hint.grid-max-column-count`, and `hint.grid-cell-width` in [user-custom.properties](user-custom.properties).
- Go back to normal mode with _esc_ or _backspace_.

## Hint Appearance Setup (_F10_ in normal mode)

- Open a dedicated full-screen preview of the complete F-mode hint grid. Preview updates are latest-only and are not retained in the normal screen-sized hint cache.
- Adjust font size with _up/down_, font weight with _left/right_, and outline thickness from 0 to 3.5 with _page up/page down_.
- Press _enter_ to save the values for the active screen, or _esc_ / _F10_ to cancel. All return to normal mode.
- The setup shortcut is configurable through `key-alias.hintappearancesetup`.

## UI Hint Mode (hold _alt_ then press _f_ in normal mode)

- Display labels on interactive UI elements (buttons, links, etc.) of the active window.
- Select a hint to move the mouse to that UI element.
- Undo an accidental key press with _backspace_.
- Go back to normal mode with _esc_ or _backspace_.

## Screen Selection Mode (_c_ in normal mode)

- Display one large hint label on each screen for quickly moving from one screen to another.
- Go back to normal mode with _c_, _esc_ or _backspace_.

## Vim-style macros

- Press _q_ followed by any letter to start recording that register; press _q_ again to stop.
- Press _@_ followed by a register letter to replay it.
- Press _@@_ to replay the most recently replayed register. Type it normally by keeping _shift_ held and tapping _2_ twice.
- The register letter is consumed as macro control input; it does not also activate its normal-mode binding.
- A separate badge outside the normal pointer indicator reads `RECORDING @<register>` in pink or `REPLAYING @<register>` in cyan. The pointer's normal mouse-state color and label remain unobstructed.
- Macros persist across Mousemaster restarts. Physical _alt + e_ or _ctrl + c_ stops an active replay.

## Center Mouse after Alt-Tab

- After using Alt-Tab to switch windows, the mouse is automatically centered on the newly active window.
- This works by detecting the Alt-Tab combo, waiting for _leftalt_ or _rightalt_ to be released, then waiting for the Alt-Tab menu (Explorer.EXE) to lose focus before centering the mouse.
