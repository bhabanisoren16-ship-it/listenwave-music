// @vitest-environment happy-dom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import type { ExtensionStatus } from '@/extension/useExtension';
import type { HostAccess } from '@/extension/useHostAccess';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const state = vi.hoisted(() => ({
  desktop: false,
  extension: { state: 'missing' } as ExtensionStatus,
  lyrics: 'unavailable' as HostAccess,
  requestLyrics: vi.fn(),
  allowSources: vi.fn(() => Promise.resolve()),
}));

vi.mock('@/desktop/desktop', () => ({ get isDesktop() { return state.desktop; } }));
vi.mock('@/lib/platform', () => ({ isMobileBrowser: () => false }));
vi.mock('@/extension/useExtension', () => ({ useExtension: () => state.extension, recheckExtension: () => undefined }));
vi.mock('@/extension/useHostAccess', () => ({
  useHostAccess: () => ({ access: state.lyrics, request: state.requestLyrics }),
}));
vi.mock('@/extension/useExtensionUpdate', () => ({
  usePublishedExtension: () => null,
  downloadUrl: (path: string) => path,
}));
vi.mock('@/addons/client', async () => {
  const { create } = await import('zustand');
  const useAddons = create(() => ({
    sources: [{ id: 'a1', name: 'Lossless One', url: 'https://one.example/manifest.json', enabled: true }],
    locked: ['a1'],
  }));
  return {
    useAddons,
    syncPublished: () => Promise.resolve(true),
    checkAccess: () => Promise.resolve(),
    allowSources: state.allowSources,
  };
});

const { useAllowGate } = await import('./AllowGate');
const { useAddons } = await import('@/addons/client');

let locked: boolean | null = null;
function Harness() {
  const gate = useAllowGate();
  locked = gate.locked;
  return <>{gate.gate}</>;
}

let root: ReturnType<typeof createRoot> | null = null;
async function render() {
  const host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  await act(async () => root!.render(<Harness />));
}
const rerender = () => act(async () => root!.render(<Harness />));

const present: ExtensionStatus = {
  state: 'present',
  extension: { info: { version: '0.5.0', browser: 'chromium', capabilities: [] } } as never,
};
const button = (label: string) => [...document.querySelectorAll('button')].find((b) => b.textContent?.trim() === label);

beforeEach(() => {
  localStorage.clear();
  state.desktop = false;
  state.extension = { state: 'missing' };
  state.lyrics = 'unavailable';
  useAddons.setState({ locked: ['a1'] });
});
afterEach(() => {
  act(() => root?.unmount());
  root = null;
  document.body.innerHTML = '';
});

it('opens the web player directly without a setup popup when the extension is missing', async () => {
  await render();
  expect(document.querySelector('[role="dialog"]')).toBeNull();
  expect(locked).toBe(false);
});

it('stays unlocked while checking the extension for a first-time visitor', async () => {
  state.extension = { state: 'checking', seenBefore: false };
  await render();
  expect(document.querySelector('[role="dialog"]')).toBeNull();
  expect(locked).toBe(false);
});

it('stays out of the way while an extension seen here before wakes, with a quiet note after a moment', async () => {
  vi.useFakeTimers();
  try {
    state.extension = { state: 'checking', seenBefore: true };
    await render();
    expect(document.querySelector('[role="dialog"]')).toBeNull();
    expect(locked).toBe(false);
    expect(document.querySelector('[data-extension-hint]')).toBeNull();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(1600);
    });
    expect(document.querySelector('[data-extension-hint="connecting"]')?.textContent).toContain('Connecting to the Waves extension');
    state.extension = present;
    state.lyrics = 'granted';
    await act(async () => useAddons.setState({ locked: [] }));
    await rerender();
    expect(document.querySelector('[data-extension-hint]')).toBeNull();
  } finally {
    vi.useRealTimers();
  }
});

it('says the extension isn’t responding, rather than locking the player, when one seen before stays silent', async () => {
  localStorage.setItem('opentune:allow-gate-done', '1');
  state.extension = { state: 'missing', seenBefore: true };
  await render();
  expect(document.querySelector('[role="dialog"]')).toBeNull();
  expect(locked).toBe(false);
  const note = document.querySelector('[data-extension-hint="silent"]');
  expect(note?.textContent).toContain('isn’t responding');
  expect(button('Try Again')).toBeTruthy();
});

it('still prompts on desktop when an add-on host needs permission', async () => {
  state.desktop = true;
  state.extension = present;
  await render();
  expect(document.querySelector('[role="dialog"]')).toBeTruthy();
  expect(locked).toBe(true);
});
