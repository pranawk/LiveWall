# LiveWall < Lock-Only Live Wallpaper >

A `WallpaperService` that shows a **video on the lock screen** and a **static image on the home screen** — on devices where Android does not natively support that combination.

The core limitation this project addresses is that **Android 13 and earlier do not support live wallpapers only on the lock screen**. The operating system applies a `WallpaperService` to both the home and lock screens as a single unit, and there is no public API to run a live wallpaper on the lock screen independently[reference:0][reference:1]. This README explains that constraint, how the service works around it, and what you need to run the project.

## The Android limitation

Android has allowed live wallpapers since Android 2.0, but until Android 14 the same live wallpaper engine was shared by the home and lock screens. You could set a *static* image for the lock screen separately from the home screen, but a live wallpaper always appeared on both.

- **`WallpaperManager.FLAG_LOCK`** exists and lets you target the lock screen for **static** wallpapers, but for live wallpapers the public APIs either return `null` or do not support it. As one API reference puts it: *"For live video wallpapers, lock-only is unsupported on Android public APIs"*[reference:2].
- **`WallpaperManager.getDrawable(FLAG_LOCK)`** returns `null` when there is a live wallpaper on the lock screen or when the lock screen and home screen share the same wallpaper engine — a direct consequence of the same limitation[reference:3].
- **Android 13** specifically has no independent lock-screen live wallpaper support. The internal `isLockscreenLiveWallpaperEnabled()` method added during that cycle was *"just a stub method that always return[s] false"* in Android 13[reference:4].

Android 14 introduced the "independent lock screen live wallpaper" feature and a new method, `setWallpaperComponentWithFlags()`, that system apps with the `SET_WALLPAPER_COMPONENT` permission can use to set a live wallpaper on the home screen, the lock screen, or both[reference:5]. That is the first public mechanism for lock-screen-only live wallpapers, and it is still not available on Android 13 or below.

## How this project works around it

Because Android 13 and earlier cannot keep a live wallpaper *off* the home screen, this project does not try to make the system do that. Instead, **one wallpaper engine decides what to draw based on the current keyguard state**.

The service checks `KeyguardManager.isKeyguardLocked` on every frame:

- **Lock screen showing → draw the video.** The engine starts a `MediaPlayer`, feeds a `SurfaceTexture`, and renders the decoded frames with OpenGL ES. The video plays once from frame 0, then holds the final frame.
- **Home screen → draw the static image.** The render loop stops, the `MediaPlayer` is released, and a single textured quad is drawn. CPU usage on the home screen is effectively zero.

This means the *system* still believes a live wallpaper is applied to both screens, but on the home screen it is drawing a still image — which is exactly the user-visible result this project is after. The trade-off is that this is a software workaround, not a system-level feature: any other app that inspects the wallpaper will see a live wallpaper on both screens, and the static image is not a real "home screen wallpaper" that the system can replace independently.

### Android 14 and later

On Android 14+, the system can run a separate live wallpaper engine for the lock screen. This project still works there — it will behave the same way (video on lock, static image on home) — but the platform now has native support for the concept if you want to use the official API instead of the keyguard-state approach.

