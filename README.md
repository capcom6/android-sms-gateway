<a name="readme-top"></a>

<!-- PROJECT SHIELDS -->
[![Contributors][contributors-shield]][contributors-url]
[![Forks][forks-shield]][forks-url]
[![Stargazers][stars-shield]][stars-url]
[![Issues][issues-shield]][issues-url]
[![Apache 2.0 License][license-shield]][license-url]



<!-- PROJECT LOGO -->
<br />
<div align="center">
  <a href="https://github.com/capcom6/android-sms-gateway">
    <img src="assets/logo.png" alt="Logo" width="80" height="80">
  </a>

<h3 align="center">SMS Gateway for Android™</h3>

  <p align="center">
    Turns your smartphone into an SMS gateway for sending and receiving messages via API.
    <br />
    <a href="https://sms-gate.app"><strong>Explore the docs »</strong></a>
    <br />
    <br />
    <a href="https://github.com/capcom6/android-sms-gateway/issues">Report Bug</a>
    ·
    <a href="https://github.com/capcom6/android-sms-gateway/issues">Request Feature</a>
  </p>
</div>



<!-- TABLE OF CONTENTS -->
- [About The Project](#about-the-project)
  - [Features](#features)
  - [Ideal For](#ideal-for)
  - [Built With](#built-with)
- [Installation](#installation)
  - [Build Variants](#build-variants)
  - [Prerequisites](#prerequisites)
    - [Permissions](#permissions)
  - [Installation from APK](#installation-from-apk)
  - [Build from Source](#build-from-source)
- [Getting Started](#getting-started)
  - [Local Server](#local-server)
  - [Cloud Server](#cloud-server)
    - [Device Registration](#device-registration)
    - [Unregister Device](#unregister-device)
  - [Webhooks](#webhooks)
    - [Supported Events](#supported-events)
    - [Setting Up Webhooks](#setting-up-webhooks)
- [Roadmap](#roadmap)
- [Contributing](#contributing)
- [License](#license)
- [Contact](#contact)
  - [Links](#links)

<!-- ABOUT THE PROJECT -->
## About The Project

<p align="center"><img src="assets/screenshot.png" width="360"></p>


SMS Gateway turns your Android smartphone into an SMS gateway. It's a lightweight application that allows you to send SMS messages programmatically via an API or CLI tool and receive webhooks on incoming SMS. This makes it ideal for integrating SMS functionality into your own applications or services.

### Features

📱 Core Functionality:

- 📝 **No personal information required:** Creating an account needs no email or personal details. In cloud mode the device is registered only after you sign up or sign in; in local mode you don't need an account at all!
- 📨 **Send and Receive SMS via API:** Use [our API](https://docs.sms-gate.app/integration/api/) to send messages directly from your applications or services.
- 🤖 **Support for Android 6.0 (API 23) and above:** [See Android 15 Note](https://docs.sms-gate.app/faq/general/#does-the-app-support-android-15)
- 👤 **Explicit device registration:** The device never registers itself in the background — in cloud mode you always sign up or sign in first.
- 🗑️ **Unregister device:** Remove the cloud registration from the device at any time, and sign up or sign in again whenever you need the cloud server.

💬 Message Handling:

- 📜 **Multipart messages:** Send long messages with auto-partitioning.
- 📊 **Message status tracking:** Monitor the status of sent messages in real-time.
- 📥 **Incoming messages viewer:** View all received SMS, Data SMS, and MMS messages directly in the app with organized tabs and statistics.
- 🔔 **Real-time incoming message notifications:** Receive instant SMS and MMS notifications via webhooks.
- 📖 **Read received messages:** Access [previously received messages](https://docs.sms-gate.app/features/reading-messages/) via the same webhooks used for real-time notifications.
- 📎 **MMS download notifications:** Receive webhook notifications when MMS messages are fully downloaded, including message body and attachments.
- 📤 **Send MMS messages via API:** Send multimedia messages (images, audio, video, files) as Base64-encoded attachments, with an optional subject and text body.
- 🖼️ **Received MMS attachments:** Attachments of received MMS messages are stored on the device and can be fetched through the inbox API. Attachments larger than the configurable inline size limit (*Settings → Inbox*, 1 MiB by default) are kept on the device and omitted from webhook payloads and cloud uploads.
- 📦 **Batch webhook events:** Receive batched webhook deliveries when multiple messages arrive at once, reducing the number of requests.
- 🛑 **Cancel pending messages:** Cancel queued messages before they are sent.
- 🔍 **Message filtering:** Filter the messages list by state (pending, sent, delivered, failed, cancelled) and type (SMS, MMS, Data SMS) to find messages quickly.
- ⏳ **Send rate limiting:** Restrict the number of messages sent per period (e.g., per 30 minutes) to avoid operator throttling.
- ⏰ **Message scheduling:** Schedule messages for future delivery using the optional `scheduleAt` field (it must be a future timestamp).

🔒 Security and Privacy:

- 🔐 **End-to-end encryption:** Encrypts message content and recipients' phone numbers before sending them to the API and decrypts them on the device.
- 🏢 **Private server support:** Use a backend server in your own infrastructure for enhanced security.

🔧 Advanced Features:

- 💳 **Multiple SIM card support:** Supports devices with [multiple SIM cards](https://docs.sms-gate.app/features/multi-sim/).
- 📱📱 **Multiple device support:** Connect [multiple devices](https://docs.sms-gate.app/features/multi-device/) to the same account with Cloud or Private server. Messages sent via the server are distributed across all connected devices.
- 💾 **Data SMS support:** Send and receive binary [data payloads](https://docs.sms-gate.app/features/data-sms/) via SMS for IoT commands, encrypted messages, and other specialized use cases.
- 🕐 **Working hours scheduling:** Restrict message delivery to configurable time windows, automatically pausing the queue outside of them.
- 🔄 **Reliable background capture:** SMS, data SMS, and MMS receivers are declared in the manifest and enabled while the gateway runs, so incoming messages are still delivered if the system kills the app process.

🔌 Integration:

- 🪝 **Webhooks:** Set up [webhooks](https://docs.sms-gate.app/features/webhooks/) to be triggered on specified events.
- 📊 **Webhook queue diagnostics:** Inspect the webhook delivery queue in-app to see pending deliveries, retries, and their status.

### Ideal For

- 🔐 **Authentication & Verification:** Secure user accounts and transactions with SMS-based two-factor authentication, minimizing the risk of unauthorized access.
- 📩 **Transactional Messages:** Send confirmation messages for user actions, enhancing the reliability and perception of your brand.
- ⏰ **SMS Reminders:** Prompt users about upcoming events or appointments to ensure engagement and reduce missed opportunities.
- 🔔 **SMS Notifications:** Deliver immediate notifications to users for important updates, offers, and service enhancements.
- 📊 **User Feedback:** Solicit and collect user feedback through SMS, providing valuable insights for improving your services.

*Note*: It is not recommended to use this for batch sending due to potential mobile operator restrictions.

<p align="right">(<a href="#readme-top">back to top</a>)</p>



### Built With

- [![Kotlin](https://img.shields.io/badge/Kotlin-000000?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org/)
- [![Ktor](https://img.shields.io/badge/Ktor-000000?style=for-the-badge&logoColor=white)](https://ktor.io/)
- [![Room](https://img.shields.io/badge/Room-000000?style=for-the-badge&logoColor=white)](https://developer.android.com/training/data-storage/room)
- [![Firebase](https://img.shields.io/badge/Firebase-000000?style=for-the-badge&logo=firebase&logoColor=white)](https://firebase.google.com/)

<p align="right">(<a href="#readme-top">back to top</a>)</p>

## Installation

You can install app to your device from [prebuilt APK](https://github.com/capcom6/android-sms-gateway/releases).

### Build Variants

The project provides two pre-built variants:

- **Secure (release) build**: Production-ready with strict security configurations. This is the recommended build for production deployments.
- **Insecure build**: For development and testing with cleartext traffic allowed. **This build should never be used in public environments.**

### Prerequisites

You need an Android device with Android 6.0 (Marshmallow) or above for using the application.

#### Permissions

To use the application, you need to grant the following permissions:

- **SEND_SMS**: This permission is required to send SMS messages.
- **READ_PHONE_STATE**: This permission is optional. If you want to select the SIM card, you can grant this permission.
- **READ_SMS**: This permission is optional. If you want to read previous SMS messages, you need to grant this permission.
- **RECEIVE_SMS**: This permission is optional. If you want to receive webhooks on incoming SMS, you need to grant this permission.
- **RECEIVE_MMS**, **RECEIVE_WAP_PUSH**: These permissions are optional. If you want to receive webhooks on incoming MMS messages, you need to grant these permissions.

### Installation from APK

1. Navigate to the [Releases](https://github.com/capcom6/android-sms-gateway/releases) page.
2. Download the latest APK file from the list of available releases.
3. Transfer the APK file to your Android device.
4. On your Android device, go to **Settings** > **Security** (or **Privacy** on some devices).
5. Enable the **Unknown sources** option to allow installation of apps from sources other than the Play Store.
6. Use a file manager app to navigate to the location of the downloaded APK file.
7. Tap on the APK file to start the installation process.
8. Follow the on-screen prompts to complete the installation.

### Build from Source

Prerequisites:

- JDK 17 (required by Android Gradle Plugin 8.1.2) and the Android SDK — the project compiles against SDK 34. The Gradle wrapper (Gradle 8.0) is included in the repository.
- The SDK location is read from `local.properties` (created automatically by Android Studio) or the `ANDROID_HOME` environment variable.
- `app/google-services.json` — Firebase configuration required by the Google Services plugin. The file is gitignored, so provide your own copy (CI generates it from a repository secret).

The `release` and `insecure` variants are signed with your own keystore, which the build expects at `app/keystore.jks` (also gitignored). Gradle reads the signing variables from the process environment, not from a `.env` file, and they are listed in [`.env.example`](.env.example):

| Variable                 | Purpose                                                        | Format | Example                  |
| ------------------------ | -------------------------------------------------------------- | ------ | ------------------------ |
| `SIGNING_STORE_PASSWORD` | Password for the keystore file used to sign release builds     | String | `your-keystore-password` |
| `SIGNING_KEY_ALIAS`      | Alias of the key inside the keystore that signs release builds | String | `your-key-alias`         |
| `SIGNING_KEY_PASSWORD`   | Password for that key alias                                    | String | `your-key-password`      |

The three signing variables are read by `signingConfigs.release` in `app/build.gradle`. The `debug` and `debugInsecure` variants are signed with the default Android debug keystore and need none of them.

Export the variables and build:

```sh
cp .env.example .env
# fill in your values, then:
set -a; source .env; set +a

./gradlew test             # run unit tests
./gradlew assembleDebug    # debug build, signed with the default debug keystore
./gradlew assembleInsecure # insecure development build, signed with the release keystore
./gradlew assembleRelease  # secure release build, signed with the release keystore
./gradlew bundleRelease    # release App Bundle (.aab)
```

`app/build.gradle` defines four build variants:

| Variant         | Signing          | Network traffic                             | Use                     |
| --------------- | ---------------- | ------------------------------------------- | ----------------------- |
| `release`       | Release keystore | TLS only (cleartext allowed to `127.0.0.1`) | Production              |
| `insecure`      | Release keystore | Cleartext allowed                           | Development and testing |
| `debug`         | Debug keystore   | TLS only (cleartext allowed to `127.0.0.1`) | Local debugging         |
| `debugInsecure` | Debug keystore   | Cleartext allowed                           | Local debugging         |

<p align="right">(<a href="#readme-top">back to top</a>)</p>

<!-- GETTING STARTED -->
## Getting Started

_For integration examples, please refer to the [CLI Tool Documentation](https://sms-gate.app/integration/cli/) and [API Documentation](https://sms-gate.app/integration/api/)_

The SMS Gateway for Android can work in two modes: with a Local Server started on the device or with a Cloud Server. The basic API is the same for both modes and is documented on the [SMS Gateway for Android API Documentation](https://capcom6.github.io/android-sms-gateway/) page.

### Local Server

<div align="center">
    <img src="/assets/local-server.png" alt="Local server example settings">
</div>

This mode is ideal for sending messages from a local network.

1. Launch the app on your device.
2. Toggle the `Local Server` switch to the "on" position.
3. Tap the `Start Service` button at the bottom of the screen to start the gateway. Switch changes take effect after the service is restarted.
4. In the `Local Server` section, your device's local and public IP addresses will be displayed, along with the credentials for basic authentication. Note that the public IP address is only accessible if you have a public (or "white") IP and your firewall is configured correctly.
5. To send a message from within the local network, execute a `curl` command like the one below. Replace `<username>`, `<password>`, and `<device_local_ip>` with the actual values provided in the previous step:

    ```sh
    curl -X POST -u <username>:<password> \
      -H "Content-Type: application/json" \
      -d '{ "textMessage": { "text": "Hello, doctors!" }, "phoneNumbers": ["+19162255887", "+19162255888"] }' \
      http://<device_local_ip>:8080/message
    ```

    Alternatively, you can use the CLI Tool:

    ```sh
    smsgate -e 'http://<device_local_ip>:8080/message' -u <username> -p <password> \
      send --phones '+19162255887,+19162255888' 'Hello, doctors!'
    ```

    To send an MMS message, use the `mmsMessage` field with one or more Base64-encoded attachments:

    ```sh
    curl -X POST -u <username>:<password> \
      -H "Content-Type: application/json" \
      -d '{ "mmsMessage": { "subject": "Hello", "text": "See the photo", "attachments": [ { "contentType": "image/jpeg", "name": "photo.jpg", "data": "<base64-encoded-bytes>" } ] }, "phoneNumbers": ["+19162255887"] }' \
      http://<device_local_ip>:8080/message
    ```

    *Note*: The `data` field must contain Base64-encoded bytes. The app must be set as the device's default SMS app for reliable MMS sending on most carriers.

The full API reference is available as interactive Swagger documentation at `http://<device_local_ip>:8080/docs`.

The same Swagger page is published at <https://capcom6.github.io/android-sms-gateway/>, where the local-server entry resolves against the GitHub Pages origin. Use the device-hosted page above to exercise the local API.

#### HTTPS

By default the Local Server uses plain HTTP: anyone on the network path can read the credentials and the messages. To encrypt the connection:

1. Open `Settings` → `Local Server`, turn `HTTPS` on, then restart the service. The port does not change, and plain HTTP requests are refused.
2. On the same settings screen, read the `Certificate SHA-256 fingerprint`. The certificate is self-signed and created on the device at the first start with HTTPS.
3. On your computer, download the certificate and print its fingerprint:

    ```sh
    openssl s_client -connect <device_local_ip>:8080 </dev/null 2>/dev/null | openssl x509 -out smsgate.pem
    openssl x509 -in smsgate.pem -noout -fingerprint -sha256
    ```

    Compare the output with the fingerprint shown on the device. **Do not use the file if they differ.**

4. Pass the certificate to `curl` with `--cacert`:

    ```sh
    curl --cacert smsgate.pem -u <username>:<password> https://<device_local_ip>:8080/
    ```

    For the other requests of this section, use `https://` instead of `http://` and keep `--cacert smsgate.pem`.

A self-signed certificate protects against passive eavesdropping. It protects against an active man-in-the-middle only if the client verifies the fingerprint or the certificate: do not disable certificate verification.

The certificate contains the private IPv4 addresses the device had when it was created, and `127.0.0.1`; it does not contain the public IP address or any host name. If the local IP address of the device changes, tap `Regenerate certificate`, restart the service, then repeat steps 2 and 3.

### Cloud Server

<div align="center">
    <img src="/assets/cloud-server.png" alt="Cloud server example settings">
</div>

Use the cloud server mode when dealing with dynamic or shared device IP addresses.

1. Launch the app on your device.
2. Toggle the `Cloud Server` switch to the "on" position.
3. Tap the `Start Service` button located at the bottom of the screen to start the gateway and connect to the cloud server. The device has to be registered first, see [Device Registration](#device-registration). Switch changes take effect after the service is restarted.
4. In the `Cloud Server` section, the credentials for basic authentication will be displayed.
5. To send a message via the cloud server, perform a `curl` request with a command similar to the following, substituting `<username>` and `<password>` with the actual values obtained in step 4:

    ```sh
    curl -X POST -u <username>:<password> \
      -H "Content-Type: application/json" \
      -d '{ "textMessage": { "text": "Hello, doctors!" }, "phoneNumbers": ["+19162255887", "+19162255888"] }' \
      https://api.sms-gate.app/3rdparty/v1/message
    ```

    Or with CLI:

    ```sh
    smsgate -u <username> -p <password> \
      send --phones '+19162255887,+19162255888' 'Hello, doctors!'
    ```

For further privacy, you can deploy your own private server. See the [Private Server](https://sms-gate.app/getting-started/private-server/) section for more details.

When connected to the cloud server, received messages (SMS, Data SMS, and MMS) are automatically uploaded to the server for centralized access. Uploads require an encryption passphrase (*Settings → Encryption → Passphrase*); without one, uploads are skipped and a warning is written to the in-app log.

#### Device Registration

The device has to be registered with the cloud server before it can be used in cloud mode. The first time you tap the `Start Service` button, the app asks how to register:

- **Sign Up** — creates a new account. No email or personal information is required.
- **Sign In** — adds the device to an existing account with its login and password.
- **By Code** — adds the device to an existing account with the login code shown in the app on the other device.

The gateway starts as soon as the registration succeeds. The start button stays disabled while the registration is running, so a double tap cannot create two accounts or two devices.

#### Unregister Device

The `Unregister device` action in **Settings → Cloud server → Credentials** clears the registration on the device and stops the cloud session. The device has to sign up or sign in again before the cloud server can be used.

*Note*: This only clears the registration on the device — the cloud server keeps its own record of it, so commands for the previous registration can still be pushed to the device. The app ignores them while the device is unregistered.

### Webhooks

Use webhooks to receive notifications for messaging events (e.g., incoming SMS and MMS).

#### Supported Events

| Event                     | Description                                                                 |
| ------------------------- | --------------------------------------------------------------------------- |
| `sms:received`            | Triggered when an SMS message is received                                   |
| `sms:batch:received`      | Triggered when multiple SMS messages are received at once (batched)         |
| `message:sent`            | Triggered when a message is sent                                            |
| `message:delivered`       | Triggered when a message is delivered                                       |
| `message:failed`          | Triggered when a message fails to send                                      |
| `message:cancelled`       | Triggered when a pending message is cancelled                               |
| `sms:data-received`       | Triggered when a data SMS is received                                       |
| `sms:batch:data-received` | Triggered when multiple data SMS messages are received at once (batched)    |
| `mms:received`            | Triggered when an MMS notification is received (before download)            |
| `mms:batch:received`      | Triggered when multiple MMS notifications are received at once (batched)    |
| `mms:downloaded`          | Triggered when an MMS message is fully downloaded with body and attachments |
| `mms:batch:downloaded`    | Triggered when multiple MMS messages are fully downloaded (batched)         |
| `app:started`             | Triggered when the app is started, with the list of active SIM cards        |
| `system:ping`             | Periodic heartbeat event                                                    |

*Note*: The legacy outgoing names `sms:sent`, `sms:delivered`, `sms:failed`, and `sms:cancelled` are deprecated but still accepted and emitted with identical payloads alongside the `message:*` events, so existing webhook registrations keep working unchanged - no migration is required and no removal is scheduled. All other events are unchanged.

#### Setting Up Webhooks

Follow these steps to set up webhooks:

1. Set up your own HTTP server with a valid SSL certificate to receive webhooks. For testing purposes, [webhook.site](https://webhook.site) can be useful.
2. Register your webhook with an API request:

    ```sh
    curl -X POST -u <username>:<password> \
      -H "Content-Type: application/json" \
      -d '{ "id": "unique-id", "url": "https://webhook.site/<your-uuid>", "event": "sms:received" }' \
      http://<device_local_ip>:8080/webhooks
    ```
3. Send an SMS to the device.
4. The application will send a POST request to the specified URL with a payload such as:

    ```json
    {
      "id": "evt_12345abcde",
      "webhookId": "unique-id",
      "event": "sms:received",
      "deviceId": "PyDmBQZZXYmyxMwED8Fzy",
      "payload": {
        "messageId": "msg_12345abcde",
        "sender": "+19162255887",
        "recipient": "+19162255888",
        "simNumber": 1,
        "message": "Received SMS text",
        "receivedAt": "2024-06-07T11:41:31.000+07:00"
      }
    }
    ```

5. To deregister a webhook, execute a `curl` request using the following pattern:

    ```sh
    curl -X DELETE -u <username>:<password> \
      http://<device_local_ip>:8080/webhooks/unique-id
    ```

For cloud mode the process is similar, simply change the URL to https://api.sms-gate.app/3rdparty/v1/webhooks. Webhooks in Local and Cloud mode are independent.

*Note*: Webhooks are transmitted directly from the device; therefore, the device must have an outgoing internet connection. As the requests originate from the device, incoming messages remain inaccessible to us.


<p align="right">(<a href="#readme-top">back to top</a>)</p>



<!-- ROADMAP -->
## Roadmap

- [x] Add functionality to modify user credentials.
- [x] Introduce option to adjust the local server port.
- [x] Send notifications to an external server when the status of a message changes.
- [x] Incorporate scheduling capabilities for dispatching messages at specific times.
- [ ] Implement region-based restrictions to prevent international SMS.
- [x] Provide an API endpoint to retrieve the list of available SIM cards on the device.
- [x] Include detailed error messages in responses and logs.
- [x] Send MMS messages via the API.

See the [open issues](https://github.com/capcom6/android-sms-gateway/issues) for a full list of proposed features (and known issues).

<p align="right">(<a href="#readme-top">back to top</a>)</p>



<!-- CONTRIBUTING -->
## Contributing

Contributions are what make the open source community such an amazing place to learn, inspire, and create. Any contributions you make are **greatly appreciated**.

If you have a suggestion that would make this better, please fork the repo and create a pull request. You can also simply open an issue with the tag "enhancement".
Don't forget to give the project a star! Thanks again!

1. Fork the Project
2. Create your Feature Branch (`git checkout -b package/short-description`)
3. Commit your Changes (`git commit -m '[package] short description'`)
4. Push to the Branch (`git push origin package/short-description`)
5. Open a Pull Request

<p align="right">(<a href="#readme-top">back to top</a>)</p>



<!-- LICENSE -->
## License

Distributed under the Apache-2.0 license. See [LICENSE](LICENSE) for more information.

<p align="right">(<a href="#readme-top">back to top</a>)</p>



<!-- CONTACT -->
## Contact

If you have any questions or suggestions, feel free to reach out through the following channels:

- **Issue Tracker:** [https://github.com/capcom6/android-sms-gateway/issues](https://github.com/capcom6/android-sms-gateway/issues)
- **Email:** [support@sms-gate.app](mailto:support@sms-gate.app)
- **Discord:** [Join our Discord server](https://discord.gg/vv9raFK4gX)

### Links

- **Website:** [https://sms-gate.app](https://sms-gate.app)
- **Documentation:** [https://docs.sms-gate.app](https://docs.sms-gate.app)
- **Status Page:** [https://status.sms-gate.app](https://status.sms-gate.app)
- **Project:** [https://github.com/android-sms-gateway](https://github.com/android-sms-gateway)
- **Android App Repository:** [https://github.com/capcom6/android-sms-gateway](https://github.com/capcom6/android-sms-gateway)
- **Author GitHub:** [capcom6](https://github.com/capcom6)


<p align="right">(<a href="#readme-top">back to top</a>)</p>



<!-- MARKDOWN LINKS & IMAGES -->
<!-- https://www.markdownguide.org/basic-syntax/#reference-style-links -->
[contributors-shield]: https://img.shields.io/github/contributors/capcom6/android-sms-gateway.svg?style=for-the-badge
[contributors-url]: https://github.com/capcom6/android-sms-gateway/graphs/contributors
[forks-shield]: https://img.shields.io/github/forks/capcom6/android-sms-gateway.svg?style=for-the-badge
[forks-url]: https://github.com/capcom6/android-sms-gateway/network/members
[stars-shield]: https://img.shields.io/github/stars/capcom6/android-sms-gateway.svg?style=for-the-badge
[stars-url]: https://github.com/capcom6/android-sms-gateway/stargazers
[issues-shield]: https://img.shields.io/github/issues/capcom6/android-sms-gateway.svg?style=for-the-badge
[issues-url]: https://github.com/capcom6/android-sms-gateway/issues
[license-shield]: https://img.shields.io/github/license/capcom6/android-sms-gateway.svg?style=for-the-badge
[license-url]: https://github.com/capcom6/android-sms-gateway/blob/master/LICENSE
