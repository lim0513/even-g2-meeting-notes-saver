# Meeting Notes Saver

An Android companion app for **Meeting Notes**, a plugin for [Even Realities G2](https://www.evenrealities.com/) smart glasses. It does one thing: it receives the files the plugin exports (transcripts, audio, photos) and saves them to `Download/MeetingNotes` on the phone.

## Why it exists

Plugins run inside the Even App's web view. On Android that web view gives a plugin no way to hand a file to the phone:

- `navigator.share` does not exist there.
- A download link does nothing: no error, and no file.
- `showSaveFilePicker` exists, but the system dialog never opens.

What a plugin *can* do is send an HTTP request to another app on the same phone, over `127.0.0.1`. This app is that other app.

## Using it

1. Download the APK from the [Releases page](https://github.com/lim0513/even-g2-meeting-notes-saver/releases/latest) and tap it to install. Android asks you to allow installing from this source, because the app is not on Google Play. Then open the app once and allow notifications when asked.
2. The screen says "Ready to receive files". You don't need to open it again; it starts by itself after a restart.
3. In Meeting Notes (0.4.18 or later), tap "Export record" or "Export audio". The plugin shows "Saved to your phone: Download/MeetingNotes/…" with the real file name.

Files are named by the plugin (meeting title plus date and time). If a name is already taken, Android adds " (1)", so nothing is overwritten.

Without this app, Meeting Notes on Android falls back to copying the transcript as text.

## What it does on your phone

- Listens on `127.0.0.1:47126` only. Nothing outside the phone can reach it, and it never connects to the internet.
- Runs as a foreground service with a small permanent notification, because a plugin cannot launch another app; the port has to be open already. The notification has a "Turn off" action, and the app has an on/off switch.
- Saves through Android's MediaStore, so it needs no storage permission. This is why it requires Android 10 or later.
- Refuses requests that come from ordinary websites (see "Who may send files").

| Permission | Why |
|---|---|
| `INTERNET` | Android requires it to open any socket, including one on `127.0.0.1` |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Keep the receiver running |
| `POST_NOTIFICATIONS` | The permanent notification |
| `RECEIVE_BOOT_COMPLETED` | Start again after a restart |

The app is plain Java with no libraries, not even AndroidX. The release APK is about 43 KB.

## Protocol (version 1)

| Request | Response |
|---|---|
| `GET /ping` | `{"app":"meeting-notes-saver","version":"1.0.0","protocol":1}` |
| `POST /save?name=<file name>` with the file as the body and a `Content-Length` header | `{"ok":true,"name":"<name it was saved as>","folder":"Download/MeetingNotes","bytes":N}` |
| `OPTIONS *` | `204` (CORS preflight) |

Errors are `{"ok":false,"error":"…"}` with one of these statuses:

| Status | Meaning |
|---|---|
| 400 | No file name, or an empty file |
| 403 | The request's origin is not accepted |
| 404 | Unknown path |
| 411 | No `Content-Length` |
| 413 | Larger than 1 GiB |
| 415 | File type not accepted |
| 500 | Saving failed |

- Accepted file types: html, txt, ogg, wav, docx, pdf, jpg, jpeg, png, zip. To add one, edit `HttpServer.TYPES`.
- In the file name, path separators and control characters become `_`, and the base name is cut to 180 bytes of UTF-8.
- Responses carry CORS headers, so the page can read the answer and confirm that the file really was saved.

From a web page:

```js
const url = new URL('http://127.0.0.1:47126/save')
url.searchParams.set('name', 'Weekly sync-20261202-1000.html')
// A Blob without a type sends no Content-Type header, so the browser skips the preflight.
const r = await fetch(url, { method: 'POST', body: new Blob([html]) })
const j = await r.json()
// { ok: true, name: 'Weekly sync-20261202-1000.html', folder: 'Download/MeetingNotes', bytes: 1234 }
```

An Even Hub plugin that calls this must list `http://127.0.0.1:47126` in `network.whitelist` in its `app.json`.

### Who may send files

`HttpServer.originAllowed` decides by the request's `Origin` header:

- Accepted: no `Origin`, `null`, a non-http scheme, and loopback origins (`127.0.0.1`, `localhost`, `[::1]`, any port).
- Refused with 403: any other `http://` or `https://` origin, which means a website open in the phone's browser.

The rule is deliberately loose on the accepted side, because the origin of a plugin page inside the Android Even App is not documented. The cost of that: another app on the phone, or a sandboxed iframe (origin `null`), can also put a file of an accepted type into `Download/MeetingNotes`. A website can already trigger a download, so this adds little. A refused origin is shown on the app's screen.

## Building

You need JDK 17 or later (built here with JDK 21) and the Android SDK with platform 36.

```
echo "sdk.dir=/path/to/Android/Sdk" > local.properties
./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk
```

For a signed release build, put a `keystore.properties` file in the project root, then run `./gradlew assembleRelease`:

```
storeFile=/path/to/release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

The file is in `.gitignore`. A debug build and a release build are signed with different keys, so one cannot be installed over the other.

## Testing

With the app running on an emulator or a phone connected over adb:

```
adb forward tcp:47126 tcp:47126
curl http://127.0.0.1:47126/ping
curl --data-binary @notes.html -H 'Content-Type:' 'http://127.0.0.1:47126/save?name=notes.html'
```

curl does not exercise CORS. `tools/browser-test/` does: `serve.py` serves `test.html` on `127.0.0.1:8765`, which is the same kind of origin a plugin page has. Run `adb reverse tcp:8765 tcp:8765`, open `http://127.0.0.1:8765/test.html` in Chrome on the device, and the page posts its results back into `report-browser.json`.

## What has been verified

- Android 16 emulator, Chrome 133: saving, renaming on a duplicate name, every error above, the origin rule, CORS with and without a preflight, starting after a cold boot and after an update.
- A Samsung Galaxy S23 with the Even App and Meeting Notes 0.4.18: transcript and audio export both saved, and the plugin read the response.

Not verified: Android 10 to 15, and whether a phone's battery saver stops the service after several days.

## License

MIT. See [LICENSE](LICENSE).
