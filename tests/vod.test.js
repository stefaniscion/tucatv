import { test } from 'node:test';
import assert from 'node:assert/strict';
import { groupSeries, progressEntry } from '../src/vod.js';

test('groups VOD episodes and preserves unrelated entries', () => {
    const movie = { name: 'Movie', kind: 'vod' };
    const [series, other] = groupSeries([
        { name: 'Series S02E03', kind: 'vod' },
        movie,
        { name: 'Series - 1x02', kind: 'vod' },
    ]);
    assert.equal(series.name, 'Series');
    assert.deepEqual(
        series.episodes.map(({ season, episode }) => [season, episode]),
        [
            [1, 2],
            [2, 3],
        ],
    );
    assert.equal(other, movie);
});

test('records eligible positions and completion', () => {
    assert.equal(progressEntry(3, 100), null);
    assert.deepEqual(progressEntry(31.5, 100), { position: 31, watched: false });
    assert.deepEqual(progressEntry(95, 100), { position: 0, watched: true });
    assert.equal(progressEntry(31, Infinity), null);
});
