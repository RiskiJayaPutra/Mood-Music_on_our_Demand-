# MOOD (Music On Our Demand)

Native Android music streaming & offline download app built with Kotlin, Jetpack Compose, Material 3, Hilt, Room, Firebase, and AndroidX Media3.

## Local Setup

1. **JDK & Android SDK**
   - Requires JDK 17+ (`org.gradle.java.home` is configured in `gradle.properties`; override if your JDK path differs).
   - Requires Android SDK (`compileSdk 35`, `minSdk 26`, `targetSdk 35`).
2. **Configuration (`local.properties`)**
   - Copy `local.properties.example` to `local.properties` (git-ignored) and set:
     - `sdk.dir=<path-to-android-sdk>`
     - `JAMENDO_CLIENT_ID=<your-jamendo-v3-client-id>`
3. **Firebase (`app/google-services.json`)**
   - Place your Firebase Android config file at `app/google-services.json` (git-ignored).
   - Register your debug/release keystore SHA-1 in Firebase Console for Google Sign-In.

## Build & Test

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:assembleDebug
```
