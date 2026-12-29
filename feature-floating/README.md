# :feature-floating — floating mic + Accessibility door (v1 built, on-device spike pending)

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

## Built in v1

- `MurrscribeAccessibilityService` hosts the bubble (programmatic views,
  tap-to-toggle / hold-to-talk gesture), tracks the focused editable field,
  hides in password fields / without overlay permission / with no eligible
  field, and owns the ranked insertion sinks (`ACTION_SET_TEXT`, then
  sensitive-flagged clipboard copy).
- `FloatingCaptureService` is the `microphone` foreground capture host
  (API 34+ typed `startForeground`), records via `:audio`, closes the mic
  before transcribing through the app-registered `FloatingHost.transcriber`,
  and delivers via the accessibility service.
- `:app` registers the transcriber (shared tinyasr/fake selection) and
  links the Accessibility + overlay settings screens from MainActivity.

## Still to spike on-device

Starting the microphone FGS from an overlay tap on API 34–36 (Pixel +
Samsung) is platform behaviour that compile-time cannot prove — validate
on real devices (with the crash-impact and Sherpa-load spikes) before
calling the floating door done. Bubble insertion via `ACTION_SET_TEXT` is
likewise best-effort across apps; the copy fallback covers rejections.
