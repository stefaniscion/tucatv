"""TucaTV Desktop: shared Svelte UI + native libVLC, without a local HTTP server."""

import os
import sys
import json
import mimetypes
import time
import uuid
from pathlib import Path
from concurrent.futures import ThreadPoolExecutor

ROOT = Path(getattr(sys, "_MEIPASS", Path(__file__).resolve().parent))
if sys.platform == "win32":
    engine = ROOT / "vlc"
    if engine.exists():
        os.environ["PYTHON_VLC_LIB_PATH"] = str(engine / "libvlc.dll")
        os.environ["PYTHON_VLC_MODULE_PATH"] = str(engine)
        os.environ["VLC_PLUGIN_PATH"] = str(engine / "plugins")
        dll_handle = os.add_dll_directory(str(engine))
else:
    # libVLC embedding uses an X11 window ID; XWayland is supported.
    os.environ.setdefault("QT_QPA_PLATFORM", "xcb")

from PySide6.QtCore import (
    QObject,
    Signal,
    Slot,
    QUrl,
    QBuffer,
    QByteArray,
    QIODevice,
    Qt,
    QTimer,
    QStandardPaths,
    QSettings,
)
from PySide6.QtGui import QIcon, QShortcut, QKeySequence
from PySide6.QtWidgets import (
    QApplication,
    QMainWindow,
    QWidget,
    QStackedWidget,
    QVBoxLayout,
    QHBoxLayout,
    QPushButton,
    QLabel,
    QSlider,
    QComboBox,
    QMessageBox,
)
from PySide6.QtWebEngineCore import (
    QWebEngineUrlScheme,
    QWebEngineUrlSchemeHandler,
    QWebEngineUrlRequestJob,
    QWebEngineProfile,
    QWebEnginePage,
    QWebEngineSettings,
)
from PySide6.QtWebEngineWidgets import QWebEngineView
from PySide6.QtWebChannel import QWebChannel
from network import download, valid_url, PlaylistDownloads
from playback_queue import PlaybackQueue
from i18n import Translator

scheme = QWebEngineUrlScheme(b"tucatv")
scheme.setSyntax(QWebEngineUrlScheme.Syntax.HostAndPort)
scheme.setDefaultPort(443)
scheme.setFlags(
    QWebEngineUrlScheme.Flag.SecureScheme
    | QWebEngineUrlScheme.Flag.LocalScheme
    | QWebEngineUrlScheme.Flag.LocalAccessAllowed
)
QWebEngineUrlScheme.registerScheme(scheme)


class Assets(QWebEngineUrlSchemeHandler):
    def requestStarted(self, job):
        if job.requestMethod() != b"GET" or job.requestUrl().host() != "app":
            job.fail(QWebEngineUrlRequestJob.Error.RequestDenied)
            return
        relative = job.requestUrl().path().lstrip("/") or "index.html"
        target = (ROOT / "web" / relative).resolve()
        if not target.is_relative_to((ROOT / "web").resolve()) or not target.is_file():
            job.fail(QWebEngineUrlRequestJob.Error.UrlNotFound)
            return
        data = target.read_bytes()
        if relative == "index.html":
            data = data.replace(b"</head>", b'<script src="qrc:///qtwebchannel/qwebchannel.js"></script></head>')
        mime = {".js": "application/javascript", ".css": "text/css", ".svg": "image/svg+xml"}.get(
            target.suffix, mimetypes.guess_type(str(target))[0] or "application/octet-stream"
        )
        buffer = QBuffer(job)
        buffer.setData(QByteArray(data))
        buffer.open(QIODevice.OpenModeFlag.ReadOnly)
        job.reply(mime.encode(), buffer)


class TrustedPage(QWebEnginePage):
    def acceptNavigationRequest(self, url, navigation_type, main_frame):
        return url.scheme() == "tucatv" and url.host() == "app"

    def createWindow(self, window_type):
        return None


class Bridge(QObject):
    completed = Signal(str, str)
    progress = Signal(str, float, float)
    playbackState = Signal(str)

    def __init__(self, window):
        super().__init__(window)
        self.window = window
        self.pool = ThreadPoolExecutor(max_workers=4)
        self.downloads = PlaylistDownloads()
        self.queues = {}

    @Slot(str, str, str)
    def request(self, request_id, method, raw):
        try:
            payload = json.loads(raw)
            if method == "setLanguage":
                self.window.set_language(payload.get("language"))
                self.completed.emit(request_id, "{}")
                return
            if method == "beginQueue":
                for queue in self.queues.values():
                    queue.close()
                self.queues.clear()
                handle = str(uuid.uuid4())
                self.queues[handle] = PlaybackQueue()
                self.completed.emit(request_id, json.dumps({"handle": handle}))
                return
            if method in ("appendQueue", "closeQueue"):
                handle = payload.get("handle")
                if method == "appendQueue":
                    self.queues[handle].append(payload.get("items", []))
                else:
                    queue = self.queues.pop(handle, None)
                    if queue:
                        queue.close()
                self.completed.emit(request_id, "{}")
                return
            if method == "getPlaybackState":
                self.completed.emit(request_id, json.dumps(self.window.playback_state()))
                return
            if method in ("resumePlayback", "stopPlayback"):
                if method == "resumePlayback":
                    self.window.show_player()
                else:
                    self.window.stop_playback()
                self.completed.emit(request_id, json.dumps(self.window.playback_state()))
                return
            if method == "play":
                valid_url(payload.get("url"))
                self.window.play(payload)
                self.completed.emit(request_id, "{}")
                return
            progress = lambda received, total: self.progress.emit(request_id, received, total)
            if method == "downloadPlaylist":
                future = self.pool.submit(
                    self.downloads.download,
                    valid_url(payload.get("url")),
                    progress,
                    {
                        "etag": payload.get("etag", ""),
                        "lastModified": payload.get("lastModified", ""),
                    },
                )
            elif method == "readPlaylistChunk":
                future = self.pool.submit(self.downloads.read, payload.get("handle"))
            elif method == "closePlaylist":
                future = self.pool.submit(self.downloads.close, payload.get("handle"))
            elif method in ("text", "image"):
                future = self.pool.submit(
                    download, valid_url(payload.get("url")), method == "image", progress if method == "text" else None
                )
            else:
                raise ValueError("Unsupported operation")

            def done(task):
                try:
                    value = task.result()
                    result = value if isinstance(value, dict) else {"data": value}
                except Exception:
                    result = {"error": self.window.tr("Source unavailable or invalid format")}
                try:
                    self.completed.emit(request_id, json.dumps(result))
                except RuntimeError:
                    pass

            future.add_done_callback(done)
        except Exception:
            self.completed.emit(request_id, json.dumps({"error": self.window.tr("Unable to open the source")}))


class Window(QMainWindow):
    def __init__(self):
        super().__init__()
        self.setWindowTitle("TucaTV")
        self.resize(1280, 800)
        self.setMinimumSize(760, 540)
        self.settings = QSettings()
        self.translator = Translator(ROOT / "web", self.settings.value("language"))
        self.translated_widgets = []
        self.setWindowIcon(QIcon(str(ROOT / "web" / "tucatv-mark.svg")))
        self.engine = None
        self.player = None
        self.queue = PlaybackQueue()
        self.playlist_id = ""
        self.last_played = None
        self.confirmed = False
        self.vod = False
        self.resume_ms = 0
        saved_progress = self.settings.value("vodProgress", "{}")
        try:
            self.saved_progress = json.loads(saved_progress)
        except (TypeError, ValueError):
            self.saved_progress = {}
        self.progress = self.saved_progress.copy()
        self.known_duration = 0
        self.last_progress_at = 0
        self.finished = False
        self.index = 0
        self.dragging = False
        self.tracks_loaded = False
        self.stack = QStackedWidget()
        self.setCentralWidget(self.stack)
        self.catalogue = QWidget()
        self.catalogue_layout = QVBoxLayout(self.catalogue)
        self.catalogue_layout.setContentsMargins(0, 0, 0, 0)
        self.web = QWebEngineView()
        self.catalogue_layout.addWidget(self.web)
        self.stack.addWidget(self.catalogue)
        self.profile = QWebEngineProfile("TucaTV", self)
        data = QStandardPaths.writableLocation(QStandardPaths.StandardLocation.AppDataLocation)
        self.profile.setPersistentStoragePath(str(Path(data) / "web"))
        self.profile.setCachePath(str(Path(data) / "cache"))
        self.handler = Assets(self)
        self.profile.installUrlSchemeHandler(b"tucatv", self.handler)
        self.page = TrustedPage(self.profile, self.web)
        self.web.setPage(self.page)
        self.page.settings().setAttribute(QWebEngineSettings.WebAttribute.LocalContentCanAccessRemoteUrls, False)
        self.channel = QWebChannel(self.page)
        self.bridge = Bridge(self)
        self.channel.registerObject("native", self.bridge)
        self.page.setWebChannel(self.channel)
        self.web.load(QUrl("tucatv://app/"))
        self.screen = QWidget()
        self.screen.setStyleSheet(
            "QPushButton { background: transparent; color: #f5f5f5; border: 1px solid transparent; "
            "border-radius: 16px; padding: 3px 8px; } "
            "QPushButton:hover { background: #ffffff22; } "
            "QPushButton:focus { border-color: #ff8a24; }"
        )
        layout = QVBoxLayout(self.screen)
        layout.setContentsMargins(16, 12, 16, 12)
        top = QHBoxLayout()
        top.addWidget(self.button("← Catalogue", self.back))
        self.title = QLabel("TucaTV")
        top.addWidget(self.title, 1)
        top.addWidget(self.button("Full screen", self.fullscreen))
        layout.addLayout(top)
        self.video = QWidget()
        self.video.setAttribute(Qt.WidgetAttribute.WA_NativeWindow)
        self.video.setStyleSheet("background:black")
        layout.addWidget(self.video, 1)
        self.player_layout = layout
        self.mini = False
        self.status = QLabel("")
        self.status.setWordWrap(True)
        layout.addWidget(self.status)
        self.seek = QSlider(Qt.Orientation.Horizontal)
        self.seek.setRange(0, 1000)
        self.seek.sliderPressed.connect(lambda: setattr(self, "dragging", True))
        self.seek.sliderReleased.connect(self.seek_to)
        layout.addWidget(self.seek)
        controls = QHBoxLayout()
        controls.addWidget(self.button("⏮ Previous", lambda: self.step(-1)))
        self.toggle_button = self.button("Pause", self.toggle)
        self.rewind_button = self.button("↶ 15", lambda: self.jump(-15000))
        self.forward_button = self.button("15 ↷", lambda: self.jump(15000))
        self.rewind_button.setAccessibleName(self.tr("Back 15 seconds"))
        self.forward_button.setAccessibleName(self.tr("Forward 15 seconds"))
        self.rewind_button.hide()
        self.forward_button.hide()
        self.seek.hide()
        controls.addWidget(self.rewind_button)
        controls.addWidget(self.toggle_button)
        controls.addWidget(self.forward_button)
        controls.addWidget(self.button("Next ⏭", lambda: self.step(1)))
        controls.addWidget(self.button("Retry", self.retry))
        controls.addWidget(self.label("Volume"))
        self.volume = QSlider(Qt.Orientation.Horizontal)
        self.volume.setRange(0, 100)
        self.volume.setValue(80)
        self.volume.setMaximumWidth(130)
        self.volume.valueChanged.connect(lambda v: self.player.audio_set_volume(v) if self.player else None)
        controls.addWidget(self.volume)
        self.elapsed = QLabel("")
        controls.addWidget(self.elapsed)
        controls.addStretch()
        layout.addLayout(controls)
        tracks = QHBoxLayout()
        tracks.addWidget(self.label("Audio"))
        self.audio = QComboBox()
        tracks.addWidget(self.audio)
        tracks.addWidget(self.label("Subtitles"))
        self.subtitles = QComboBox()
        tracks.addWidget(self.subtitles)
        tracks.addStretch()
        layout.addLayout(tracks)
        self.audio.activated.connect(lambda i: self.player.audio_set_track(self.audio.itemData(i)))
        self.subtitles.activated.connect(lambda i: self.player.video_set_spu(self.subtitles.itemData(i)))
        self.stack.addWidget(self.screen)
        self.timer = QTimer(self)
        self.timer.setInterval(500)
        self.timer.timeout.connect(self.update_player)
        QShortcut(QKeySequence("Escape"), self, activated=self.escape)
        QShortcut(QKeySequence("Space"), self.screen, activated=self.toggle)
        QShortcut(QKeySequence("F"), self.screen, activated=self.fullscreen)

    def tr(self, key):
        return self.translator.text(key)

    def set_language(self, language):
        self.translator.set_language(language)
        self.settings.setValue("language", language)
        for widget, key in self.translated_widgets:
            widget.setText(self.tr(key))
        if self.player:
            self.update_player()

    def label(self, key):
        widget = QLabel(self.tr(key))
        self.translated_widgets.append((widget, key))
        return widget

    def button(self, title, callback):
        button = QPushButton(self.tr(title))
        self.translated_widgets.append((button, title))
        button.setMinimumHeight(40)
        button.clicked.connect(callback)
        return button

    def ensure_engine(self):
        if self.engine:
            return
        import vlc

        self.vlc = vlc
        self.engine = vlc.Instance("--no-video-title-show", "--network-caching=1500", "--no-media-library", "--quiet")
        if not self.engine:
            raise RuntimeError("libVLC unavailable")
        self.player = self.engine.media_player_new()
        self.attach_video()
        self.player.video_set_mouse_input(False)
        self.player.video_set_key_input(False)

    def attach_video(self):
        window_id = int(self.video.winId())
        if sys.platform == "win32":
            self.player.set_hwnd(window_id)
        else:
            self.player.set_xwindow(window_id)

    def play(self, payload):
        try:
            self.ensure_engine()
        except Exception:
            QMessageBox.warning(
                self,
                self.tr("Player unavailable"),
                self.tr(
                    "The VLC engine is unavailable. Install VLC/libVLC and its plugins, or include the VLC runtime with the app."
                ),
            )
            raise
        queue = self.bridge.queues.pop(payload.get("queueHandle"), None)
        if queue is None or not len(queue):
            if queue is not None:
                queue.close()
            raise ValueError("Playback queue unavailable")
        self.save_progress()
        self.confirmed = False
        self.queue.close()
        self.queue = queue
        self.playlist_id = payload.get("playlistId", "")
        self.index = max(0, min(int(payload.get("index", 0)), len(self.queue) - 1))
        self.vod = bool(payload.get("vod"))
        self.resume_ms = max(0, int(payload.get("resumeMs", 0)))
        self.show_player()
        self.retry()

    def retry(self):
        if not self.player or not self.queue:
            return
        self.save_progress()
        self.player.stop()
        self.finished = False
        self.known_duration = 0
        item = self.queue[self.index]
        self.title.setText(item["title"])
        self.status.setText(self.tr("Connecting…"))
        self.tracks_loaded = False
        self.confirmed = False
        self.audio.clear()
        self.subtitles.clear()
        media = self.engine.media_new_location(item["url"])
        self.player.set_media(media)
        media.release()
        self.player.audio_set_volume(self.volume.value())
        self.player.play()
        self.timer.start()

    def step(self, delta):
        if self.queue:
            self.save_progress()
            self.confirmed = False
            self.resume_ms = 0
            self.index = (self.index + delta) % len(self.queue)
            self.retry()

    def toggle(self):
        if self.player:
            self.player.pause()

    def seek_to(self):
        if self.player and self.player.is_seekable():
            self.player.set_position(self.seek.value() / 1000)
        self.dragging = False

    def fullscreen(self):
        self.showNormal() if self.isFullScreen() else self.showFullScreen()

    def escape(self):
        if self.isFullScreen():
            self.showNormal()
        elif self.stack.currentWidget() == self.screen:
            self.back()

    def jump(self, delta):
        if self.player and self.player.is_seekable() and self.player.get_length() > 0:
            self.player.set_time(max(0, min(self.player.get_length(), self.player.get_time() + delta)))

    def resizeEvent(self, event):
        super().resizeEvent(event)
        if getattr(self, "mini", False):
            self.place_mini()

    def place_mini(self):
        try:
            video_width, video_height = self.player.video_get_size()
        except Exception:
            video_width = video_height = 0
        aspect = video_width / video_height if video_width and video_height else 16 / 9
        width = min(180, self.stack.width() // 3, max(1, round(self.stack.height() * 0.25 * aspect)))
        height = max(1, round(width / aspect))
        gap = 12
        self.video.setGeometry(
            self.catalogue.width() - width - gap, self.catalogue.height() - height - gap, width, height
        )
        self.video.raise_()

    def back(self):
        self.save_progress()
        self.stack.setCurrentWidget(self.catalogue)
        if self.player and self.queue:
            self.mini = True
            self.video.setParent(self.catalogue)
            self.attach_video()
            self.place_mini()
            self.video.show()
        self.web.setFocus()
        self.bridge.playbackState.emit(json.dumps(self.playback_state()))

    def show_player(self):
        if self.mini:
            self.mini = False
            self.video.setParent(self.screen)
            self.player_layout.insertWidget(1, self.video, 1)
            self.attach_video()
            self.video.show()
        self.stack.setCurrentWidget(self.screen)
        self.toggle_button.setFocus()

    def stop_playback(self):
        self.save_progress()
        self.timer.stop()
        if self.player:
            self.player.stop()
        self.confirmed = False
        self.queue.close()
        self.queue = PlaybackQueue()
        if self.mini:
            self.mini = False
            self.video.setParent(self.screen)
            self.player_layout.insertWidget(1, self.video, 1)
            self.attach_video()
            self.video.show()
        self.stack.setCurrentWidget(self.catalogue)

    def save_progress(self, ended=False):
        if not self.vod or not self.confirmed or not self.player or not self.queue or (self.finished and not ended):
            return
        duration, position = self.player.get_length(), self.player.get_time()
        if duration > 0:
            self.known_duration = duration
        if self.known_duration <= 0 or (not ended and position < 5000):
            return
        url = self.queue[self.index]["url"]
        key = self.playlist_id + "|" + url
        entry = {
            "url": url,
            "playlistId": self.playlist_id,
            "position": position,
            "duration": self.known_duration,
            "ended": ended,
            "at": int(time.time() * 1000),
        }
        self.progress[key] = entry
        self.saved_progress[key] = entry
        self.settings.setValue("vodProgress", json.dumps(self.saved_progress))

    def playback_state(self):
        entries = list(self.progress.values())
        self.progress.clear()
        return {
            "available": bool(self.queue),
            "title": self.title.text(),
            "url": self.queue[self.index]["url"] if self.queue else "",
            "playlistId": self.playlist_id,
            "lastPlayed": self.last_played,
            "progress": entries,
        }

    def update_player(self):
        if not self.player:
            return
        if self.player.is_playing() and not self.confirmed:
            self.confirmed = True
            self.last_played = {
                "url": self.queue[self.index]["url"],
                "playlistId": self.playlist_id,
                "at": int(time.time() * 1000),
            }
            self.bridge.playbackState.emit(json.dumps(self.playback_state()))
        state = self.player.get_state()
        self.toggle_button.setText(self.tr("Pause" if self.player.is_playing() else "Play"))
        if state == self.vlc.State.Error:
            self.status.setText(self.tr("Playback failed: check the source, connection and access."))
            self.timer.stop()
        elif state in (self.vlc.State.Opening, self.vlc.State.Buffering):
            self.status.setText(self.tr("Connecting / buffering…"))
        elif state == self.vlc.State.Ended:
            self.status.setText(self.tr("Playback ended"))
        else:
            self.status.setText("")
        position, duration = self.player.get_time(), self.player.get_length()
        can_seek = bool(self.player.is_seekable()) and duration > 0 and position >= 0
        self.seek.setVisible(can_seek)
        self.rewind_button.setVisible(can_seek and position > 0)
        self.forward_button.setVisible(can_seek and position < duration)
        if self.resume_ms and can_seek:
            self.player.set_time(min(self.resume_ms, self.player.get_length()))
            self.resume_ms = 0
        if state == self.vlc.State.Ended and not self.finished:
            self.finished = True
            self.save_progress(True)
        elif not self.finished and time.monotonic() - self.last_progress_at > 5:
            self.last_progress_at = time.monotonic()
            self.save_progress()
        if not self.dragging:
            self.seek.setValue(max(0, int(self.player.get_position() * 1000)))

        def stamp(ms):
            seconds = max(0, ms // 1000)
            return f"{seconds//60}:{seconds%60:02d}"

        length = self.player.get_length()
        self.elapsed.setText(stamp(self.player.get_time()) + (" / " + stamp(length) if length > 0 else " · LIVE"))
        if self.player.is_playing() and not self.tracks_loaded:
            for combo, descriptions, selected in [
                (self.audio, self.player.audio_get_track_description(), self.player.audio_get_track()),
                (self.subtitles, self.player.video_get_spu_description(), self.player.video_get_spu()),
            ]:
                combo.clear()
                for track_id, title in descriptions or []:
                    combo.addItem(title.decode("utf-8", "replace") if isinstance(title, bytes) else title, track_id)
                combo.setCurrentIndex(combo.findData(selected))
            self.tracks_loaded = self.audio.count() > 0

    def closeEvent(self, event):
        self.save_progress()
        self.timer.stop()
        if self.player:
            self.player.stop()
            self.player.release()
        if self.engine:
            self.engine.release()
        self.queue.close()
        for queue in self.bridge.queues.values():
            queue.close()
        self.bridge.downloads.shutdown()
        self.bridge.pool.shutdown(wait=False, cancel_futures=True)
        self.web.setPage(QWebEnginePage(self.web))
        self.page.deleteLater()
        event.accept()


def main():
    app = QApplication(sys.argv)
    app.setApplicationName("TucaTV")
    app.setOrganizationName("TucaTV")
    app.setStyleSheet(
        "QWidget{background:#080808;color:#eee;font-size:14px} QPushButton,QComboBox{background:#202020;border:1px solid #444;border-radius:7px;padding:7px 12px} QPushButton:hover,QPushButton:focus{border-color:#ff8a24;color:#ff8a24} QSlider::groove:horizontal{height:4px;background:#444} QSlider::handle:horizontal{background:#ff8a24;width:14px;margin:-5px 0;border-radius:6px} QLabel{background:transparent}"
    )
    window = Window()
    window.show()
    return app.exec()


if __name__ == "__main__":
    sys.exit(main())
