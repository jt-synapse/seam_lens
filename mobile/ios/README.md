# SeamLens for iOS

Open `SeamLens.xcodeproj` in Xcode. Select an iPhone simulator and the **SeamLens Fixture** scheme, then choose **Run**. The offline sample opens a ranked result, supports a bodice refinement, displays the cover and available technical drawings, and previews the maker edition. Fixture responses and artwork come from the repository’s shared synthetic catalog.

## Use a backend

| Scheme | Behavior |
| --- | --- |
| SeamLens Fixture | Bundled sample and artwork. Local filters operate on the bundled records. |
| SeamLens Staging | Real HTTP requests. The default origin is the Mac’s local demo at `http://127.0.0.1:3100` when running in the iOS simulator. Set `SEAMLENS_ORIGIN` on the app target to use your HTTPS staging origin. |
| SeamLens | Production configuration. The archive validates the Release `SEAMLENS_ORIGIN`. Supply an HTTPS origin with a host and optional port. |

For the live simulator demo, start Docker and run `bun run demo` at the repository root. In staging or production the app supports the camera, photo library, cropping, direct image links, all four garment regions, project filters and maker redirects. Photo selection and cropping stay on the device until the user agrees to send the prepared image for analysis. The simulated camera has limited capabilities. Exercise capture and permission denial on a physical phone. On a physical phone use a reachable HTTPS staging deployment.

## Verify

The checked-in Xcode project has no external Swift dependencies. XcodeGen is optional. Run `xcodegen generate` in this directory after changing `project.yml`. Xcode 27.2 and the iOS 27.2 simulator are used for the commands below. The deployment target is iOS 17. Substitute a simulator available on your Mac where needed.

```sh
xcodebuild -project SeamLens.xcodeproj -scheme 'SeamLens Fixture' \
  -destination 'platform=iOS Simulator,name=iPhone 18 Pro,OS=27.2' \
  -parallel-testing-enabled NO test

xcodebuild -project SeamLens.xcodeproj -scheme 'SeamLens Staging' \
  -destination 'platform=iOS Simulator,name=iPhone 17,OS=27.2' \
  -only-testing:SeamLensTests/DiscoveryTests/testStagingSampleUsesOneSession \
  -only-testing:SeamLensTests/DiscoveryTests/testStagingPreparedPhotoAndFocusUseSameSession test
```

Fixture JSON and images are excluded from Staging and Release app resources. The test bundle owns its own copies. The second command expects the local seeded demo and checks a real gallery, sample search, cropped synthetic photo upload and refinement with the original session ID. The first suite checks the shared response envelopes, crop metadata, multipart fields, maker attribution, expiry recovery, rate limiting and the sample-to-maker UI.

## Beta distribution

Choose Steph’s publisher team and an available application identifier in Signing & Capabilities. The checked-in identifier is a development placeholder. Set a hosted HTTPS origin in the selected configuration, verify the privacy disclosures and maker destinations, then archive for **Any iOS Device** and distribute the signed archive through App Store Connect to TestFlight. Test a camera capture, photo-library selection, interrupted upload, VoiceOver, Dynamic Type and the correct maker edition on a physical phone before inviting testers.

To verify an unsigned Release archive locally, use an illustrative HTTPS origin. Set a real service origin and publisher signing settings when preparing a distributable build.

```sh
xcodebuild -project SeamLens.xcodeproj -scheme SeamLens \
  -destination 'generic/platform=iOS' -archivePath /tmp/SeamLens.xcarchive \
  CODE_SIGNING_ALLOWED=NO SEAMLENS_ORIGIN=https://catalog.example archive
```
