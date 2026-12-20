import { describe, expect, it } from 'vitest';
import { formatAudioLabel, pickBestAudioTrack, type AudioTrackCandidate } from './audioRank';

describe('audio track ranking', () => {
  it('prefers clean Opus 251 over standard 128 kbps AAC and DRC tracks', () => {
    const tracks: AudioTrackCandidate[] = [
      { audioCodec: 'mp4a.40.2', audioBandwidth: 128_000, bandwidth: 128_000, originalAudioId: '140' },
      { audioCodec: 'opus', audioBandwidth: 135_000, bandwidth: 135_000, originalAudioId: '251-drc' },
      { audioCodec: 'opus', audioBandwidth: 134_000, bandwidth: 134_000, originalAudioId: '251' },
    ];
    const picked = pickBestAudioTrack(tracks, ['opus', 'mp4a']);
    expect(picked?.originalAudioId).toBe('251');
    expect(formatAudioLabel(picked)).toBe('251 opus 134kbps');
  });

  it('prefers 256 kbps Premium AAC (itag 141) over 135 kbps Opus (itag 251)', () => {
    const tracks: AudioTrackCandidate[] = [
      { audioCodec: 'opus', audioBandwidth: 135_000, bandwidth: 135_000, originalAudioId: '251' },
      { audioCodec: 'mp4a.40.2', audioBandwidth: 256_000, bandwidth: 256_000, originalAudioId: '141' },
    ];
    const picked = pickBestAudioTrack(tracks, ['opus', 'mp4a']);
    expect(picked?.originalAudioId).toBe('141');
    expect(formatAudioLabel(picked)).toBe('141 mp4a 256kbps');
  });

  it('avoids dubbed tracks when original audio exists', () => {
    const tracks: AudioTrackCandidate[] = [
      { audioCodec: 'opus', audioBandwidth: 160_000, bandwidth: 160_000, originalAudioId: '251-dub', audioRoles: ['dub'] },
      { audioCodec: 'opus', audioBandwidth: 134_000, bandwidth: 134_000, originalAudioId: '251', audioRoles: ['main'] },
    ];
    const picked = pickBestAudioTrack(tracks, ['opus', 'mp4a']);
    expect(picked?.originalAudioId).toBe('251');
  });
});
