<script>
    import { t, locale } from './i18n.js';
    import { onDestroy } from 'svelte';
    let {
        error = '',
        mini = false,
        onexpand,
        onclose,
        onexternal,
        video,
        channel,
        programme,
        onback,
        onprevious,
        onnext,
        onretry,
        onfavorite,
        favorite = false,
        mode = 'auto',
        onmode,
        children,
    } = $props();
    let shell,
        visible = $state(true),
        paused = $state(true),
        muted = $state(false),
        volume = $state(1),
        duration = $state(0),
        position = $state(0),
        seekWindow = $state(null),
        aspect = $state(16 / 9),
        miniX = $state(1),
        miniY = $state(1),
        drag = null,
        buffering = $state(true),
        settings = $state(false),
        hideTimer;
    const stamp = (s) =>
        Number.isFinite(s) ? Math.floor(s / 60) + ':' + String(Math.floor(s % 60)).padStart(2, '0') : '0:00';
    function wake() {
        visible = true;
        clearTimeout(hideTimer);
        if (!paused && !settings) hideTimer = setTimeout(() => (visible = false), 4500);
    }
    function toggle() {
        if (!video) return;
        if (video.paused) video.play().catch(() => {});
        else video.pause();
        wake();
    }
    function fullscreen() {
        if (document.fullscreenElement) document.exitFullscreen?.();
        else if (shell.requestFullscreen) shell.requestFullscreen().catch(() => {});
        else video?.webkitEnterFullscreen?.();
    }
    function dragStart(event) {
        if (!mini || event.button !== 0 || event.target.closest('button')) return;
        drag = { id: event.pointerId, x: event.clientX, y: event.clientY, miniX, miniY, moved: false };
        shell.setPointerCapture(event.pointerId);
    }
    function dragMove(event) {
        if (!drag || drag.id !== event.pointerId) return;
        const dx = event.clientX - drag.x,
            dy = event.clientY - drag.y;
        if (Math.hypot(dx, dy) > 8) drag.moved = true;
        if (!drag.moved) return;
        const fraction = (value) => Math.min(1, Math.max(0, value));
        miniX = fraction(drag.miniX + dx / Math.max(1, window.innerWidth - shell.offsetWidth - 24));
        miniY = fraction(drag.miniY + dy / Math.max(1, window.innerHeight - shell.offsetHeight - 24));
    }
    function dragEnd(event) {
        if (drag?.id !== event.pointerId) return;
        if (!drag.moved && event.type === 'pointerup') onexpand();
        drag = null;
    }
    function seek(value) {
        if (video && seekWindow)
            video.currentTime = Math.max(seekWindow.start, Math.min(seekWindow.end, Number(value)));
    }
    function keys(e) {
        if (['INPUT', 'SELECT'].includes(e.target.tagName)) return;
        if (e.code === 'Space' || e.key === 'k') {
            e.preventDefault();
            e.stopPropagation();
            toggle();
        }
        if (e.key === 'f') {
            e.stopPropagation();
            fullscreen();
        }
        wake();
    }
    $effect(() => {
        if (!video) return;
        const v = video;
        const update = () => {
            paused = v.paused;
            muted = v.muted;
            volume = v.volume;
            duration = v.duration;
            if (v.videoWidth && v.videoHeight) aspect = v.videoWidth / v.videoHeight;
            position = v.currentTime;
            const ranges = v.seekable;
            seekWindow = null;
            if (Number.isFinite(duration) && duration > 0) {
                for (let i = 0; i < ranges.length; i++) {
                    const start = ranges.start(i),
                        end = ranges.end(i);
                    if (end > start && position >= start && position <= end) {
                        seekWindow = { start, end };
                        break;
                    }
                }
            }
        };
        const waiting = () => (buffering = true);
        const ready = () => {
            buffering = false;
            update();
            wake();
        };
        ['timeupdate', 'durationchange', 'progress', 'emptied', 'play', 'pause', 'volumechange', 'resize'].forEach(
            (e) => v.addEventListener(e, update),
        );
        v.addEventListener('waiting', waiting);
        v.addEventListener('loadstart', waiting);
        v.addEventListener('loadeddata', ready);
        v.addEventListener('playing', ready);
        v.addEventListener('error', ready);
        update();
        return () => {
            ['timeupdate', 'durationchange', 'progress', 'emptied', 'play', 'pause', 'volumechange', 'resize'].forEach(
                (e) => v.removeEventListener(e, update),
            );
            v.removeEventListener('waiting', waiting);
            v.removeEventListener('loadstart', waiting);
            v.removeEventListener('loadeddata', ready);
            v.removeEventListener('playing', ready);
            v.removeEventListener('error', ready);
        };
    });
    onDestroy(() => clearTimeout(hideTimer));
</script>

<!-- svelte-ignore a11y_no_noninteractive_element_interactions -->
<section
    class="cinema"
    class:failed={!!error}
    class:mini
    bind:this={shell}
    style:--mini-aspect={aspect}
    style:--mini-x={miniX}
    style:--mini-y={miniY}
    onpointerdown={dragStart}
    onpointermove={(event) => {
        if (mini) dragMove(event);
        else wake();
    }}
    onpointerup={dragEnd}
    onpointercancel={dragEnd}
    onfocusin={wake}
    onkeydown={keys}
    aria-label={$t('Video player')}
>
    <div class="video-slot">{@render children()}</div>
    {#if mini}
        <div class="mini-controls">
            <button onclick={onexpand} aria-label={$t('Return to player')}>⛶</button>
            <button onclick={onclose} aria-label={$t('Stop playback')}>×</button>
        </div>
    {:else}
        <button
            class="video-tap"
            aria-label={$t('Show controls')}
            onclick={() => {
                visible = !visible;
                if (visible) wake();
            }}
            tabindex="-1"
        ></button>
        {#if error}<div class="player-failure" role="alert">
                <span class="failure-icon">!</span>
                <h3>{$t('Playback unavailable')}</h3>
                <p>{$t(error)}</p>
                <div class="actions">
                    <button class="primary" onclick={onexternal}>{$t('Download stream for VLC')}</button><button
                        onclick={onretry}>{$t('Retry')}</button
                    >
                </div>
                <small
                    >{$t(
                        'Open the downloaded M3U file in VLC. It contains the private source link: do not share it.',
                    )}</small
                >
            </div>{:else if buffering}<div class="loading-video">
                <span class="spinner"></span><span>{$t('Connecting to channel…')}</span>
            </div>{/if}
        <div class="cinema-ui" class:concealed={!visible && !settings}>
            <div class="cinema-top">
                <button onclick={onback} aria-label={$t('Back to channels')}>←</button>
                <strong class="player-title">{channel.name}</strong>
                <div class="top-spacer"></div>
                <button aria-label={$t('Favorite')} aria-pressed={favorite} onclick={onfavorite}
                    >{favorite ? '♥' : '♡'}</button
                ><button
                    onclick={() => {
                        settings = !settings;
                        wake();
                    }}
                    aria-label={$t('Player settings')}>⚙</button
                >
            </div>
            {#if settings}<div class="player-settings">
                    <label
                        >{$t('Format')}<select value={mode} onchange={(e) => onmode(e.target.value)}
                            ><option value="auto">{$t('Automatic')}</option><option value="hls">HLS</option><option
                                value="native">{$t('Native video')}</option
                            ></select
                        ></label
                    ><button onclick={onretry}>{$t('↻ Retry connection')}</button><button
                        onclick={() => {
                            settings = false;
                            wake();
                        }}>{$t('Close')}</button
                    >
                </div>{/if}
            {#if !error}<div class="center-controls">
                    {#if seekWindow && position > seekWindow.start}
                        <button
                            class="jump-control"
                            onclick={() => seek(position - 15)}
                            aria-label={$t('Back 15 seconds')}><span aria-hidden="true">↶</span>15</button
                        >
                    {:else}<span class="transport-space"></span>{/if}
                    <button class="main-play" onclick={toggle} aria-label={paused ? $t('Play') : $t('Pause')}
                        >{paused ? '▶' : 'Ⅱ'}</button
                    >
                    {#if seekWindow && position < seekWindow.end}
                        <button
                            class="jump-control"
                            onclick={() => seek(position + 15)}
                            aria-label={$t('Forward 15 seconds')}><span aria-hidden="true">↷</span>15</button
                        >
                    {:else}<span class="transport-space"></span>{/if}
                </div>{/if}
            <div class="cinema-bottom" class:has-error={!!error}>
                <p class="eyebrow">{channel.group || $t('YOUR CHANNEL')}</p>
                <p class="programme">{programme?.title || $t('TV guide unavailable')}</p>
                {#if seekWindow}<div class="timeline">
                        <span>{stamp(position)}</span><input
                            aria-label={$t('Video position')}
                            type="range"
                            min={seekWindow.start}
                            max={seekWindow.end}
                            value={position}
                            oninput={(e) => seek(e.target.value)}
                        /><span>{stamp(duration)}</span>
                    </div>{:else}<div class="live-line"></div>{/if}
                <div class="playback-controls">
                    {#if !seekWindow}
                        <button onclick={onprevious} aria-label={$t('Previous channel')}>|◀</button>
                        <button onclick={onnext} aria-label={$t('Next channel')}>▶|</button>
                    {/if}
                    <button
                        aria-label={muted ? $t('Unmute') : $t('Mute')}
                        onclick={() => {
                            video.muted = !video.muted;
                        }}>{muted ? '♪ ×' : '♪'}</button
                    ><input
                        class="volume"
                        aria-label="Volume"
                        type="range"
                        min="0"
                        max="1"
                        step=".05"
                        value={volume}
                        oninput={(e) => (video.volume = Number(e.target.value))}
                    />
                    <div class="top-spacer"></div>
                    <span class="status-pill"
                        >{paused
                            ? $t('PAUSED')
                            : Number.isFinite(duration) && duration > 0
                              ? 'VIDEO'
                              : $t('NOW PLAYING')}</span
                    ><button onclick={fullscreen} aria-label={$t('Full screen')}>⛶</button>
                </div>
            </div>
        </div>
    {/if}
</section>
