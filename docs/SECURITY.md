# Security

Nimbus AI · 2.0 · **Status: designed, not implemented.** Risk tier 3, because Nimbus AI handles private data of other apps.

To report a security problem, use **Report a vulnerability** on the Security tab of the repository. Do not open a public issue.

## What is protected

| Asset | Why it matters |
|---|---|
| Prompts, answers, pictures, audio | They are the private data of the person, sent by another app |
| Access grants | They decide which app can use the model |
| The model and its settings | A changed model can give false answers |
| Memory, battery, the queue | One app must not take them from the others |

## Trust boundaries

| Boundary | Trusted side | Not trusted |
|---|---|---|
| Client app → server | The user ID that Android gives for the call | Everything in the request, also names and sizes |
| Server → client app | The signing key that the SDK checks | An app that only has the right package name |
| Screen → server | A call with Nimbus AI's own user ID | Any other caller |
| Model → client app | Nothing | Answers and tool calls. The client checks each one |
| Model host → phone | A file whose SHA-256 matches the catalog | The connection and the host |

## Threats

STRIDE: spoofing, tampering, repudiation, information disclosure, denial of service, elevation of privilege.

| ID | Type | Threat | Control | Test |
|---|---|---|---|---|
| T-01 | Spoofing | An app says that it is another app | Identity comes only from `Binder.getCallingUid()`, then package and key from Android. It is read first in each method, on the thread of the call. The Allow screen uses the calling activity, and a grant counts only for the package, user ID and key that were shown | AC-006.3 |
| T-02 | Spoofing | Two packages share one user ID | Refused with `UNSUPPORTED_CLIENT` | AC-006.6 |
| T-03 | Spoofing | A false Nimbus AI collects prompts | The SDK checks the signing key before each bind, again after the connection and before any content, and before the Allow screen | AC-005.2, AC-005.5 |
| T-04 | Tampering | A model file is changed after the download. On Android 10 and older, an app with storage access can do this | On Android 10 and older, the model moves to private storage and its SHA-256 is checked there. On newer versions other apps cannot open the folder, and the server checks the SHA-256 again if size or time changed. An imported model has no catalog value: the screen marks it as not checked | AC-011.4 |
| T-05 | Tampering | Client text holds the model's control marks | The server breaks up the marks in every client string | AC-008.5 |
| T-06 | Tampering | Another window tricks the person into Allow | Other windows are hidden on Android 12 and later. Allow works only after the screen had focus for 1 s. A covered tap does nothing, and from Android 10 also a tap on a partly covered screen | AC-006.4 |
| T-07 | Repudiation | The person cannot see which app used the model | The screen shows app, time, tokens and ending of each request, without content | Phone test of the request list |
| T-08 | Disclosure | An app reads or cancels a request of another app | Request IDs and `conversation_key` count only inside the calling app | NFR-014 |
| T-09 | Disclosure | An app finds content of another app in the cache | The live chat belongs to one app and key. Another app always gets a new chat | NFR-014 |
| T-10 | Disclosure | Content stays in logs, files or backups | No content in logs, no content on disk, backup off. Pipes carry attachments, and descriptors of files are refused. | NFR-013 |
| T-11 | Disclosure | A crash report holds content | The server writes only its own crash mark: app, lane, time. Android's own crash dump is outside its control | NFR-013 |
| T-12 | Denial of service | An app fills the queue | 1 running and 2 waiting for each app, 30 starts in a minute, turns between apps, for answers and embeddings | AC-010.1, AC-010.6 |
| T-13 | Denial of service | An app never closes its pipe | The place is reserved before the first byte is read. The pipe has 10 s and a byte limit, and all waiting requests share 200 MB | AC-010.5, AC-010.7 |
| T-14 | Denial of service | A small file becomes a very large picture | The size is read before the picture is decoded | AC-008.6 |
| T-15 | Denial of service | A client does not read its events | One-way calls and an `ack`. After 64 events without one, the server joins the text and waits | AC-009.4 |
| T-16 | Denial of service | A bad request crashes the engine again and again | The gate writes a mark before the engine starts. After 2 native crashes with requests of one app in 10 minutes, its requests fail with `BUSY` for 10 minutes. An end by Android or by the person does not count, and the SDK's repeat counts once | AC-010.8 |
| T-17 | Elevation | An app calls the control interface | A separate service that is not exported, and a check of the user ID in each method | Contract test from a second app |
| T-18 | Elevation | An app uses pictures with only `CHAT` | Each kind of input is checked against the grant | AC-006.7 |
| T-19 | Elevation | Access continues after a removal | One removal covers requests that are being sent, wait or run, both lanes, and the live chat. The grant is checked again before the engine starts | AC-006.2 |
| T-20 | Elevation | A malformed picture attacks the decoder and reaches the data of other apps | Pictures are decoded in an isolated process without permissions, files or network. Audio is read by checked Kotlin code: [ADR 0008](adr/0008-isolated-picture-decoder.md) | Malformed files, slice 3 |
| T-21 | Denial of service | An app without access, or without requests, keeps the server or the model alive | Only an app with access and a request in the last 5 minutes counts as connected | AC-002.2 |
| T-22 | Tampering | A changed build step or a wrong key ships a false SDK or app | Build actions are pinned to a commit. The release stops if the certificate is not the published one. The SDK has a checksum | Release check |

The limits in T-13, T-15 and T-16 are provisional. The behaviour of each Android version is not tested yet.

## Accepted risks

| Risk | Reason |
|---|---|
| Text can persuade the model to call a wrong tool | No filter stops this. The client checks and confirms each tool call |
| An app can see from `queued` that some other app uses the model | It shows no name and no content |
| A rooted phone can read everything | Android's protection is the base of this design |
| On Android 8.1 and 9, a window can cover the text of the Allow screen without covering the button | Android reports this only from version 10 |
| The release key is lost or stolen | Clients pin this key. A new key needs a new SDK in each client. The key is kept in two places offline |
