# MMS support

The gateway can **send** and **receive** multimedia messages (MMS) carrying
images, audio, video, and arbitrary binary attachments, in addition to SMS
and Data SMS.

This document covers:
- Enabling MMS on the device
- The `POST /message` shape for sending MMS
- Webhook events for received MMS
- Fetching attachments from a received MMS
- Limits, gotchas, and carrier notes

## Contents

- [MMS support](#mms-support)
  - [Contents](#contents)
  - [Requirements](#requirements)
  - [Setup](#setup)
    - [Grant the default SMS app role](#grant-the-default-sms-app-role)
  - [Sending MMS](#sending-mms)
    - [API](#api)
    - [Attachment sources](#attachment-sources)
    - [Example: send an image](#example-send-an-image)
  - [Receiving MMS](#receiving-mms)
    - [Flow](#flow)
    - [Webhook: `mms:received`](#webhook-mmsreceived)
    - [Webhook: `mms:downloaded`](#webhook-mmsdownloaded)
    - [Message ID and deduplication](#message-id-and-deduplication)
    - [Fetching attachment bytes](#fetching-attachment-bytes)
  - [Inbox API](#inbox-api)
  - [Cloud mode](#cloud-mode)
  - [Limits and carrier behavior](#limits-and-carrier-behavior)
  - [Troubleshooting](#troubleshooting)

## Requirements

- Android 5.0 (API 21) or newer. Android 10+ is recommended.
- A SIM with an MMS-capable plan and a working MMS APN.
- `SEND_SMS`, `READ_PHONE_STATE`, `RECEIVE_MMS`, `RECEIVE_WAP_PUSH` permissions
  granted. These are the same permissions the app already needs for SMS.
- To actively download inbound MMS, the app must be the **default SMS app**
  (see below).

## Setup

### Grant the default SMS app role

Sending MMS from a non-default app is allowed by the platform but many US
carriers (Verizon notably) silently drop those messages. The gateway should
be the default SMS app on any device that is expected to send or receive
real MMS traffic.

From inside the app:

1. Open the **Settings** tab.
2. Tap **Default SMS app**.
3. Accept the Android prompt to change the default.

The same preference shows whether the role is currently held. To hand the
role back to another app (Google Messages, Verizon Messages, etc.) use
Android's own Default apps screen.

Under the hood the app now declares the manifest receivers, activity, and
service required to qualify for the `android.app.role.SMS` role, so the
system can grant it without further configuration.

## Sending MMS

### API

The existing `POST /message` endpoint gains a new mutually-exclusive
content field, `mmsMessage`. Exactly one of `textMessage`, `dataMessage`,
`mmsMessage`, or the deprecated `message` string must be present.

```json
{
  "phoneNumbers": ["+15551234567"],
  "mmsMessage": {
    "subject": "Optional subject line",
    "text": "Optional text body shown alongside attachments",
    "attachments": [
      {
        "contentType": "image/jpeg",
        "name": "photo.jpg",
        "data": "<base64-encoded bytes>"
      }
    ]
  },
  "simNumber": 1,
  "withDeliveryReport": true,
  "priority": 100
}
```

Field reference:

| Field                       | Type           | Required    | Notes                                                                    |
| --------------------------- | -------------- | ----------- | ------------------------------------------------------------------------ |
| `phoneNumbers`              | `string[]`     | yes         | Recipient MSISDNs. E.164 format strongly recommended.                    |
| `mmsMessage.subject`        | `string`       | no          | Optional MMS subject.                                                    |
| `mmsMessage.text`           | `string`       | no          | Optional text/plain body part. Can coexist with attachments.             |
| `mmsMessage.attachments[]`  | `Attachment[]` | conditional | At least one of `text` or `attachments` must be present.                 |
| `attachments[].contentType` | `string`       | yes         | e.g. `image/jpeg`, `image/png`, `audio/amr`, `video/mp4`.                |
| `attachments[].name`        | `string`       | no          | Suggested filename, forwarded as Content-Location + Content-Type `name`. |
| `attachments[].data`        | `string`       | yes         | Base64-encoded bytes.                                                    |

Other top-level message fields (`simNumber`, `withDeliveryReport`,
`priority`, `ttl`/`validUntil`, `isEncrypted`, `id`) behave the same way
they do for SMS.

Response is the same `Accepted` shape as SMS, with the request echoed back
including the stored `mmsMessage` content:

```json
{
  "id": "PyDmBQZZXYmyxMwED8Fzy",
  "deviceId": "...",
  "state": "Pending",
  "isEncrypted": false,
  "mmsMessage": { "...": "..." },
  "recipients": [
    { "phoneNumber": "+15551234567", "state": "Pending", "error": null }
  ],
  "states": {}
}
```

### Attachment sources

Attachments are provided inline as `data` (base64-encoded bytes):

- `data`: inline base64 bytes. For very large payloads, consider hosting the
  media elsewhere and sending it as a single-part text message containing a
  link, or keep the payload under a few hundred KB.

### Example: send an image

```sh
B64=$(base64 -w0 < photo.jpg)
curl -u "<user>:<pass>" -H 'Content-Type: application/json' \
  -d "{
    \"phoneNumbers\":[\"+15551234567\"],
    \"mmsMessage\":{
      \"text\":\"Say hi\",
      \"attachments\":[{
        \"contentType\":\"image/jpeg\",
        \"name\":\"photo.jpg\",
        \"data\":\"$B64\"
      }]
    }
  }" \
  http://<device_ip>:8080/message
```

## Receiving MMS

### Flow

1. The carrier delivers a WAP-push notification over SMS. The app
   parses it and emits the `mms:received` webhook (metadata only — the
   message body is not yet downloaded).
2. If the app is the default SMS app, it calls
   `SmsManager.downloadMultimediaMessage()` to fetch the full PDU from the
   carrier's MMSC over the dedicated MMS APN.
3. Once the PDU is downloaded and parsed, the gateway:
   - Saves each non-SMIL attachment to private storage under
     `<appData>/files/mms-in/<sha256(inbox message id)>/<partId>`.
   - Inserts an `incoming_messages` row (type `MMS_DOWNLOADED`).
   - Emits the `mms:downloaded` webhook carrying part metadata and, for
     parts within the inline limit, the base64 bytes.

If the app is *not* the default SMS app, step 2 is handled by whichever
app is default; once that app writes the message into `content://mms`,
the gateway's content observer picks it up and step 3 runs as usual.

### Webhook: `mms:received`

Fired on the incoming WAP-push notification, before the content has been
downloaded.

```json
{
  "event": "mms:received",
  "payload": {
    "messageId": "mms-header:a1b2c3d4e5f60718293a4b5c",
    "sender": "+15550009999",
    "recipient": "+15551234567",
    "simNumber": 1,
    "transactionId": "T0123abcd",
    "subject": "Photos",
    "size": 43210,
    "contentClass": "IMAGE_BASIC",
    "receivedAt": "2026-04-20T17:31:00.000+00:00"
  }
}
```

### Webhook: `mms:downloaded`

Fired once the content has been retrieved and stored. Attachments are
included inline as base64 (`data`) when they are within the inline limit
(see [Limits and carrier behavior](#limits-and-carrier-behavior)); larger
attachments are reported with their metadata only and must be fetched from
the gateway.

```json
{
  "event": "mms:downloaded",
  "payload": {
    "messageId": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "sender": "+15550009999",
    "recipient": "+15551234567",
    "simNumber": 1,
    "subject": "Photos",
    "body": "Hi! Here's the photo.",
    "attachments": [
      {
        "partId": 3,
        "contentType": "image/jpeg",
        "name": "photo.jpg",
        "size": 38421,
        "data": "<base64>"
      }
    ],
    "receivedAt": "2026-04-20T17:31:14.000+00:00",
    "recipients": ["+15551234567", "+15550007777"],
    "threadId": "42"
  }
}
```

For a group MMS, `recipients` lists the other addresses of the message (its
TO and CC), so a receiver can tell who else is in the conversation:

- `recipients` is sorted and excludes the `sender`, but usually includes the device's own
  number; filter it out against `recipient` if you need only the others. It
  is an empty array for a one-to-one MMS whose provider row has no TO entry,
  and holds whatever the carrier delivered, so it is not guaranteed complete.
- `threadId` is the Android conversation id the message was filed under
  (`content://mms` `thread_id`). It is stable for the same set of
  participants on this device, so it can key a group conversation, but it is
  device-local and changes if the handset or its message store is replaced.
  `null` when the provider does not report one.

### Message ID and deduplication

Both MMS events build their id from the same key chain, distinguished only
by prefix:

1. **Carrier `Message-ID`** — hashed when the MMS PDU carries it (the
   originating MMSC's per-message identifier).
2. **`transaction-id`** — hashed when the `Message-ID` is absent.
3. **Content digest** — `mms:downloaded` only, when neither header is
   present: the first 16 bytes (128 bits, 32 lowercase hex digits) of the
   SHA-256 digest of the sender, receive timestamp, subject, body, sorted
   TO recipients (excluding the sender), and sorted attachment metadata
   (content type, name, size). The digest keys on TO only, not the
   `recipients` payload field (TO + CC), so widening the payload cannot
   change the id of an already-saved message.

| Event | Prefix | Key | Total length |
|-------|--------|-----|--------------|
| `mms:received` | `mms-header:` | 24 hex digits (12 bytes) | 35 characters |
| `mms:downloaded` (carrier key) | `mms:` | 24 hex digits (12 bytes) | 28 characters |
| `mms:downloaded` (content digest) | `mms:` | 32 hex digits (16 bytes) | 36 characters |

All lengths fit the cloud inbox `ExtID` column, and the id is used unchanged
as the webhook `messageId`, the inbox row id and the attachment key.

**Pairing events:** when both the notification and the downloaded row carry
the same carrier `Message-ID`, the hex part after the prefix is identical, so
the `mms:received` and `mms:downloaded` events of one MMS can be paired by
comparing the text after `mms-header:` / `mms:`. Pairing is best-effort: it
is unavailable when either side falls back (the notification and retrieve
`transaction-id`s differ, and the content digest has no counterpart in
`mms:received`). Use `mms:downloaded` when the content is needed.

The carrier headers are fixed provider columns, so a carrier-keyed id stays
stable even when provider content (recipients, parts) completes after the
message was first processed. The content digest does depend on message
content: provider-local values (`_id`, `partId`) and inline attachment bytes
are excluded, but the digest still covers sender, timestamp, subject, body,
recipients, and attachment **metadata only** — not attachment bytes. Two
distinct MMS with identical sender, sorted TO recipients, second-resolution
timestamp, subject, body, and identical attachment type/name/size (but
different file bytes) produce the **same** content digest; the app then
treats the second message as already processed (`isMessageProcessed`),
suppressing its inbox entry, `mms:downloaded`, and attachment storage. This
is an accepted limitation; `messageId` is a hash, not a unique identity.
When neither carrier header is present, the content digest also re-derives
on re-export of a partially populated provider row, which can create a
duplicate inbox row — tracked on the project board.

The same string is used throughout a downloaded MMS flow: the
webhook `messageId`, the cloud upload id, the `id` returned by `GET /inbox`,
and the key for attachment downloads.

**Deduplicate on the top-level `deviceId` plus `messageId`**, not on
`messageId` alone. Carrier keys identify the same MMS across devices;
content-derived keys are a hash, not a globally assigned identity.

### Fetching attachment bytes

To avoid base64-inflated webhook payloads you can fetch attachments on
demand. Authenticate with the same credentials used for the rest of the
API.

```sh
curl -u "<user>:<pass>" \
  http://<device_ip>:8080/inbox/<messageId>/attachments/<partId> \
  -o photo.jpg
```

`<messageId>` is the `messageId` from the `mms:downloaded` payload, which is
also the `id` from `GET /inbox` responses and the id used by the cloud inbox
upload. Messages saved before this format was unified remain addressable by
their earlier `mms:<hash>` id.

`Content-Type` reflects the attachment's MIME type; `Content-Disposition`
carries the original filename when one was present.

This is also the only way to get the bytes of an attachment that exceeds the
inline limit: those are stored on the device, but not inlined into the
webhook payload.

Required auth scope: `inbox:read`.

## Inbox API

`GET /inbox` — list received messages with optional attachment metadata.

Query parameters:

| Parameter            | Type      | Default | Description                                                      |
|----------------------|-----------|---------|------------------------------------------------------------------|
| `type`               | `string`  | —       | Filter by message type (`SMS`, `MMS`, `MMS_DOWNLOADED`, etc.).   |
| `limit`              | `integer` | `50`    | Max results (1–500).                                             |
| `offset`             | `integer` | `0`     | Result offset for pagination.                                    |
| `from`               | `string`  | epoch   | ISO-8601 start of date range.                                    |
| `to`                 | `string`  | now     | ISO-8601 end of date range.                                      |
| `deviceId`           | `string`  | —       | Must match the device's own ID if provided.                      |
| `includeAttachments` | `boolean` | `false` | When `true`, includes per-message attachment metadata (partId, name, size, contentType). |

By default attachment metadata is omitted to avoid unnecessary I/O on large
result sets. Attachments are always available individually via the
dedicated endpoint below.

Default response (attachments excluded):

```json
[
  {
    "id": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "type": "MMS_DOWNLOADED",
    "sender": "+15550009999",
    "recipient": "+15551234567",
    "simNumber": 1,
    "contentPreview": "Hi! Here's the photo.",
    "createdAt": "2026-04-20T17:31:14.000+00:00",
    "attachments": []
  }
]
```

Pass `?includeAttachments=true` to include attachment metadata:

```json
[
  {
    "id": "mms:9f86d081884c7d659a2feaa0c55ad015a1b2",
    "type": "MMS_DOWNLOADED",
    "sender": "+15550009999",
    "recipient": "+15551234567",
    "simNumber": 1,
    "contentPreview": "Hi! Here's the photo.",
    "createdAt": "2026-04-20T17:31:14.000+00:00",
    "attachments": [
      {
        "partId": 3,
        "name": "photo.jpg",
        "size": 38421,
        "contentType": "image/jpeg"
      }
    ]
  }
]
```

- `GET /inbox/{messageId}/attachments/{partId}` — raw attachment bytes.

All endpoints are available in both Local and Cloud modes.

## Cloud mode

The cloud pull protocol (`GET /message`) accepts the same `mmsMessage`
object inside a `Message` payload. When the device pulls a cloud-queued
MMS, it composes the PDU locally and sends it via the same code path used
for local-server requests. State transitions (Processed / Sent / Failed)
are reported back to the cloud identically to SMS.

## Limits and carrier behavior

- **Inline attachment limit.** A received attachment is inlined (base64) into
  the `mms:downloaded` webhook payload and into cloud inbox uploads only when
  it is not larger than the *Max inline attachment size* setting — 1 MiB by
  default, `0` disables inlining completely. Change it in
  *Settings → Inbox*, or through the API:
  `PATCH /settings {"receiver":{"mms_max_inline_attachment_bytes":1048576}}`
  (scope `settings:write`; the value is the maximum **raw** size of a part,
  the inlined base64 is about 4/3 of it). Larger attachments are stored on
  the device, reported with their metadata only, and must be fetched with
  `GET /inbox/<messageId>/attachments/<partId>`. In cloud mode they are not
  uploaded to the server at all.
- **PDU format.** The gateway composes PDUs with AOSP's reference
  `PduComposer` (ported from klinker-apps's `pdu_alt`, Apache-2.0), so
  the output matches Google Messages' format and is accepted by every
  MMSC we've tested.
- **Body type.** `multipart/related` is used automatically; Content-Type
  parameters `type` and `start` reference the first text part so recipient
  clients render text + attachments correctly even without SMIL.
- **Size.** Carriers impose per-message PDU limits, typically 300 KB to
  1.2 MB. Verizon accepts up to ~1.2 MB in practice; T-Mobile and AT&T
  are similar. Large attachments (video) should be downscaled before
  sending.
- **From.** The gateway uses the WSP `insert-address-token` so the MMSC
  fills in the sender's MSISDN — the approach AOSP and Google Messages
  both use. If your carrier rejects insert-address-token, pass an
  explicit From via `SubscriptionsHelper.getPhoneNumber()` and the sender
  will fall back to that MSISDN.
- **Self-send.** Some carriers (Verizon included) silently drop MMS
  addressed to the sender's own MSISDN. Use a second number for
  round-trip testing.
- **Recipient parser.** Once a recipient's messaging app rejects a
  malformed PDU, some MMSCs enter a backoff window (5–60 min) before
  re-pushing. If you're iterating on PDU issues, test against multiple
  recipient numbers/carriers to avoid getting stuck on one backoff.

## Troubleshooting

- **Send reports `Sent` but recipient never gets the message.** The MMSC
  accepted our HTTP POST (that's what `Sent` means) but may have dropped
  the message later. Confirm the app is the default SMS app, the
  recipient isn't the sender's own number, and the recipient hasn't
  blocked the sender.
- **`MMS_ERROR_IO_ERROR` on send.** The MMS APN was not available or the
  MMSC returned a non-200. Check mobile data is up and that the active
  APN has type `mms`. The carrier's own SMS app will surface APN
  misconfiguration errors that our app cannot — use it as a sanity
  check first.
- **`MMS_ERROR_INVALID_APN` / `MMS_ERROR_NO_DATA_NETWORK`.** No
  MMS-typed APN configured. Add one through Android's Mobile network →
  Access point names settings, or install the carrier's config profile.
- **Inbound MMS shows as `mms:received` but never transitions to
  `mms:downloaded`.** The app likely isn't the default SMS app, or the
  device dropped the MMS APN while downloading. Check the app's log
  screen for `MMS download failed` entries.
- **A large attachment is missing from the `mms:downloaded` payload.** The
  part is larger than the *Max inline attachment size* setting, so only its
  metadata is reported. The bytes are kept on the device — fetch them with
  `GET /inbox/<messageId>/attachments/<partId>` — and the app log screen
  holds a `MMS attachment exceeds the inline limit and was skipped` entry.
- **MMS vanish in the consumer while webhook delivery shows success.** A
  dedupe keyed on `messageId` alone can discard a distinct message whose
  content hash collides, including one from another handset. Key dedupe on
  `deviceId` + `messageId` — see
  [Message ID and deduplication](#message-id-and-deduplication).
- **Inspecting the outgoing PDU for debugging.** With USB debugging
  enabled:
  ```sh
  adb shell run-as me.capcom.smsgateway ls files/mms-out
  adb shell run-as me.capcom.smsgateway cat files/mms-out/<id>.pdu > out.pdu
  xxd out.pdu | head
  ```
  PDU files are deleted automatically after the `mms:sent` state fires;
  to retain them across sends, flip the cleanup flag in
  `MessagesService.processStateIntent`.
