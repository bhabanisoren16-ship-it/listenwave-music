/** Perceptual efficiency multiplier matching Android StreamResolver (`OPUS_EFFICIENCY = 1.5`). */
const OPUS_EFFICIENCY = 1.5;

export interface AudioTrackCandidate {
  audioCodec: string | null;
  audioBandwidth: number | null;
  bandwidth: number;
  originalAudioId: string | null;
  audioSamplingRate?: number | null;
  audioRoles?: string[] | null;
  roles?: string[];
  active?: boolean;
}

/** Perceptual quality score in kbps: Opus ~1.5x AAC bitrate, so 256 kbps AAC beats 130–160 kbps Opus. */
export function audioTrackScore(track: AudioTrackCandidate): number {
  const codec = track.audioCodec ?? '';
  const bps = track.audioBandwidth ?? track.bandwidth ?? 0;
  const kbps = bps / 1000;
  return codec.startsWith('opus') ? kbps * OPUS_EFFICIENCY : kbps;
}

function isDubbedTrack(track: AudioTrackCandidate): boolean {
  const roles = [...(track.audioRoles ?? []), ...(track.roles ?? [])];
  if (roles.some((r) => /dub/i.test(r))) return true;
  // YouTube track ids encode dubbed renditions like "es.4" / ".2" or explicit dubbed markers; leave standard ".4" music tracks untouched unless role marks dub.
  return false;
}

/**
 * Picks the highest perceptual quality track from supported codecs:
 * avoids YouTube DRC (dynamic range compressed) and dubbed renditions when clean
 * originals exist, and ranks by perceptual bitrate (`opus * 1.5` vs `mp4a`).
 */
export function pickBestAudioTrack<T extends AudioTrackCandidate>(
  tracks: readonly T[],
  supportedCodecs: readonly string[],
): T | null {
  const supported = tracks.filter((t) => supportedCodecs.some((c) => t.audioCodec?.startsWith(c)));
  const pool = supported.length ? supported : tracks;
  const nonDrc = pool.filter((t) => !/drc/i.test(t.originalAudioId ?? ''));
  const cleanPool = nonDrc.length ? nonDrc : pool;
  const originals = cleanPool.filter((t) => !isDubbedTrack(t));
  const ranked = [...(originals.length ? originals : cleanPool)].sort((a, b) => {
    const scoreDiff = audioTrackScore(b) - audioTrackScore(a);
    if (Math.abs(scoreDiff) > 0.01) return scoreDiff;
    return (b.audioSamplingRate ?? 0) - (a.audioSamplingRate ?? 0);
  });
  return ranked[0] ?? null;
}

export function formatAudioLabel(track: AudioTrackCandidate | null | undefined): string {
  if (!track) return 'unknown';
  const itag = (track.originalAudioId ?? '').split('-')[0];
  const codec = track.audioCodec ?? 'unknown';
  const kbps = Math.round((track.audioBandwidth ?? track.bandwidth ?? 0) / 1000);
  return itag && kbps > 0 ? `${itag} ${codec.split('.')[0]} ${kbps}kbps` : `${track.originalAudioId ?? ''} ${codec}`.trim();
}
