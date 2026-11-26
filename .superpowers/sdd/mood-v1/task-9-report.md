# Task 9 Report: Persistent MiniPlayer, NowPlaying (Dynamic Palette), QueueBottomSheet & Notification Permission

## Summary
Implemented MOOD V1's persistent playback controls, full-screen Now Playing screen with dynamic artwork palette extraction, active queue bottom sheet, and Android 13+ notification permission flow:

- **`PlayerViewModel` (`app/src/main/java/com/mood/app/feature/player/PlayerViewModel.kt`)**: Combines `PlayerRepository.playbackState`, `LibraryRepository.observeLikedTrackIds`, `DownloadRepository.observeDownloadStates`, `LibraryRepository.observePlaylists`, and scrubber drag state (`isDraggingScrubber`, `dragPositionMs`) into `PlayerUiState`. Exposes `displayPositionMs` so periodic playback ticks do not snap the scrubber back while dragging, and emits one-shot snackbar messages via `Channel` (`events`) on download restrictions, playlist updates, or playback errors.
- **`ArtworkPaletteExtractor` (`app/src/main/java/com/mood/app/feature/player/ArtworkPaletteExtractor.kt`)**: Extracts dominant and vibrant swatches via Coil 3 `SingletonImageLoader` and `androidx.palette:palette-ktx`, applies luminance-adaptive darkening for WCAG contrast, preserves the last resolved palette while loading, animates color transitions with `animateColorAsState`, and provides a 24-stop smoothstep vertical gradient brush (`smoothVerticalGradientBrush`).
- **`MiniPlayerBar` (`app/src/main/java/com/mood/app/feature/player/MiniPlayerBar.kt`)**: Docked mini-player bar rendered in `MainScaffold.miniPlayerContent` above `NavigationBar` whenever `currentTrack != null` and not on `MoodRoute.NowPlaying`, featuring artwork, track metadata, play/pause/buffering indicator, skip-next button, and a thin progress bar.
- **`NowPlayingScreen` (`app/src/main/java/com/mood/app/feature/player/NowPlayingScreen.kt`)**: Edge-to-edge full-screen player (`statusBarsPadding` + `navigationBarsPadding`) with dynamic palette gradient background, 0f..1f fraction scrubber with local drag state + `onValueChangeFinished` seek commit, `Locale.US` duration formatting, transport controls (shuffle, previous, play/pause, next, repeat), like/download/add-to-playlist actions, and queue sheet trigger.
- **`QueueBottomSheet` (`app/src/main/java/com/mood/app/feature/player/QueueBottomSheet.kt`)**: `ModalBottomSheet` using zeroed `contentWindowInsets` with explicit navigation-bar bottom spacing, `hide()`-before-dismiss animations, stable `${index}_${track.id}` keys, current-track highlighting, and tap-to-jump playback (`playQueue(queue, index)`).
- **`NotificationPermissionEffect` (`app/src/main/java/com/mood/app/ui/permissions/NotificationPermissionEffect.kt`)**: Requests `Manifest.permission.POST_NOTIFICATIONS` once per session on Android 13+ (`Build.VERSION_CODES.TIRAMISU`) when playback or an offline download starts, remaining non-blocking if declined.
- **Navigation & Activity Wiring (`MainActivity.kt`, `MoodNavHost.kt`, `app/build.gradle.kts`)**: Added `libs.androidx.palette.ktx` and wired `PlayerViewModel`, `NotificationPermissionEffect`, `MiniPlayerBar`, and `NowPlayingScreen` into `AuthGate`, `MainScaffold`, and `MoodNavHost`.

## Verification
- **TDD Red Phase**: `.\gradlew.bat :app:testDebugUnitTest --tests "com.mood.app.feature.player.PlayerViewModelTest" --console=plain` failed before implementation (`Unresolved reference 'PlayerViewModel'`).
- **Full Build & Test Verification**: `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain` passed (`BUILD SUCCESSFUL`), with:
  - `PlayerViewModelTest`: 4/4 passed (`playerViewModel_combinesPlaybackLikeAndDownloadStateIntoUiState`, `playerViewModel_seekPreviewDoesNotSnapBackWhileDraggingSlider`, `playerViewModel_onDownloadClick_whenNotAllowed_emitsSnackbarMessage`, `playerViewModel_onJumpToQueueIndex_playsQueueAtSelectedIndex`)
  - All unit test suites (9 suites, 59 tests total): 0 failures, 0 errors, 0 skipped
  - `app/build/outputs/apk/debug/app-debug.apk` built cleanly.

## Fix Round 1
1. **Post-release scrubber retention (`PlayerViewModel.kt`, `NowPlayingScreen.kt`, `PlayerViewModelTest.kt`)**:
   - Added `pendingSeekTargetMs` to `ScrubberState` / `PlayerUiState` so `displayPositionMs` retains the committed seek position after `onScrubCommit()` until `playbackState.positionMs` catches up within `1500ms` (or times out after `1500ms` / track change).
   - Added matching `pendingCommitMs` retention inside `NowPlayingScreen`'s `PlaybackScrubber` so releasing the thumb never flickers back during the `StateFlow` `combine` dispatch frame.
   - Added `playerViewModel_postReleaseSeekRetention_holdsCommittedPositionUntilPlayerCatchesUp` in `PlayerViewModelTest.kt`.
2. **Responsive NowPlaying viewport layout (`NowPlayingScreen.kt`)**:
   - Replaced the non-scrollable fixed-aspect artwork layout with a `BoxWithConstraints` responsive layout: side-by-side artwork + controls on landscape/wide viewports, scrollable compact layout when height `< 560.dp`, and `weight(1f, fill = false)` + `aspectRatio(1f, matchHeightConstraintsFirst = true)` on portrait viewports, sharing a single `NowPlayingControlsSection`.
3. **Verification after fixes**:
   - `.\gradlew.bat :app:testDebugUnitTest --tests "com.mood.app.feature.player.PlayerViewModelTest" --console=plain` -> `BUILD SUCCESSFUL` (5/5 passed).
   - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain` -> `BUILD SUCCESSFUL` (all 60 unit tests pass with 0 failures/errors/skipped; `app-debug.apk` built cleanly).

## Fix Round 2
1. **Landscape horizontal space reservation (`NowPlayingScreen.kt`)**:
   - Raised the side-by-side landscape threshold from `maxWidth >= 480.dp` to `maxWidth >= 600.dp` (falling back to the scrollable compact vertical layout below `600.dp`).
   - Bounded `artworkSize` in landscape to `minOf(maxHeight - 88.dp, maxWidth - 340.dp).coerceIn(120.dp, 280.dp)` so `NowPlayingControlsSection` always receives at least `268.dp` width (`600 - 48 (padding) - 24 (gap) - 260`).
2. **Verification after fix**:
   - `.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug --console=plain` -> `BUILD SUCCESSFUL` (all 60 unit tests pass with 0 failures/errors/skipped; `app-debug.apk` built cleanly).
