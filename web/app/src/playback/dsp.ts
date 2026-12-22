/**
 * Studio Web Audio DSP chain matching Wave Android's AudioDsp pipeline:
 * 32-bit float internal headroom, 5-stage mastering Clarity EQ curve,
 * linear bidirectional loudness normalization (-15..+3 dB), and a
 * transparent envelope DynamicsCompressor peak limiter (bypassed when no boosts apply).
 */

export const CLARITY_HEADROOM_DB = 1.1;
export const KNEE = 0.92;
export const CEILING = 0.985;
export const MIN_NORMALIZATION_DB = -15;
export const MAX_NORMALIZATION_DB = 3;

export interface ClarityBand {
  readonly type: BiquadFilterType;
  readonly frequency: number;
  readonly Q: number;
  readonly gain: number;
}

export const CLARITY_BANDS: readonly ClarityBand[] = [
  { type: 'highpass', frequency: 26, Q: 0.7071, gain: 0 },
  { type: 'peaking', frequency: 70, Q: 0.82, gain: 2.3 },
  { type: 'peaking', frequency: 275, Q: 0.95, gain: -2.1 },
  { type: 'peaking', frequency: 3350, Q: 0.85, gain: 2.5 },
  { type: 'highshelf', frequency: 10500, Q: 0.7071, gain: 3.2 },
];

export const dbToGain = (db: number): number => 10 ** (db / 20);

/**
 * Full-range linear loudness gain for Web Audio (`-15..+3 dB`, matching Android's
 * VolumeLevel.NORMAL). Plain `<audio>.volume` cannot exceed 1, so only the Web
 * Audio path uses this lift; unattached fallback elements continue calling
 * `normalizationGain`.
 */
export function webNormalizationGain(loudnessDb: number | null, on: boolean): number {
  if (!on || loudnessDb == null || !Number.isFinite(loudnessDb)) return 1;
  const clampedDb = Math.max(MIN_NORMALIZATION_DB, Math.min(MAX_NORMALIZATION_DB, -loudnessDb));
  return dbToGain(clampedDb);
}

/** Transparent below [KNEE], then rounds peaks asymptotically toward [CEILING]. */
export function softLimitSample(x: number): number {
  const a = Math.abs(x);
  if (a <= KNEE) return x;
  return Math.sign(x) * (KNEE + (CEILING - KNEE) * Math.tanh((a - KNEE) / (CEILING - KNEE)));
}

const SOFT_LIMIT_SAMPLES = 4097;
let cachedLimiterCurve: Float32Array<ArrayBuffer> | null = null;

function softLimiterCurve(): Float32Array<ArrayBuffer> {
  if (cachedLimiterCurve) return cachedLimiterCurve;
  const curve = new Float32Array(new ArrayBuffer(SOFT_LIMIT_SAMPLES * 4));
  for (let i = 0; i < SOFT_LIMIT_SAMPLES; i++) {
    const x = (i / (SOFT_LIMIT_SAMPLES - 1)) * 2 - 1;
    curve[i] = softLimitSample(x);
  }
  cachedLimiterCurve = curve;
  return curve;
}

export interface DspState {
  clarity: boolean;
  loudnessDb: number | null;
  normalize: boolean;
  outputLevel: number;
}

type AudioContextCtor = typeof AudioContext;

function audioContextConstructor(): AudioContextCtor | null {
  if (typeof globalThis === 'undefined') return null;
  const g = globalThis as unknown as { AudioContext?: AudioContextCtor; webkitAudioContext?: AudioContextCtor };
  return g.AudioContext ?? g.webkitAudioContext ?? null;
}

let sharedCtx: AudioContext | null = null;
function sharedContext(): AudioContext | null {
  const Ctor = audioContextConstructor();
  if (!Ctor) return null;
  if (!sharedCtx || sharedCtx.state === 'closed') {
    sharedCtx = new Ctor({ latencyHint: 'playback' });
  }
  return sharedCtx;
}

function setSmoothGain(node: GainNode, ctx: AudioContext, value: number): void {
  const clamped = Math.max(0, value);
  if (ctx.state === 'running') {
    const t = ctx.currentTime;
    const param = node.gain as AudioParam & {
      cancelScheduledValues?: (cancelTime: number) => void;
      setValueAtTime?: (v: number, startTime: number) => void;
    };
    param.cancelScheduledValues?.(t);
    param.setValueAtTime?.(node.gain.value, t);
    node.gain.setTargetAtTime(clamped, t, 0.015);
  } else {
    node.gain.value = clamped;
  }
}

/**
 * Per-deck Web Audio processing graph. Attaches lazily when the browser supports
 * Web Audio so unit tests run unchanged in headless DOM environments.
 */
export class DeckDsp {
  private ctx: AudioContext | null = null;
  private source: MediaElementAudioSourceNode | null = null;
  private preamp: GainNode | null = null;
  private filters: BiquadFilterNode[] = [];
  private compressor: DynamicsCompressorNode | null = null;
  private shaper: WaveShaperNode | null = null;
  private output: GainNode | null = null;
  private routingKey: string | null = null;
  private lastState: DspState = { clarity: true, loudnessDb: null, normalize: true, outputLevel: 1 };

  isAttached(): boolean {
    return this.source !== null;
  }

  attach(audio: HTMLAudioElement): boolean {
    if (this.source) return true;
    const ctx = sharedContext();
    if (!ctx) return false;
    try {
      const source = ctx.createMediaElementSource(audio);
      const preamp = ctx.createGain();
      const filters = CLARITY_BANDS.map((band) => {
        const f = ctx.createBiquadFilter();
        f.type = band.type;
        f.frequency.value = band.frequency;
        f.Q.value = band.Q;
        f.gain.value = band.gain;
        return f;
      });
      let compressor: DynamicsCompressorNode | null = null;
      let shaper: WaveShaperNode | null = null;
      if (typeof ctx.createDynamicsCompressor === 'function') {
        compressor = ctx.createDynamicsCompressor();
        compressor.threshold.value = -1.5;
        compressor.knee.value = 0.5;
        compressor.ratio.value = 16;
        compressor.attack.value = 0.0005;
        compressor.release.value = 0.05;
      } else {
        shaper = ctx.createWaveShaper();
        shaper.oversample = '2x';
      }
      const output = ctx.createGain();

      this.ctx = ctx;
      this.source = source;
      this.preamp = preamp;
      this.filters = filters;
      this.compressor = compressor;
      this.shaper = shaper;
      this.output = output;
      this.rewire(this.lastState.clarity, true);
      this.apply(this.lastState);
      return true;
    } catch {
      return false;
    }
  }

  async resume(): Promise<void> {
    if (this.ctx && this.ctx.state !== 'running' && this.ctx.state !== 'closed') {
      await this.ctx.resume().catch(() => {});
    }
  }

  private rewire(clarity: boolean, limit: boolean): void {
    const key = `${clarity ? 1 : 0}:${limit ? 1 : 0}`;
    if (this.routingKey === key || !this.ctx || !this.source || !this.preamp || !this.output) return;
    this.routingKey = key;
    this.source.disconnect();
    this.preamp.disconnect();
    for (const f of this.filters) f.disconnect();
    this.compressor?.disconnect();
    this.shaper?.disconnect();
    this.output.disconnect();

    this.source.connect(this.preamp);
    let tail: AudioNode = this.preamp;
    if (clarity) {
      for (const f of this.filters) {
        tail.connect(f);
        tail = f;
      }
    }
    const limiter: AudioNode | null = limit ? (this.compressor ?? this.shaper) : null;
    if (limiter) {
      tail.connect(limiter);
      tail = limiter;
    }
    tail.connect(this.output);
    this.output.connect(this.ctx.destination);
  }

  apply(state: DspState): void {
    this.lastState = state;
    if (!this.ctx || !this.preamp || !this.output) return;
    const normGain = webNormalizationGain(state.loudnessDb, state.normalize);
    const headroomGain = state.clarity ? dbToGain(-CLARITY_HEADROOM_DB) : 1;
    const canBoost = state.clarity || normGain > 1.001;
    this.rewire(state.clarity, canBoost);
    setSmoothGain(this.preamp, this.ctx, normGain * headroomGain);
    if (this.shaper) {
      const wantedCurve = canBoost ? softLimiterCurve() : null;
      if (this.shaper.curve !== wantedCurve) this.shaper.curve = wantedCurve;
    }
    setSmoothGain(this.output, this.ctx, state.outputLevel);
  }
}

export function resetSharedContextForTests(): void {
  sharedCtx = null;
}
