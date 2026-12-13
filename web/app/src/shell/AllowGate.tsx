import { Check } from 'lucide-react';
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { allowSources, checkAccess, syncPublished, useAddons } from '@/addons/client';
import { currentBrowser, downloadsFor } from '@/extension/downloads';
import { recheckExtension, useExtension } from '@/extension/useExtension';
import { usePublishedExtension } from '@/extension/useExtensionUpdate';
import { isDesktop } from '@/desktop/desktop';
import { isMobileBrowser } from '@/lib/platform';

const mobile = isMobileBrowser();
/** How long a returning visitor waits for the extension before a quiet "Connecting…" shows. */
const CONNECTING_HINT_MS = 1500;

type StepState = 'done' | 'checking' | 'todo';

/**
 * Whether the add-on sources' hosts are all allowed: their manifests are read
 * (through the extension where the page can't) once it is there, and again
 * whenever the tab comes back from the extension's permission page.
 */
function useAddonAccess(present: boolean) {
  const sources = useAddons((s) => s.sources);
  const locked = useAddons((s) => s.locked);
  const [checked, setChecked] = useState(false);
  useEffect(() => {
    if (!present) return;
    let live = true;
    const check = () =>
      void syncPublished()
        .then(() => checkAccess())
        .finally(() => live && setChecked(true));
    check();
    const onVisible = () => document.visibilityState === 'visible' && check();
    window.addEventListener('focus', check);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      live = false;
      window.removeEventListener('focus', check);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, [present]);
  const waiting = sources.filter((s) => s.enabled && !s.ownerOff && locked.includes(s.id));
  return { checked, waiting };
}

/**
 * On desktop, asks once to allow any audio add-ons whose hosts aren't granted yet.
 * Non-blocking extension status hints still show if a previously connected extension
 * is waking or unresponsive.
 */
export function useAllowGate(): { locked: boolean; gate: ReactNode } {
  const extension = useExtension();
  const present = extension.state === 'present';
  const refused = extension.state === 'missing' ? (extension.refused ?? null) : null;
  const quiet = !mobile && extension.state !== 'present' && !!extension.seenBefore && !refused;
  const addons = useAddonAccess(present);
  const [asked, setAsked] = useState(false);
  const [message, setHint] = useState('');

  const addonsStep: StepState = !present ? 'checking' : !addons.checked ? 'checking' : addons.waiting.length ? 'todo' : 'done';
  const allDone = addonsStep === 'done';
  const needed = isDesktop && addonsStep === 'todo';

  const [open, setOpen] = useState(false);
  useEffect(() => {
    if (needed) setOpen(true);
  }, [needed]);

  const hint = useConnectingHint(quiet && extension.state === 'checking');

  const allowAddons = useCallback(() => {
    setAsked(true);
    void allowSources(addons.waiting)
      .then(() => checkAccess().then(() => setHint('')))
      .catch((e: unknown) => setHint(e instanceof Error ? e.message : 'The extension couldn’t open its permission page.'));
  }, [addons.waiting]);

  if (!isDesktop || !(needed || open)) {
    if (quiet && extension.state === 'missing') return { locked: false, gate: <NotResponding /> };
    return { locked: false, gate: hint ? <ConnectingHint /> : null };
  }

  return {
    locked: !allDone,
    gate: (
      <DesktopAddonDialog
        addonsStep={addonsStep}
        addonCount={addons.waiting.length}
        asked={asked}
        hint={message}
        allDone={allDone}
        onAllowAddons={allowAddons}
        onFinish={() => setOpen(false)}
      />
    ),
  };
}

const allowButton =
  'flex-none rounded-pill bg-key-bg px-3.5 py-1.5 type-callout-emphasized text-white hover:brightness-110 disabled:opacity-50';

function DesktopAddonDialog(props: {
  addonsStep: StepState;
  addonCount: number;
  asked: boolean;
  hint: string;
  allDone: boolean;
  onAllowAddons: () => void;
  onFinish: () => void;
}) {
  const { addonsStep, addonCount, asked, hint, allDone } = props;
  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center overflow-y-auto bg-scrim p-4 [backdrop-filter:blur(6px)]">
      <div
        className="flex w-[min(540px,100%)] animate-zoom flex-col rounded-[18px] bg-page px-6 pt-6 pb-5 shadow-glass"
        role="dialog"
        aria-modal="true"
        aria-labelledby="allow-gate-title"
        data-allow-gate=""
      >
        <h2 id="allow-gate-title" className="type-title-2-emphasized">
          {allDone ? 'You’re all set' : 'Allow audio add-ons'}
        </h2>
        <p className="mt-1.5 type-body text-secondary text-pretty">
          {allDone
            ? 'Waves can reach your audio add-ons.'
            : 'Your lossless sources are on hosts Waves hasn’t been allowed to reach yet. Allow them here or later in Settings.'}
        </p>

        <ol className="mt-3 divide-y-[0.5px] divide-divider" aria-live="polite">
          <li className="flex items-start gap-3 py-3" data-step-state={addonsStep}>
            <span
              className={`mt-px grid size-6 flex-none place-items-center rounded-full type-callout-emphasized ${
                addonsStep === 'done' ? 'bg-green text-white' : 'bg-key-bg text-white'
              }`}
              aria-hidden="true"
            >
              {addonsStep === 'done' ? <Check size={14} strokeWidth={3} /> : 1}
            </span>
            <span className="flex min-w-0 flex-1 flex-col gap-0.5">
              <span className="type-body-emphasized text-primary">Allow audio add-ons</span>
              <span className="type-callout text-secondary text-pretty">
                {addonsStep === 'todo'
                  ? `${addonCount === 1 ? 'One lossless source needs' : `${addonCount} lossless sources need`} Waves to reach ${addonCount === 1 ? 'its host' : 'their hosts'}.`
                  : 'Lossless sources whose hosts web pages can’t reach directly.'}
              </span>
            </span>
            <span className="flex-none self-center type-callout text-secondary">
              {addonsStep === 'done' && 'Allowed'}
              {addonsStep === 'checking' && 'Checking…'}
              {addonsStep === 'todo' && (
                <button type="button" className={allowButton} onClick={props.onAllowAddons}>
                  {asked ? 'Ask Again' : addonCount > 1 ? 'Allow All' : 'Allow'}
                </button>
              )}
            </span>
          </li>
        </ol>

        {hint && !allDone && (
          <p className="mt-3 type-callout text-secondary" role="status">
            {hint}
          </p>
        )}

        {allDone && (
          <button
            type="button"
            className="mt-4 self-end rounded-pill bg-key-bg px-5 py-2 type-body-emphasized text-white hover:brightness-110"
            onClick={props.onFinish}
            autoFocus
          >
            Start Listening
          </button>
        )}
      </div>
    </div>,
    document.body,
  );
}

/** True once [waiting] has lasted CONNECTING_HINT_MS. */
function useConnectingHint(waiting: boolean): boolean {
  const [late, setLate] = useState(false);
  useEffect(() => {
    if (!waiting) return setLate(false);
    const timer = setTimeout(() => setLate(true), CONNECTING_HINT_MS);
    return () => clearTimeout(timer);
  }, [waiting]);
  return waiting && late;
}

const noteClass =
  'fixed bottom-[calc(var(--player-pill-height,64px)+var(--player-bottom-offset,16px)+12px)] left-1/2 z-(--z-modal) flex max-w-[min(520px,calc(100vw-32px))] -translate-x-1/2 animate-fade items-center gap-3 rounded-[14px] bg-thick-material px-4 py-2.5 type-callout text-secondary shadow-glass [backdrop-filter:saturate(2.2)_blur(32px)]';

/** A returning visitor's extension is taking a moment: said quietly, nothing is blocked. */
function ConnectingHint() {
  return createPortal(
    <div className={noteClass} role="status" data-extension-hint="connecting">
      Connecting to the Waves extension…
    </div>,
    document.body,
  );
}

/** It answered here before and now doesn't: say what to do, without the first-run popup. */
function NotResponding() {
  const downloads = downloadsFor(usePublishedExtension());
  const here = downloads.find((d) => d.browser === currentBrowser)!;
  const [hidden, setHidden] = useState(false);
  if (hidden) return null;
  return createPortal(
    <div className={noteClass} role="alert" data-extension-hint="silent">
      <span className="min-w-0 flex-1 text-pretty">
        <span className="type-callout-emphasized text-primary">The Waves extension isn’t responding.</span> Reload it on your
        browser’s extensions page, then reload this page. If you removed it,{' '}
        <a className="text-key transition-opacity hover:opacity-75" href={here.href} download>
          download it again
        </a>
        .
      </span>
      <button type="button" className={allowButton} onClick={recheckExtension}>
        Try Again
      </button>
      <button type="button" className="flex-none type-callout text-secondary hover:text-primary" onClick={() => setHidden(true)} aria-label="Dismiss">
        ✕
      </button>
    </div>,
    document.body,
  );
}
