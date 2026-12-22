// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  CEILING,
  CLARITY_BANDS,
  CLARITY_HEADROOM_DB,
  DeckDsp,
  KNEE,
  dbToGain,
  resetSharedContextForTests,
  softLimitSample,
  webNormalizationGain,
} from './dsp';

describe('Studio Web Audio DSP math', () => {
  it('configures the 5-stage mastering Clarity curve cleanly', () => {
    expect(CLARITY_BANDS.map((b) => [b.type, b.frequency, b.gain])).toEqual([
      ['highpass', 26, 0],
      ['peaking', 70, 2.3],
      ['peaking', 275, -2.1],
      ['peaking', 3350, 2.5],
      ['highshelf', 10500, 3.2],
    ]);
    expect(CLARITY_HEADROOM_DB).toBeCloseTo(1.1, 3);
  });

  it('normalizes both loud masters down and quiet masters gently up in Web Audio', () => {
    expect(webNormalizationGain(6, true)).toBeCloseTo(dbToGain(-6), 4);
    expect(webNormalizationGain(-2, true)).toBeCloseTo(dbToGain(2), 4);
    expect(webNormalizationGain(-12, true)).toBeCloseTo(dbToGain(3), 4);
    expect(webNormalizationGain(25, true)).toBeCloseTo(dbToGain(-15), 4);
    expect(webNormalizationGain(null, true)).toBe(1);
    expect(webNormalizationGain(6, false)).toBe(1);
  });

  it('keeps softLimitSample linear below the knee and capped beneath ceiling', () => {
    expect(softLimitSample(0)).toBe(0);
    expect(softLimitSample(0.5)).toBe(0.5);
    expect(softLimitSample(-KNEE)).toBe(-KNEE);
    expect(softLimitSample(0.95)).toBeLessThan(CEILING);
    expect(softLimitSample(-0.95)).toBeGreaterThan(-CEILING);
    expect(softLimitSample(3)).toBeLessThanOrEqual(CEILING);
    expect(softLimitSample(-3)).toBeGreaterThanOrEqual(-CEILING);
  });
});

describe('DeckDsp graph wiring', () => {
  afterEach(() => {
    delete (globalThis as Record<string, unknown>).AudioContext;
    resetSharedContextForTests();
  });

  it('falls back gracefully when Web Audio is unavailable', () => {
    delete (globalThis as Record<string, unknown>).AudioContext;
    const dsp = new DeckDsp();
    expect(dsp.attach({} as HTMLAudioElement)).toBe(false);
    expect(dsp.isAttached()).toBe(false);
  });

  it('wires source -> preamp -> clarity filters -> limiter -> output and toggles clarity/limiter', () => {
    const connections: Array<[unknown, unknown]> = [];
    const makeGain = () => {
      const node = {
        gain: { value: 1, setTargetAtTime: vi.fn((v: number) => { node.gain.value = v; }) },
        connect: vi.fn((dst: unknown) => connections.push([node, dst])),
        disconnect: vi.fn(),
      };
      return node;
    };
    const gains: ReturnType<typeof makeGain>[] = [];
    const filters: Array<{ type: string; frequency: { value: number }; Q: { value: number }; gain: { value: number }; connect: ReturnType<typeof vi.fn>; disconnect: ReturnType<typeof vi.fn> }> = [];
    const shaper = {
      curve: null as Float32Array | null,
      oversample: 'none',
      connect: vi.fn((dst: unknown) => connections.push([shaper, dst])),
      disconnect: vi.fn(),
    };
    const source = { connect: vi.fn((dst: unknown) => connections.push([source, dst])), disconnect: vi.fn() };
    const ctx = {
      state: 'running',
      currentTime: 0,
      destination: { kind: 'destination' },
      resume: vi.fn().mockResolvedValue(undefined),
      createMediaElementSource: vi.fn(() => source),
      createGain: vi.fn(() => {
        const node = makeGain();
        gains.push(node);
        return node;
      }),
      createBiquadFilter: vi.fn(() => {
        const f = { type: 'peaking', frequency: { value: 0 }, Q: { value: 0 }, gain: { value: 0 }, connect: vi.fn(), disconnect: vi.fn() };
        filters.push(f);
        return f;
      }),
      createWaveShaper: vi.fn(() => shaper),
    };
    (globalThis as Record<string, unknown>).AudioContext = function MockAudioContext() {
      return ctx;
    };

    const dsp = new DeckDsp();
    expect(dsp.attach({} as HTMLAudioElement)).toBe(true);
    expect(dsp.isAttached()).toBe(true);
    expect(filters).toHaveLength(CLARITY_BANDS.length);
    expect(shaper.oversample).toBe('2x');
    expect(shaper.curve).not.toBeNull();
    expect(gains[0]!.gain.value).toBeCloseTo(dbToGain(-CLARITY_HEADROOM_DB), 4);

    // Turning Clarity off without positive boost removes headroom cut and bypasses soft limiter.
    dsp.apply({ clarity: false, loudnessDb: 4, normalize: true, outputLevel: 0.75 });
    expect(shaper.curve).toBeNull();
    expect(gains[0]!.gain.value).toBeCloseTo(dbToGain(-4), 4);
    expect(gains[1]!.gain.value).toBeCloseTo(0.75, 4);

    // Quiet track boost engages soft limiter even with Clarity off.
    dsp.apply({ clarity: false, loudnessDb: -3, normalize: true, outputLevel: 1 });
    expect(shaper.curve).not.toBeNull();
    expect(gains[0]!.gain.value).toBeCloseTo(dbToGain(3), 4);
  });

  it('prefers native DynamicsCompressor peak limiter when supported and bypasses it when idle', () => {
    const connections: Array<[unknown, unknown]> = [];
    const makeGain = () => {
      const node = {
        gain: { value: 1, setTargetAtTime: vi.fn((v: number) => { node.gain.value = v; }) },
        connect: vi.fn((dst: unknown) => connections.push([node, dst])),
        disconnect: vi.fn(),
      };
      return node;
    };
    const gains: ReturnType<typeof makeGain>[] = [];
    const filters: Array<{ type: string; frequency: { value: number }; Q: { value: number }; gain: { value: number }; connect: ReturnType<typeof vi.fn>; disconnect: ReturnType<typeof vi.fn> }> = [];
    const compressor = {
      threshold: { value: 0 },
      knee: { value: 0 },
      ratio: { value: 1 },
      attack: { value: 0 },
      release: { value: 0 },
      connect: vi.fn((dst: unknown) => connections.push([compressor, dst])),
      disconnect: vi.fn(),
    };
    const source = { connect: vi.fn((dst: unknown) => connections.push([source, dst])), disconnect: vi.fn() };
    const ctx = {
      state: 'running',
      currentTime: 0,
      destination: { kind: 'destination' },
      resume: vi.fn().mockResolvedValue(undefined),
      createMediaElementSource: vi.fn(() => source),
      createGain: vi.fn(() => {
        const node = makeGain();
        gains.push(node);
        return node;
      }),
      createBiquadFilter: vi.fn(() => {
        const f = { type: 'peaking', frequency: { value: 0 }, Q: { value: 0 }, gain: { value: 0 }, connect: vi.fn(), disconnect: vi.fn() };
        filters.push(f);
        return f;
      }),
      createDynamicsCompressor: vi.fn(() => compressor),
      createWaveShaper: vi.fn(),
    };
    (globalThis as Record<string, unknown>).AudioContext = function MockAudioContext() {
      return ctx;
    };

    const dsp = new DeckDsp();
    expect(dsp.attach({} as HTMLAudioElement)).toBe(true);
    expect(ctx.createDynamicsCompressor).toHaveBeenCalledTimes(1);
    expect(ctx.createWaveShaper).not.toHaveBeenCalled();
    expect(compressor.threshold.value).toBe(-1.5);
    expect(compressor.knee.value).toBe(0.5);
    expect(compressor.ratio.value).toBe(16);
    expect(compressor.attack.value).toBe(0.0005);
    expect(compressor.release.value).toBe(0.05);
    expect(connections.some(([from, to]) => from === compressor && to === gains[1])).toBe(true);

    // Turning Clarity off without positive boost disconnects compressor from signal path.
    connections.length = 0;
    dsp.apply({ clarity: false, loudnessDb: 5, normalize: true, outputLevel: 0.8 });
    expect(connections.some(([from, to]) => from === gains[0] && to === gains[1])).toBe(true);
    expect(connections.some(([from]) => from === compressor)).toBe(false);
  });

  it('resumes AudioContext from suspended and iOS Safari interrupted states', async () => {
    const ctx = {
      state: 'interrupted',
      currentTime: 0,
      destination: { kind: 'destination' },
      resume: vi.fn().mockResolvedValue(undefined),
      createMediaElementSource: vi.fn(() => ({ connect: vi.fn(), disconnect: vi.fn() })),
      createGain: vi.fn(() => ({
        gain: { value: 1, setTargetAtTime: vi.fn() },
        connect: vi.fn(),
        disconnect: vi.fn(),
      })),
      createBiquadFilter: vi.fn(() => ({
        type: 'peaking',
        frequency: { value: 0 },
        Q: { value: 0 },
        gain: { value: 0 },
        connect: vi.fn(),
        disconnect: vi.fn(),
      })),
      createWaveShaper: vi.fn(() => ({ curve: null, oversample: 'none', connect: vi.fn(), disconnect: vi.fn() })),
    };
    (globalThis as Record<string, unknown>).AudioContext = function MockAudioContext() {
      return ctx;
    };

    const dsp = new DeckDsp();
    expect(dsp.attach({} as HTMLAudioElement)).toBe(true);
    await dsp.resume();
    expect(ctx.resume).toHaveBeenCalledTimes(1);

    ctx.state = 'suspended';
    await dsp.resume();
    expect(ctx.resume).toHaveBeenCalledTimes(2);

    ctx.state = 'running';
    await dsp.resume();
    expect(ctx.resume).toHaveBeenCalledTimes(2);

    ctx.state = 'closed';
    await dsp.resume();
    expect(ctx.resume).toHaveBeenCalledTimes(2);
  });
});
