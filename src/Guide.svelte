<script>
    import { onMount, tick, untrack } from 'svelte';
    import { t, locale } from './i18n.js';
    import Logo from './Logo.svelte';
    import LoadMore from './LoadMore.svelte';
    import { focusControl } from './tv-navigation.js';
    import { epgState, enabledSources, lookupSchedule } from './epg/service.js';
    import { GUIDE_SLOT, GUIDE_WINDOW, guideWindowStart, programmePosition, schedulesByChannel } from './guide.js';

    let {
        tv = false,
        channels,
        customPrograms,
        playlists,
        active,
        onactive,
        play,
        clock,
        requestedChannel = '',
    } = $props();
    let anchor = $state(guideWindowStart(Date.now())),
        limit = $state(18),
        narrow = $state(false),
        compact = $derived(tv || narrow),
        selectedChannel = $state(''),
        selected = $state(null),
        schedules = $state.raw(new Map()),
        loading = $state(false),
        failure = $state(''),
        host,
        request = 0,
        appliedRequest = $state(''),
        focusedRequest = '',
        agendaFocus = false;
    let channelIndex = $derived(new Map(channels.map((channel, index) => [channel.tvg, index])));
    let baseChannels = $derived(channels.slice(0, limit)),
        visibleChannels = $derived(
            selectedChannel && !baseChannels.some((channel) => channel.tvg === selectedChannel)
                ? [channels.find((channel) => channel.tvg === selectedChannel), ...baseChannels].filter(Boolean)
                : baseChannels,
        ),
        queryChannels = $derived(
            compact ? [channels[channelIndex.get(selectedChannel)]].filter(Boolean) : visibleChannels,
        ),
        slots = $derived(
            Array.from({ length: GUIDE_WINDOW / GUIDE_SLOT + 1 }, (_, index) => anchor + index * GUIDE_SLOT),
        ),
        selectedSchedule = $derived(schedules.get(selectedChannel) || []),
        currentPosition = $derived(((clock - anchor) / GUIDE_WINDOW) * 100);

    $effect(() => {
        const ids = channels.map((channel) => channel.tvg);
        if (requestedChannel && ids.includes(requestedChannel) && appliedRequest !== requestedChannel) {
            selectedChannel = requestedChannel;
            appliedRequest = requestedChannel;
        } else if (!ids.includes(untrack(() => selectedChannel))) selectedChannel = ids[0] || '';
        limit = 18;
        selected = null;
    });

    $effect(() => {
        const now = clock;
        if (!tv && (now < anchor || now >= anchor + GUIDE_WINDOW)) anchor = guideWindowStart(now);
    });

    $effect(() => {
        const ids = queryChannels.map((channel) => channel.tvg).filter(Boolean),
            revision = $epgState.revision,
            from = anchor,
            to = from + GUIDE_WINDOW,
            local = customPrograms;
        revision;
        const current = ++request;
        failure = '';
        if (!ids.length) {
            schedules = new Map();
            loading = false;
            return;
        }
        loading = true;
        const previous = untrack(() => schedules);
        schedules = schedulesByChannel(ids, local, [], from, to);
        for (const id of ids) {
            if (!schedules.get(id)?.length && previous.has(id))
                schedules.set(
                    id,
                    previous.get(id).filter((p) => p.start < to && p.end > from),
                );
        }
        lookupSchedule(
            ids,
            enabledSources().map((source) => source.id),
            from,
            to,
        )
            .then((remote) => {
                if (current === request) schedules = schedulesByChannel(ids, local, remote, from, to);
            })
            .catch(() => {
                if (current === request) {
                    schedules = schedulesByChannel(ids, local, [], from, to);
                    failure = 'Unable to read the saved TV guide.';
                }
            })
            .finally(() => {
                if (current === request) {
                    loading = false;
                    if (
                        requestedChannel &&
                        appliedRequest === requestedChannel &&
                        focusedRequest !== requestedChannel
                    ) {
                        focusedRequest = requestedChannel;
                        focusRequestedChannel();
                    } else if (agendaFocus) {
                        agendaFocus = false;
                        tick().then(() =>
                            focusControl(
                                host?.querySelector('.guide-agenda button') ||
                                    host?.querySelector('.guide-channel-picker'),
                            ),
                        );
                    }
                }
            });
    });

    onMount(() => {
        const media = matchMedia('(max-width: 700px)'),
            update = () => (narrow = media.matches);
        update();
        media.addEventListener('change', update);
        return () => media.removeEventListener('change', update);
    });

    function selectChannel(step, moveIntoSchedule = false) {
        const index = channelIndex.get(selectedChannel) ?? 0;
        const target = channels[Math.max(0, Math.min(channels.length - 1, index + step))];
        if (!target || target.tvg === selectedChannel) return;
        agendaFocus = moveIntoSchedule;
        selectedChannel = target.tvg;
        selected = null;
    }

    function agendaKeys(event) {
        if (!tv) return;
        const channelStep = { ArrowUp: -1, ArrowDown: 1 }[event.key];
        const timeStep = { ArrowLeft: -1, ArrowRight: 1 }[event.key];
        if (!channelStep && !timeStep) return;
        event.preventDefault();
        if (channelStep) {
            selectChannel(channelStep, true);
            return;
        }
        const buttons = [...event.currentTarget.querySelectorAll('button')];
        const target = buttons[buttons.indexOf(event.target) + timeStep];
        if (target) focusControl(target);
        else if (timeStep < 0) focusControl(host?.querySelector('.guide-channel-picker'));
    }

    function time(value) {
        return new Date(value).toLocaleTimeString($locale, { hour: '2-digit', minute: '2-digit' });
    }

    function day(value) {
        return new Date(value).toLocaleDateString($locale, { weekday: 'short', day: 'numeric', month: 'short' });
    }

    function style(programme) {
        const position = programmePosition(programme, anchor);
        return `left: ${position.left}%; width: ${Math.max(position.width, 3)}%`;
    }

    function choose(channel, programme) {
        selected = { channel, programme };
    }

    function focusRequestedChannel() {
        tick().then(() =>
            requestAnimationFrame(() => {
                const compactSelect = host?.querySelector('.guide-compact select');
                if (compactSelect?.getClientRects().length) {
                    focusControl(compactSelect);
                    return;
                }
                const row = host?.querySelector('.guide-row.requested');
                focusControl(row?.querySelector('.guide-programme') || row?.querySelector('.guide-channel-button'));
            }),
        );
    }

    async function more(focus = false) {
        const first = visibleChannels.length;
        limit += 18;
        await tick();
        if (focus) focusControl(host?.querySelectorAll('.guide-channel-button')[first]);
    }
</script>

<section class="guide" class:guide-tv={tv} bind:this={host} aria-label={$t('TV Guide')}>
    <div class="heading guide-heading">
        <div>
            <p class="eyebrow">{$t('FULL PROGRAMME SCHEDULE')}</p>
            <h1>{$t('TV Guide')}<span>.</span></h1>
            <p>{$t('Browse what is on now and what comes next.')}</p>
        </div>
        <select value={active} onchange={(event) => onactive(event.currentTarget.value)} aria-label={$t('Playlist')}>
            {#each playlists as playlist}<option value={playlist.id}>{playlist.name}</option>{/each}
        </select>
    </div>

    <p class="guide-period">{day(anchor)} · {time(anchor)}–{time(anchor + GUIDE_WINDOW)}</p>

    {#if failure}<div class="notice" role="status">{$t(failure)}</div>{/if}
    {#if loading}<p class="guide-loading" role="status">{$t('Loading programme schedule…')}</p>{/if}

    {#if channels.length}
        {#if !compact}<div class="guide-wide">
                <div class="guide-timeline">
                    <div class="guide-time-row">
                        <div class="guide-channel-heading">{$t('Channels')}</div>
                        <div class="guide-scale">
                            {#each slots as slot}<span style={`left: ${((slot - anchor) / GUIDE_WINDOW) * 100}%`}
                                    >{time(slot)}</span
                                >{/each}
                        </div>
                    </div>
                    {#each visibleChannels as channel}
                        {@const items = schedules.get(channel.tvg) || []}
                        <div class="guide-row" class:requested={channel.tvg === requestedChannel}>
                            <button
                                class="guide-channel-button"
                                onclick={() => play(channel)}
                                aria-label={$t('Play ') + channel.name}
                            >
                                <span class="guide-channel-logo"><Logo src={channel.logo} name={channel.name} /></span>
                                <strong>{channel.name}</strong>
                            </button>
                            <div class="guide-track">
                                {#if currentPosition >= 0 && currentPosition <= 100}<i
                                        class="guide-now-line"
                                        style={`left: ${currentPosition}%`}
                                        aria-hidden="true"
                                    ></i>{/if}
                                {#each items as programme}
                                    <button
                                        class:current={programme.start <= clock && programme.end > clock}
                                        class="guide-programme"
                                        style={style(programme)}
                                        onclick={() => choose(channel, programme)}
                                        onfocus={() => choose(channel, programme)}
                                        aria-label={`${programme.title}, ${time(programme.start)}–${time(programme.end)}`}
                                    >
                                        <strong>{programme.title || $t('Untitled programme')}</strong>
                                        <small>{time(programme.start)}–{time(programme.end)}</small>
                                    </button>
                                {/each}
                                {#if !items.length && !loading}<span class="guide-empty-row"
                                        >{$t('No programme information')}</span
                                    >{/if}
                            </div>
                        </div>
                    {/each}
                </div>
                {#if limit < channels.length}{#key limit}<LoadMore
                            remaining={channels.length - limit}
                            onmore={more}
                            label={$t('Load more channels')}
                        />{/key}{/if}
            </div>{:else}
            <div class="guide-compact">
                <label
                    >{$t('Channel')}<select
                        class="guide-channel-picker"
                        bind:value={selectedChannel}
                        onchange={() => (selected = null)}
                        aria-label={$t('Channel')}
                    >
                        {#each channels as channel}<option value={channel.tvg}>{channel.name}</option>{/each}
                    </select></label
                >
                {#if tv}<div class="guide-tv-controls">
                        <button
                            onclick={() => selectChannel(-1)}
                            disabled={(channelIndex.get(selectedChannel) ?? 0) === 0}>↑ {$t('Previous channel')}</button
                        >
                        <button
                            onclick={() => selectChannel(1)}
                            disabled={channelIndex.get(selectedChannel) === channels.length - 1}
                            >↓ {$t('Next channel')}</button
                        >
                        <button onclick={() => (anchor -= GUIDE_WINDOW)}>← {$t('Earlier')}</button>
                        <button onclick={() => (anchor = guideWindowStart(clock))}>{$t('Now')}</button>
                        <button onclick={() => (anchor += GUIDE_WINDOW)}>{$t('Later')} →</button>
                    </div>{/if}
                <!-- svelte-ignore a11y_no_static_element_interactions -->
                <div class="guide-agenda" onkeydown={agendaKeys}>
                    {#each selectedSchedule as programme}
                        {@const channel = channels[channelIndex.get(selectedChannel)]}
                        <button
                            class:current={programme.start <= clock && programme.end > clock}
                            onclick={() => choose(channel, programme)}
                            onfocus={() => choose(channel, programme)}
                        >
                            <time>{time(programme.start)}–{time(programme.end)}</time>
                            <span
                                ><strong>{programme.title || $t('Untitled programme')}</strong
                                >{#if programme.description}<small>{programme.description}</small>{/if}</span
                            >
                        </button>
                    {:else}
                        {#if !loading}<p class="empty compact">
                                {$t('No programme information in this time window.')}
                            </p>{/if}
                    {/each}
                </div>
            </div>{/if}

        {#if selected}<div class="guide-details" role="region" aria-label={$t('Programme details')}>
                <div>
                    <p>{selected.channel.name} · {time(selected.programme.start)}–{time(selected.programme.end)}</p>
                    <h2>{selected.programme.title || $t('Untitled programme')}</h2>
                    {#if selected.programme.description}<p>{selected.programme.description}</p>{/if}
                </div>
                <button class="primary" onclick={() => play(selected.channel)}>{$t('Watch channel')}</button>
            </div>{/if}
    {:else}
        <div class="empty">
            <h2>{$t('No channels with guide identifiers')}</h2>
            <p>{$t('The playlist needs tvg-id values to match channels with EPG programmes.')}</p>
        </div>
    {/if}
</section>
