# Signed builds and TestFlight

For a more detailed, Linux-friendly walkthrough, open [the step-by-step HTML
setup guide](testflight.html) in your browser.

The `TestFlight (manual)` workflow is opt-in and must be configured before
running. It archives the app, exports an IPA and uploads it to App Store
Connect; it does not release the app publicly.

1. Register an explicit iOS App ID in Apple Developer and create an app
   record in App Store Connect using the same bundle ID.
2. Obtain an Apple Distribution certificate (including its private key in
   an encrypted `.p12`) and an App Store distribution provisioning profile
   for that bundle ID.
3. Create an App Store Connect API key with permission to upload builds.
4. Create a GitHub Actions environment named `testflight`. Consider requiring
   an approval before the workflow can run.
5. Configure these environment variables and secrets in GitHub:

| Variable | Value |
| --- | --- |
| `APPLE_TEAM_ID` | Apple Developer team ID |
| `APP_BUNDLE_ID` | Registered bundle identifier |

| Secret | Value |
| --- | --- |
| `IOS_DISTRIBUTION_P12_BASE64` | Base64-encoded distribution `.p12` |
| `IOS_DISTRIBUTION_P12_PASSWORD` | Password for the `.p12` |
| `IOS_PROVISIONING_PROFILE_BASE64` | Base64-encoded distribution `.mobileprovision` |
| `ASC_KEY_ID` | App Store Connect API key ID |
| `ASC_ISSUER_ID` | App Store Connect API issuer ID |
| `ASC_PRIVATE_KEY` | Contents of the API `.p8` file |

Do not commit signing material or send it through chat. Enter secrets directly
in GitHub. The workflow uses a temporary signing keychain on a hosted runner.

Once the regular CI build passes, manually run the workflow from GitHub Actions.
After Apple processes the upload, assign the build to your internal TestFlight
testing group. Build numbers use the GitHub workflow run number.

The app is still an unvalidated prototype. Start with your own device and
review distribution terms and GPL obligations before distributing to others.
