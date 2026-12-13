(() => {
  const SUPABASE_URL = 'https://jfcszjyhlykswgpgrwsv.supabase.co';
  const SUPABASE_PUBLISHABLE_KEY = 'sb_publishable_-1vZlcrLdKNOoSREbORZ1w_It0Qn_P0';

  if (!window.supabase || typeof window.supabase.createClient !== 'function') {
    console.error('Supabase client library failed to load.');
    return;
  }

  const client = window.supabase.createClient(SUPABASE_URL, SUPABASE_PUBLISHABLE_KEY, {
    auth: {
      flowType: 'pkce',
      detectSessionInUrl: true,
      persistSession: true,
      autoRefreshToken: true,
    },
  });

  function isValidRedirectPath(target) {
    if (typeof target !== 'string' || !target) return false;
    if (!target.startsWith('/') || target.startsWith('//')) return false;
    return !/[\r\n\\]/.test(target);
  }

  function resolvePostAuthDestination(fallbackPath) {
    const params = new URLSearchParams(window.location.search);
    const next = params.get('next');
    return isValidRedirectPath(next) ? next : fallbackPath;
  }

  async function finalizeAuthCallbackIfPresent() {
    const params = new URLSearchParams(window.location.search);
    const code = params.get('code');
    if (code) {
      const { error } = await client.auth.exchangeCodeForSession(code);
      params.delete('code');
      const cleanQuery = params.toString();
      const nextUrl = window.location.pathname + (cleanQuery ? '?' + cleanQuery : '') + window.location.hash;
      window.history.replaceState({}, '', nextUrl);
      if (error) return { error };
    }
    return { error: null };
  }

  async function getVerifiedSession() {
    const callbackResult = await finalizeAuthCallbackIfPresent();
    if (callbackResult.error) {
      return { user: null, session: null, error: callbackResult.error };
    }
    const { data: userData, error: userError } = await client.auth.getUser();
    if (userError || !userData || !userData.user) {
      return { user: null, session: null, error: userError || null };
    }
    const { data: sessionData } = await client.auth.getSession();
    return {
      user: userData.user,
      session: sessionData ? sessionData.session : null,
      error: null,
    };
  }

  async function requireAuth(loginPath) {
    const result = await getVerifiedSession();
    if (!result.user) {
      const currentTarget = window.location.pathname + window.location.search;
      const sep = loginPath.includes('?') ? '&' : '?';
      window.location.replace(`${loginPath}${sep}next=${encodeURIComponent(currentTarget)}`);
      return null;
    }
    return result;
  }

  async function redirectIfAuthenticated(defaultDest) {
    const result = await getVerifiedSession();
    if (result.user) {
      window.location.replace(resolvePostAuthDestination(defaultDest));
      return true;
    }
    return false;
  }

  async function signOut(redirectPath) {
    await client.auth.signOut();
    window.location.replace(redirectPath);
  }

  async function syncNavLinks(loginHref, accountHref) {
    const links = document.querySelectorAll('[data-auth-nav]');
    if (!links.length) return;
    try {
      const { data } = await client.auth.getUser();
      const signedIn = Boolean(data && data.user);
      links.forEach((el) => {
        el.textContent = signedIn ? 'Account' : 'Sign in';
        el.setAttribute('href', signedIn ? accountHref : loginHref);
      });
    } catch {
      // Leave default Sign in href intact if offline or uninitialized.
    }
  }

  function isSchemaMissingError(err) {
    if (!err) return false;
    const msg = String(err.message || '');
    return err.code === '42P01' || err.code === 'PGRST205' || /does not exist|schema cache/i.test(msg);
  }

  function formatAuthError(err) {
    if (!err) return 'Something went wrong. Please try again.';
    if (isSchemaMissingError(err)) {
      return 'Your Supabase tables are not created yet. Run supabase/migrations/0001_wave_auth_registration.sql in the Supabase SQL Editor.';
    }
    return err.message || 'Authentication request failed.';
  }

  window.WaveAuth = {
    url: SUPABASE_URL,
    client,
    isValidRedirectPath,
    resolvePostAuthDestination,
    getVerifiedSession,
    requireAuth,
    redirectIfAuthenticated,
    signOut,
    syncNavLinks,
    isSchemaMissingError,
    formatAuthError,
  };
})();
