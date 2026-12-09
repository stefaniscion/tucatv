<script>
    import { tick } from 'svelte';
    import { t } from './i18n.js';
    import { focusControl } from './tv-navigation.js';

    let { children, play, favorite, favorites, guide } = $props();
    let menu = $state(null),
        dialog,
        origin;

    const headingId = $props.id();

    function dismissOutside(event) {
        if (event.target !== dialog) return;
        const { left, right, top, bottom } = dialog.getBoundingClientRect();
        if (event.clientX < left || event.clientX > right || event.clientY < top || event.clientY > bottom) {
            event.preventDefault();
            dialog.close();
        }
    }

    async function open(item, tile) {
        menu = item;
        origin = tile;
        await tick();
        if (dialog?.isConnected && !dialog.open) dialog.showModal();
    }

    function actions(tile, initial) {
        let item = initial,
            timer,
            pointer,
            key,
            suppressUntil = 0;
        function cancel() {
            clearTimeout(timer);
        }
        function show() {
            cancel();
            suppressUntil = performance.now() + 1200;
            open(item, tile);
        }
        function pointerDown(event) {
            if (event.button !== 0) return;
            suppressUntil = 0;
            pointer = { id: event.pointerId, x: event.clientX, y: event.clientY };
            if (event.pointerType !== 'mouse') timer = setTimeout(show, 450);
        }
        function pointerMove(event) {
            if (
                pointer?.id === event.pointerId &&
                Math.hypot(event.clientX - pointer.x, event.clientY - pointer.y) > 12
            ) {
                pointer = null;
                cancel();
            }
        }
        function pointerEnd() {
            pointer = null;
            cancel();
        }
        function context(event) {
            event.preventDefault();
            show();
        }
        function keyDown(event) {
            if (event.key === 'ContextMenu' || event.key === 'Menu' || (event.shiftKey && event.key === 'F10')) {
                context(event);
                return;
            }
            if (event.key !== 'Enter' && event.key !== ' ') return;
            event.preventDefault();
            if (!event.repeat && !key) {
                suppressUntil = 0;
                key = event.key;
                timer = setTimeout(show, 450);
            }
        }
        function keyUp(event) {
            if (event.key !== key) return;
            key = null;
            cancel();
            event.preventDefault();
            if (!dialog.open && performance.now() >= suppressUntil) {
                suppressUntil = performance.now() + 300;
                play(item);
            }
        }
        function click(event) {
            if (dialog.open || key || performance.now() < suppressUntil) {
                event.preventDefault();
                return;
            }
            play(item);
        }
        function blur() {
            key = null;
            cancel();
        }
        const listeners = {
            pointerdown: pointerDown,
            pointermove: pointerMove,
            pointerup: pointerEnd,
            pointercancel: pointerEnd,
            contextmenu: context,
            keydown: keyDown,
            keyup: keyUp,
            click,
            blur,
        };
        for (const [type, handler] of Object.entries(listeners)) tile.addEventListener(type, handler);
        return {
            update(value) {
                item = value;
            },
            destroy() {
                cancel();
                for (const [type, handler] of Object.entries(listeners)) tile.removeEventListener(type, handler);
            },
        };
    }
</script>

{@render children(actions)}
<dialog
    class="channel-menu"
    bind:this={dialog}
    aria-labelledby={headingId}
    onpointerdown={dismissOutside}
    onclose={() => {
        menu = null;
        focusControl(origin);
    }}
>
    {#if menu}
        <h2 id={headingId}>{menu.name}</h2>
        <button
            aria-pressed={favorites.includes(menu.url)}
            onclick={() => {
                favorite(menu);
                dialog.close();
            }}
        >
            {favorites.includes(menu.url) ? $t('Remove from favorites') : $t('Add to favorites')}
        </button>
        {#if guide && menu.tvg}
            <button
                onclick={() => {
                    const channel = menu;
                    dialog.close();
                    guide(channel);
                }}
            >
                {$t('Open TV guide')}
            </button>
        {/if}
    {/if}
</dialog>
