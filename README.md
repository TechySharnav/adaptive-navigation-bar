# Adaptive Navigation Bar

**Bundle version: 1.0.3**

Experimental, independent YouTube patch to use alongside **official Morphe Patches**. This is not an official Morphe project, fork, or replacement for the original bundle.

## Targets and limitations

- Designed against the stable Morphe Patches **v2.5.0** and **v2.4.0** navigation-bar and player-state extension interfaces. The patch detects the two upstream blur implementations using bytecode hooks rather than assuming the SDK 34 guard is always present.
- Android 12 (API 31), 12L (32), and 13 (33). Android 11 and earlier, and Android 14 and later, retain upstream blur behaviour.
- This is source code for an experimental build, not an already-compiled or device-tested APK or MPP. The earlier 1.0.2 behaviour was confirmed on the user’s device; 1.0.3 still needs GitHub Actions compilation, actual patch application and device testing with Morphe v2.5.0.
- The YouTube app version is governed by the official selected patches; use a version supported by your official Morphe bundle. The supplementary patch refuses to proceed if expected bytecode hooks or the official patch marker are absent.
- **v1.0.3 / Morphe v2.5.0:** the custom Translucent style retains the v1.0.2 live native blur capture while browsing, rather than inheriting the new surface-filtered capture. The main-player state gate remains stricter than Morphe’s (including a minimized or paused player). The official motion and nested backdrop recording guards are retained, and a second adaptive gate is checked immediately before capture. A recursive capture is suppressed; a Java capture exception disables live blur until restart. The official surface-filtered path remains unchanged for other styles and Android versions; glass menus and miniplayer glass are not modified. This intentionally restores the prior browse renderer and is not a guarantee against native rendering crashes.
- Device rendering implementations can differ. Feed thumbnail previews no longer block blur merely because they use a live SurfaceView or TextureView. Since v1.0.2, both the early player-state callback and the ongoing state check explicitly allow `PlayerType.NONE` and `PlayerType.INLINE_MINIMAL` (Home feed playback). Blur is allowed in these states if Shorts is closed and the hardware-rendered navigation bar is visible. Any active, sliding, hidden, or unknown main player state still blocks blur immediately, including before the main player becomes visible. The early player-state hook and 450ms settle delay are retained.
- The native blur switch is immediate. The outgoing animation is a fade from the unblurred native backdrop into solid theme colour, not a live blurred crossfade while video is active. The incoming animation fades the opaque layer away over native blur. The capsule's exterior stays transparent by design. The opaque fill uses Morphe's themed app background (`ThemeUtils.getAppBackgroundColor()`), including custom themes; if unavailable, it uses the activity background. It is composited over the glass tint and sheen, before the selection indicator and rim.
- This does not guarantee crash-free behaviour, because player lifecycle events and graphics work can race. Back up your settings and keep access to a known-good official build.

## Updating an existing repository

Extract this revision over the existing repository (preserve its `.git` directory), then run:

```cmd
git add .
git commit -m "fix: Preserve adaptive blur with Morphe 2.5.0 (v1.0.3)"
git push
```

The workflow will build `patches-1.0.3.mpp`. The repository-owned `VERSION` file sets the bundle version in the Gradle template on every build, and the workflow checks the generated filename against that version. Replace the old local patch source with the new MPP, then patch a clean supported YouTube APK with both bundles as before.

## Build entirely with GitHub Actions

1. Create a new, empty repository on GitHub (private is fine) with default branch `main`.
2. Extract this ZIP. Upload **all contents**, including the hidden `.github` folder, to that repository. The repository root must contain `README.md`, `VERSION`, `overlay/`, `tests/`, `scripts/` and `.github/workflows/build.yml`.
3. The workflow runs on pushes to main. You can also go to **Actions > Build adaptive navigation bar patch > Run workflow**.
4. The workflow downloads a clean official Morphe patches template, installs JDK 21, runs the policy tests, copies in the custom source, removes example sources, preserves injected method names with ProGuard rules, then executes `./gradlew :patches:buildAndroid --no-daemon --stacktrace`.
5. When successful, the run has an artifact called **adaptive-navigation-bar**. Download and extract it; it contains the `.mpp`, `VERSION`, and the template revision used for that build. This workflow creates artifacts, not public GitHub releases.

No local Gradle or Android SDK is necessary. The workflow records the template SHA; after your first successful build, pin that SHA as the workflow dispatch input (or edit the main default) for reproducibility.

### If GitHub Packages denies access

The template resolves its Gradle plugin and patcher from the Morphe GitHub Packages registry. The workflow tries the automatic repository token by default. If the Gradle log reports authentication errors, create a **classic personal access token with read:packages only**, and add the following repository secrets in Settings > Secrets and variables > Actions:

- `MORPHE_PACKAGES_USER`: your GitHub username
- `MORPHE_PACKAGES_TOKEN`: the token

Never commit tokens, put them in the source files, or share them in a log. See [Morphe setup documentation](https://github.com/MorpheApp/morphe-documentation/blob/main/docs/morphe-development/1_setup.md).

### Upload using Git (optional)

Run from the extracted archive root (replace YOUR_USERNAME):

```bash
git init -b main
git add .
git commit -m "Initial adaptive navigation bar patch"
git remote add origin https://github.com/YOUR_USERNAME/adaptive-navigation-bar.git
git push -u origin main
```

GitHub compiles the software. Git here is just for uploading the source.

## Apply the patch

In Morphe Manager, add the built `.mpp` under **Patch sources > Add source > Local** and retain the official v2.5.0 source (v2.4.0 also supported by the legacy hook). Switch to **Expert mode** and select patches from both bundles (Simple mode picks a single source). Alternatively, Morphe Desktop supports local files and multiple bundles via its Sources page or repeated `-p` arguments. Apply both to an unmodified, officially supported YouTube APK in a single operation. See the [Manager patch sources documentation](https://github.com/MorpheApp/morphe-manager/blob/main/docs/patch-sources.md) and [Expert mode documentation](https://github.com/MorpheApp/morphe-manager/blob/main/docs/patching-expert-mode.md).

- Select the official **Navigation bar** patch and normal dependencies; also select **Adaptive navigation bar blur (Android 12–13)**. The custom patch is opt-in.
- In the patched YouTube's navigation bar settings, choose the official **Translucent** style; enable Glass navigation bar if you prefer the rounded capsule. Do not choose Opaque or Transparent; that would opt out of the adaptive behaviour by changing other upstream layout and rendering flags.
- Restart YouTube if Morphe settings require it.
- Do not install this over a previously patched APK using a different signature. Retain the existing installation and/or your original signing key/backup as appropriate.

The custom patch's finalization runs after selected patches have executed. It amends the official extension's blur gate (and, on v2.5.0, the capture source for the selected adaptive style only) and paints an animated theme-colour overlay inside registered navigation capsules, after their normal fill and sheen. The native glass drawable, layout, tabs, border, indicator and miniplayer glass remain intact; the ordinary non-glass bar retains its background wrapper. It does not include any of the other official patches.

## Behaviour and tests

| Scenario | Expected result |
| --- | --- |
| Cold start | Solid background until the clear interval ends |
| Home, search, subscriptions (including autoplaying thumbnail previews) | Blur while main player is idle |
| Open or pause a video | Immediate native blur off; 160ms ease-to-opaque |
| Drag player repeatedly and very slowly | Remain opaque |
| Active miniplayer, even paused | Remain opaque |
| Shorts | Remain opaque |
| Close main player (even if a thumbnail preview continues) | 450ms settle, then 240ms ease-to-blur |
| Return to player mid-fade | Immediately stop native blur; reverse animation from current opacity |
| Unrecognised player state | Stay opaque until known idle |
| Light and dark theme | Theme-dependent solid background |
| Android 14+ | No custom override |

Test both regular and Glass navigation bars, light and dark themes, gesture and three-button navigation, and slow repeated player drags on actual Android 12/13 hardware. Check that toggling feed thumbnail previews does not interrupt blur while the main player is idle, then verify repeated transitions into and out of the miniplayer. If the main player is open or its state is unknown, the bar must remain opaque regardless of feed previews.

### Diagnose a bar that still looks solid

With USB debugging and ADB, run:

```cmd
adb logcat -c
adb logcat -s AdaptiveNavBar:I AndroidRuntime:E
```

Open YouTube on Home with inline video previews enabled, wait two seconds, scroll through thumbnails while they autoplay, open a video, drag into the miniplayer, then close the player. The logs identify the exact player-state changes (including `NONE` / `INLINE_MINIMAL`), the main-player/Shorts gate, whether the adaptive native blur gate returns ON or OFF (v2.5.0 may additionally deny blur in an upstream recording or motion guard), the original glass backdrop drawable class and the resolved opaque colour. If the gate is ON but no blur appears, or there is no native blur query, the actual native backdrop needs investigation on that YouTube/device combination. A single screenshot cannot establish whether the native blur path is being called.

Use an AndroidRuntime crash trace if the original crash still occurs. If you hit a crash, uninstall or repatch **without** the adaptive patch rather than repeatedly triggering the unsafe rendering path.

## Source

- `AdaptiveNavigationBarPatch.kt`: bytecode hook and version/shape validation in a separate bundle.
- `AdaptiveNavigationBar.java`: guarded main-player state and background management.
- `BlurPolicy.java`: independent monotonic-clock state machine.
- `tests/BlurPolicyTest.java`: tests covering `NONE` / `INLINE_MINIMAL` transitions in both early and reported state checks, main-player opening/transition states, unknown states, startup, cooldown, immediate shutdown, opacity midpoint and animation reversal.
- `scripts/prepare-template.py`: adds the custom sources to the official GitHub build template and sets its Gradle version from `VERSION`.

Animation constants are in `BlurPolicy.java`. The 450ms delay is a conservative starting point, not a device-measured safe threshold.

Morphe v2.5.0 reintroduced blur in [PR #5688](https://github.com/MorpheApp/morphe-patches/pull/5688). The original upstream change and its rationale are [here](https://github.com/MorpheApp/morphe-patches/commit/0b7ea38dfda45e19becd298a9598f55c825d28dd). Build tooling uses the [official template](https://github.com/MorpheApp/morphe-patches-template). This independent project does not contain copies of the upstream patches.
