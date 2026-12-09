import { kind } from './catalog.js';

export function groupSeries(items) {
    const seen = new Set(),
        groups = new Map(),
        result = [];
    for (const item of items) {
        const match =
            kind(item) === 'vod' &&
            item.name.match(/^(.+?)\s*[-–· ]*\s*(?:S(\d{1,3})\s*E(\d{1,4})|(\d{1,3})x(\d{1,4}))\b/i);
        if (!match) {
            result.push(item);
            continue;
        }
        const name = match[1].trim(),
            key = name.toLocaleLowerCase();
        if (!groups.has(key)) {
            const series = { ...item, name, episodes: [] };
            groups.set(key, series);
            result.push(series);
        }
        groups
            .get(key)
            .episodes.push({ ...item, season: Number(match[2] || match[4]), episode: Number(match[3] || match[5]) });
    }
    for (const { episodes } of groups.values()) episodes.sort((a, b) => a.season - b.season || a.episode - b.episode);
    return result;
}

export function progressEntry(position, duration, ended = false) {
    if (!Number.isFinite(duration) || duration <= 0) return null;
    if (ended || position >= duration * 0.95) return { position: 0, watched: true };
    return Number.isFinite(position) && position >= 5 ? { position: Math.floor(position), watched: false } : null;
}
