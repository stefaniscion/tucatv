<script>
    import { t, locale } from './i18n.js';
    import Logo from './Logo.svelte';
    import { onDestroy, tick } from 'svelte';
    let { items, play, favorite, favorites, now, guide = null } = $props();
    import LoadMore from './LoadMore.svelte';
    import { focusControl } from './tv-navigation.js';
    let limit = $state(24),
        host;
    let shown = $derived(items.slice(0, limit));
    $effect(() => {
        items;
        limit = 24;
    });
    async function more(focus = false) {
        const first = shown.length;
        limit += 24;
        await tick();
        if (focus) focusControl(host?.querySelectorAll('.tv-tile')[first]);
    }
    let menu = $state(null),
        dialog,
        origin,
        hold,
        startX,
        startY,
        suppressClick = false,
        enterTile;
    onDestroy(() => clearTimeout(hold));
    async function openMenu(item, tile) {
        clearTimeout(hold);
        menu = item;
        origin = tile;
        await tick();
        if (!dialog.open) dialog.showModal();
    }
    function context(event, item) {
        event.preventDefault();
        openMenu(item, event.currentTarget);
    }
    function down(event, item) {
        if (event.pointerType === 'mouse') return;
        suppressClick = false;
        startX = event.clientX;
        startY = event.clientY;
        const tile = event.currentTarget;
        hold = setTimeout(() => {
            suppressClick = true;
            openMenu(item, tile);
        }, 500);
    }
    function cancelHold() {
        clearTimeout(hold);
    }
    function keydown(event, item) {
        if (event.key === 'ContextMenu' || event.key === 'Menu' || (event.shiftKey && event.key === 'F10')) {
            event.preventDefault();
            openMenu(item, event.currentTarget);
        } else if (event.key === 'Enter' && !event.repeat) {
            event.preventDefault();
            suppressClick = false;
            const tile = event.currentTarget;
            enterTile = tile;
            hold = setTimeout(() => {
                suppressClick = true;
                openMenu(item, tile);
            }, 500);
        } else if (event.key === 'Enter') event.preventDefault();
    }
    function keyup(event, item) {
        if (event.key !== 'Enter' || enterTile !== event.currentTarget) return;
        enterTile = null;
        event.preventDefault();
        cancelHold();
        if (!suppressClick) play(item);
    }
    function restore() {
        menu = null;
        focusControl(origin);
        suppressClick = false;
    }
</script>

<section class="tv-catalog" bind:this={host} aria-label={$t('Remote control catalogue')}>
    <p class="catalog-count" role="status">
        {shown.length}
        {$t('of')}
        {items.length.toLocaleString($locale)}
        {$t('items')}
    </p>
    <div class="tv-grid">
        {#each shown as c, i}
            <article class="tv-card">
                <button
                    class="tv-tile"
                    data-tv-tile={i}
                    onclick={() => {
                        if (!suppressClick) play(c);
                        suppressClick = false;
                    }}
                    oncontextmenu={(event) => context(event, c)}
                    onpointerdown={(event) => down(event, c)}
                    onpointerup={cancelHold}
                    onpointercancel={cancelHold}
                    onpointerleave={cancelHold}
                    onpointermove={(event) => {
                        if (Math.hypot(event.clientX - startX, event.clientY - startY) > 10) cancelHold();
                    }}
                    onkeydown={(event) => keydown(event, c)}
                    onkeyup={(event) => keyup(event, c)}
                    onblur={cancelHold}
                    aria-haspopup="dialog"
                    aria-keyshortcuts="Shift+F10 ContextMenu"
                    aria-label={$t('Play ') + c.name}
                >
                    <span class="tv-logo"><Logo src={c.logo} name={c.name} /></span><span class="tv-title"
                        ><strong>{c.name}</strong><small>{now(c)?.title || c.group}</small></span
                    >
                </button>
            </article>
        {/each}
    </div>
    {#if shown.length < items.length}{#key shown.length}<LoadMore
                remaining={items.length - shown.length}
                onmore={more}
            />{/key}{/if}
    {#if !items.length}<p class="empty">{$t('No items found. Change the category or search.')}</p>{/if}
    <p class="tv-help">{$t('Arrows: move selection · OK: open · Hold OK for more actions')}</p>
</section>

<dialog class="channel-menu" bind:this={dialog} onclose={restore}>
    {#if menu}
        <h2>{menu.name}</h2>
        <button
            aria-pressed={favorites.includes(menu.url)}
            onclick={() => {
                favorite(menu);
                dialog.close();
            }}
        >
            {favorites.includes(menu.url) ? $t('Remove from favorites: ') : $t('Add to favorites: ')}{menu.name}
        </button>
        {#if guide && menu.tvg}
            <button
                onclick={() => {
                    const channel = menu;
                    dialog.close();
                    guide(channel);
                }}
            >
                {$t('Open TV guide for ') + menu.name}
            </button>
        {/if}
        <button onclick={() => dialog.close()}>{$t('Close')}</button>
    {/if}
</dialog>
