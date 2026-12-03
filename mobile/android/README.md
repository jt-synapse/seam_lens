# SeamLens for Android

Open this folder in Android Studio. The Kotlin and Compose app targets Android 16 (API 36) and supports Android 9 (API 28) onward. Use JDK 17 or 21, Android SDK 36, and the checked-in Gradle wrapper. The application IDs under `studio.seamlens.mobile` are provisional until Steph chooses the publishing entity.

## Try the offline app

Select the **fixtureDebug** build variant or run from this folder with a connected phone or emulator:

```sh
./gradlew :app:installFixtureDebug
adb shell am start -n studio.seamlens.mobile.fixture/studio.seamlens.mobile.MainActivity
```

Tap **Square-Neck Puff Midi**, switch to **Bodice and neckline**, and compare the cover with the front or back drawing. Open a maker preview to see the selected edition. The fixture variant reads the shared gallery and ranked responses from `contracts/mobile/v1/` and bundles their referenced catalog images at build time. Selecting a personal photo in this mode opens the crop and consent flow and then displays the recorded sample search. Its two focus choices match the recorded queries.

## Use a live service

Build staging with the public origin of the deployed SeamLens backend. The app reads its catalog and search responses through the existing HTTP API. It sends approved photos as metadata-free JPEGs and opens tracked maker URLs in the user’s browser. Provider and database credentials stay on the backend.

```sh
./gradlew :app:installStagingDebug -Pseamlens.stagingOrigin=https://your-staging-host.example
```

For the disposable local demo, start the backend on the Mac at port 3100. Forward the port to your emulator and use the staging debug build. Its network policy permits cleartext only for the named loopback/emulator hosts.

```sh
adb reverse tcp:3100 tcp:3100
./gradlew :app:installStagingDebug -Pseamlens.stagingOrigin=http://127.0.0.1:3100
```

## Run checks

```sh
./gradlew :app:testFixtureDebugUnitTest :app:lintFixtureDebug :app:assembleFixtureDebug
./gradlew :app:connectedFixtureDebugAndroidTest
./gradlew :app:connectedStagingDebugAndroidTest -Pseamlens.stagingOrigin=http://127.0.0.1:3100 -Pandroid.testInstrumentationRunnerArguments.class=studio.seamlens.mobile.LocalServiceTest
```

The staging test expects the disposable demo’s synthetic catalog. For hosted acceptance, compare Steph’s approved photos and chosen pattern views on real hardware, confirm click attribution on the backend, and measure upload and refinement timings over a mobile connection.

## Prepare a Play internal release

Use a publisher-controlled Play Console account and confirm the package name before its first registration. Set the production API origin and set the version code and version name for the release. To generate the unsigned bundle for signing:

```sh
./gradlew :app:bundleProductionRelease -Pseamlens.productionOrigin=https://your-production-host.example
```

Find the bundle in `app/build/outputs/bundle/productionRelease/`. In Android Studio choose **Build → Generate Signed Bundle / APK → Android App Bundle**, select **productionRelease**, and use the publisher’s upload key. Set `seamlens.productionOrigin` in your user Gradle properties when building from the IDE. Keep signing materials in the publisher’s key store. Upload the signed bundle to Play Console internal testing after verifying the origin and completing the store privacy disclosures. A fixture APK for local installation is generated under `app/build/outputs/apk/fixture/debug/`.
