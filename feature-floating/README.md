# :feature-floating — floating mic + Accessibility door (spike pending)

HumType mode: a small mic button floats beside the user's *existing*
keyboard, backed by an Accessibility service. Explicit opt-in only
(Accessibility enable + overlay permission + microphone FGS).

## Shape to build (from HumType evidence, monoliths removed)

- **Accessibility service** hosts the bubble view (`TYPE_APPLICATION_OVERLAY`),
  tracks the focused editable field, and performs insertion via an
  `AccessibilityInputConnection` (HumType obtains one via the fake-IME
  `onCreateInputMethod()` trick) — ranked sinks with explicit results:
  a11y commit → paste → copyable panel.
- **Capture host:** a `microphone` foreground service owns the mic session
  and the recognizer cache (single active session, shared with the IME
  door through the one coordinator — never double-load a model).
- **Target guard:** snapshot at trigger time (package/window/field/editor
  session), generation-bound single-spend commit, refuse protected fields
  (password/PIN/phone/incognito/sensitive apps), moved-field ⇒ keep result,
  offer Insert/Copy briefly.
- **Bubble:** draggable, snaps to edges, size/opacity settings, hides when
  locked / no eligible field / own IME voice-bar already showing.

## Gating spike

Starting a microphone FGS from an overlay tap on API 34–36 (Pixel +
Samsung) is undecided platform behaviour. Spike it (with the crash-impact
and Sherpa-load spikes) before building any floating UI here.
