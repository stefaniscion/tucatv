import { LocalizedError, currentLocale } from './i18n.js';
import { playNativeQueue } from './playback-queue.js';
import { Capacitor, registerPlugin } from '@capacitor/core';
export const isAndroid = Capacitor.getPlatform() === 'android';
export const isDesktop = location.protocol === 'tucatv:';
export const isNative = isAndroid || isDesktop;
const androidPlayer = registerPlugin('NativePlayer');
let bridgePromise;
function desktopCall(method, payload, onProgress) {
    bridgePromise ||= new Promise((resolve, reject) => {
        const timer = setTimeout(() => reject(new LocalizedError('Desktop connection unavailable')), 10000);
        const connect = () => {
            if (window.QWebChannel && window.qt?.webChannelTransport) {
                new window.QWebChannel(window.qt.webChannelTransport, (ch) => {
                    clearTimeout(timer);
                    resolve(ch.objects.native);
                });
            } else setTimeout(connect, 40);
        };
        connect();
    });
    return bridgePromise.then(
        (bridge) =>
            new Promise((resolve, reject) => {
                const id = crypto.randomUUID();
                function progress(requestId, received, total) {
                    if (requestId === id)
                        onProgress?.({
                            received,
                            total,
                            percent: total > 0 && received <= total ? Math.floor((received / total) * 100) : null,
                        });
                }
                function clean() {
                    bridge.completed.disconnect(done);
                    if (onProgress) bridge.progress?.disconnect(progress);
                }
                const timer = setTimeout(() => {
                    clean();
                    reject(new LocalizedError('Request timed out'));
                }, 180000);
                function done(requestId, json) {
                    if (requestId !== id) return;
                    clearTimeout(timer);
                    clean();
                    let result;
                    try {
                        result = JSON.parse(json);
                    } catch {
                        return reject(new LocalizedError('Invalid desktop response'));
                    }
                    result.error ? reject(Error(result.error)) : resolve(result);
                }
                bridge.completed.connect(done);
                if (onProgress) bridge.progress?.connect(progress);
                bridge.request(id, method, JSON.stringify(payload));
            }),
    );
}
const nativeCall = (method, payload, onProgress) =>
    isDesktop ? desktopCall(method, payload, onProgress) : androidPlayer[method](payload);
export const NativePlayer = {
    play: async (payload) => {
        await setNativeLanguage(currentLocale());
        return playNativeQueue(nativeCall, payload);
    },
};
export async function nativeImage(url) {
    if (isDesktop) return (await desktopCall('image', { url })).data;
    return (await androidPlayer.image({ url })).data;
}
export async function nativeText(url, onProgress) {
    if (isDesktop) return (await desktopCall('text', { url }, onProgress)).data;
    const requestId = crypto.randomUUID();
    let listener;
    try {
        if (onProgress)
            listener = await androidPlayer.addListener('downloadProgress', (p) => {
                if (p.requestId === requestId)
                    onProgress({
                        received: p.received,
                        total: p.total,
                        percent: p.total > 0 && p.received <= p.total ? Math.floor((p.received / p.total) * 100) : null,
                    });
            });
        return (await androidPlayer.text({ url, requestId })).data;
    } finally {
        await listener?.remove();
    }
}
// The playlist stays in private cache. Only bounded chunks cross the WebView bridge.
export async function nativePlaylist(url, onProgress, conditions = {}) {
    const requestId = crypto.randomUUID();
    let listener;
    try {
        if (!isDesktop)
            listener = await androidPlayer.addListener('downloadProgress', (p) => {
                if (p.requestId === requestId)
                    onProgress?.({
                        received: p.received,
                        total: p.total,
                        percent: p.total > 0 && p.received <= p.total ? Math.floor((p.received / p.total) * 100) : null,
                    });
            });
        const { handle, size, notModified, etag, lastModified } = await nativeCall(
            'downloadPlaylist',
            { url, requestId, etag: conditions.etag || '', lastModified: conditions.lastModified || '' },
            onProgress,
        );
        if (notModified)
            return {
                notModified: true,
                etag: conditions.etag || '',
                lastModified: conditions.lastModified || '',
                dispose: async () => {},
            };
        let closed = false;
        const dispose = async () => {
            if (!closed) {
                closed = true;
                await nativeCall('closePlaylist', { handle });
            }
        };
        const stream = new ReadableStream(
            {
                async pull(controller) {
                    try {
                        const part = await nativeCall('readPlaylistChunk', { handle });
                        if (part.done) {
                            controller.close();
                            await dispose();
                        } else {
                            const raw = atob(part.data),
                                bytes = new Uint8Array(raw.length);
                            for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
                            controller.enqueue(bytes);
                        }
                    } catch (error) {
                        controller.error(error);
                        await dispose();
                    }
                },
                cancel: dispose,
            },
            { highWaterMark: 0 },
        );
        return { stream, total: size, etag, lastModified, dispose };
    } finally {
        await listener?.remove();
    }
}
export const nativeDeviceInfo = () => (isAndroid ? androidPlayer.deviceInfo() : Promise.resolve({ tv: false }));
export const playbackState = () => nativeCall('getPlaybackState', {});
export const resumePlayback = () => nativeCall('resumePlayback', {});
export const stopPlayback = () => nativeCall('stopPlayback', {});
export const exitToHome = () => androidPlayer.exitToHome();
export async function watchPlayback(callback) {
    if (!isDesktop) return androidPlayer.addListener('playbackState', callback);
    const initial = await desktopCall('getPlaybackState', {});
    const bridge = await bridgePromise;
    const listener = (json) => {
        try {
            callback(JSON.parse(json));
        } catch {}
    };
    bridge.playbackState.connect(listener);
    callback(initial);
    return { remove: () => bridge.playbackState.disconnect(listener) };
}

export const setNativeLanguage = (language) => nativeCall('setLanguage', { language });
