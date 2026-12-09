# OnePulse Texting

OnePulse Texting is VAOne Agency's version of **SMS Gateway for Android**
(https://github.com/capcom6/android-sms-gateway), used under the Apache License 2.0.
The original license is in `LICENSE`, and the original copyright notices in the source remain in place.

## Changes made by VAOne Agency (December 2026)

- Renamed the app to "OnePulse Texting" with its own app ID (`com.vaoneagency.onepulse.texting`) and icon.
- Removed Google Firebase. The app connects only to the OnePulse server over its direct connection (SSE).
- The default server address is `https://sms.onepulsecrm.com/api/mobile/v1`.
- Replaced the original project's cloud address and policy link in the app's text.
- Replaced the build workflows with `.github/workflows/onepulse-build.yml`.

Changed files: `build.gradle`, `app/build.gradle`, `app/src/main/AndroidManifest.xml`,
`services/PushService.kt`, `modules/gateway/GatewaySettings.kt`, `res/xml/cloud_server_preferences.xml`,
`res/values*/strings.xml`, `res/values/ic_launcher_background.xml`, launcher icons.
