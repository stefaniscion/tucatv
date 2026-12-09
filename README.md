# TucaTV

Client-side IPTV player for the web, Android and Android TV, Windows, and Linux. It supports M3U playlists, XMLTV guides, live TV and video on demand, favorites, hidden categories, and navigation by keyboard or TV remote.

The platforms share a Svelte interface. Android uses Capacitor and libVLC. The desktop app uses PySide6 and libVLC. TucaTV runs without an application server.

## Web

Use the Node.js version in [`.nvmrc`](.nvmrc). The supported range is declared in [`package.json`](package.json).

```sh
npm ci
npm run dev
```

Run `npm run build` to generate `dist/`. Use `npm run preview` to preview the production build locally, or deploy `dist/` to a static host. Playback and guide imports in the browser depend on codec support and the browser's CORS and mixed-content rules.

## Android and Android TV

Use JDK 17 and install Android Platform Tools, the SDK platform declared in [`android/variables.gradle`](android/variables.gradle), and the build tools required by the [release script](scripts/build_android.py). Set `JAVA_HOME` and `ANDROID_HOME` and accept the SDK licenses.

```sh
npm ci
npm run android:sync
cd android
./gradlew :app:assembleDebug
```

On Windows use `gradlew.bat`. The debug APK is written to `android/app/build/outputs/apk/debug/app-debug.apk`.

For a signed build, run `npm run android:release` from the repository root with Python available. The [release script](scripts/build_android.py) defines the signing inputs and prints the path to the verified APK under `artifacts/android/`. Keep signing material out of Git.

The release version comes from [`package.json`](package.json). Android's [`versionCode`](android/app/build.gradle) is the upload sequence number and must increase for updates.

## Windows and Linux

Use Python 3.12 and install VLC/libVLC for the same architecture as Python. On Linux, install the Qt/XCB system dependencies and use X11 or XWayland for video playback.

```sh
python -m venv .venv
. .venv/bin/activate
python -m pip install -r desktop/requirements.txt
npm ci
npm run desktop:prepare
python desktop/main.py
```

On Windows PowerShell, activate the environment with `.\.venv\Scripts\Activate.ps1`.

To build a Debian package on a compatible amd64 host with `dpkg-dev` and the native dependencies, run `bash desktop/build-linux.sh`. The Debian runtime dependencies are declared in [`desktop/package-linux.py`](desktop/package-linux.py).

For a Windows directory build, run the following on Windows after building the web interface.

```powershell
python -m PyInstaller --noconfirm --clean --name TucaTV --windowed --add-data "dist;web" --distpath desktop-output --workpath desktop-work --specpath desktop-work desktop/main.py
```

Distribute the whole output directory and install VLC separately on the target PC.

## Validation

```sh
npm test
npm run build
npx playwright install chromium
npm run test:ui
python -m unittest discover -s desktop/tests
```

The [Android tests](android/tests/) can also run directly with a JDK. Browser tests exercise the interface with synthetic playlists and guides. Verify streaming, audio routing, picture-in-picture and remote navigation on the target device.

Install the [Python development dependencies](desktop/requirements-dev.txt) before running `npm run format:check` or `npm run format`.

## Playback and catalogue

Use the player controls to skip back or forward by 15 seconds when the stream is seekable. Returning to the Android catalogue keeps playback in system Picture-in-Picture on compatible phones and tablets. Android TV and devices without system PiP continue playback in the background. The catalogue playback bar can reopen the player or stop playback. Use the player controls to return to full size or stop playback.

In the channel grid, hold **OK** on a remote, long-press on touch, right-click, or use **Shift+F10** to open channel actions. **Back** closes the menu and restores focus to the channel.

VOD episodes named with a season and episode marker such as `S02E03` or `2x03` appear under one series. TucaTV saves progress locally and offers to resume a partially watched film or episode.

## Programme guides

In **Settings → Manage EPG**, you can configure playlist-specific XMLTV guides, import local XML and manage Rytec updates. Playlist guides take precedence over Rytec. Channel matching uses the playlist's `tvg-id` and the XMLTV channel ID.

On Android TV, the guide opens a single-channel agenda with controls for changing channel and time window. TucaTV refreshes eligible Rytec feeds in parallel and imports programmes for channels in the loaded playlists. It tries alternate mirrors when available and keeps the previous cache if an update fails. Users can update manually, stop a run, inspect errors and clear the cache.

The bundled [Rytec catalogue](src/epg/rytec.json) comes from [oe-alliance/EPGImport-Sources](https://github.com/oe-alliance/EPGImport-Sources/blob/main/rytec.sources.xml). Preserve source IDs when updating the catalogue so existing preferences and cached guides remain associated with their sources.

## Localization

The web and native hosts share [translation catalogues](src/locales/). Use the English source text as the key and keep interpolation placeholders consistent across languages. Run the normal web build and Android sync or desktop preparation to include translation changes in native builds.

## License

See [LICENSE](LICENSE). Third-party components retain their own licenses.
