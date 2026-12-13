(() => {
  if (!window.WaveAuth) return;
  const { client, redirectIfAuthenticated, resolvePostAuthDestination, formatAuthError } = window.WaveAuth;

  const tabs = Array.from(document.querySelectorAll('.seg-tab'));
  const panels = {
    signin: document.getElementById('panel-signin'),
    signup: document.getElementById('panel-signup'),
    reset: document.getElementById('panel-reset'),
  };
  const statusBox = document.getElementById('auth-status');
  const resendBtn = document.getElementById('resend-confirm-btn');
  let pendingVerificationEmail = '';

  function showStatus(text, kind) {
    statusBox.textContent = text;
    statusBox.className = 'status-banner' + (kind ? ' is-' + kind : '');
    statusBox.hidden = false;
  }

  function clearStatus() {
    statusBox.hidden = true;
    statusBox.textContent = '';
  }

  function setMode(mode) {
    clearStatus();
    tabs.forEach((t) => t.setAttribute('aria-selected', String(t.dataset.mode === mode)));
    Object.entries(panels).forEach(([key, panel]) => {
      if (panel) panel.hidden = key !== mode;
    });
  }

  tabs.forEach((tab) => {
    tab.addEventListener('click', () => setMode(tab.dataset.mode || 'signin'));
  });

  if (window.location.hash === '#register' || new URLSearchParams(window.location.search).get('mode') === 'signup') {
    setMode('signup');
  }

  redirectIfAuthenticated('../account/');

  async function saveInitialProfile(user, registration) {
    if (!user) return null;
    const { error } = await client.from('profiles').upsert({
      id: user.id,
      email: user.email || registration.email,
      full_name: registration.full_name,
      display_name: registration.display_name || registration.full_name,
      preferred_platform: registration.preferred_platform,
      device_model: registration.device_model,
      beta_tester: registration.beta_tester,
      newsletter_opt_in: registration.newsletter_opt_in,
      notes: registration.notes,
    }, { onConflict: 'id' });
    return error || null;
  }

  panels.signin.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    resendBtn.hidden = true;
    const btn = document.getElementById('signin-submit');
    const email = document.getElementById('signin-email').value.trim();
    const password = document.getElementById('signin-password').value;

    btn.disabled = true;
    btn.textContent = 'Signing in…';
    try {
      const { data, error } = await client.auth.signInWithPassword({ email, password });
      if (error) {
        if (/email not confirmed/i.test(error.message || '')) {
          pendingVerificationEmail = email;
          resendBtn.hidden = false;
        }
        showStatus(formatAuthError(error), 'err');
        return;
      }
      if (data && data.user) {
        window.location.replace(resolvePostAuthDestination('../account/'));
      }
    } finally {
      btn.disabled = false;
      btn.textContent = 'Sign in';
    }
  });

  resendBtn.addEventListener('click', async () => {
    if (!pendingVerificationEmail) return;
    resendBtn.disabled = true;
    const { error } = await client.auth.resend({
      type: 'signup',
      email: pendingVerificationEmail,
      options: { emailRedirectTo: `${window.location.origin}/account/` },
    });
    resendBtn.disabled = false;
    if (error) {
      showStatus(formatAuthError(error), 'err');
    } else {
      showStatus(`Confirmation email sent again to ${pendingVerificationEmail}.`, 'ok');
    }
  });

  panels.signup.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    const btn = document.getElementById('signup-submit');

    const registration = {
      email: document.getElementById('signup-email').value.trim(),
      full_name: document.getElementById('signup-name').value.trim(),
      display_name: document.getElementById('signup-display').value.trim(),
      preferred_platform: document.getElementById('signup-platform').value,
      device_model: document.getElementById('signup-device').value.trim(),
      notes: document.getElementById('signup-notes').value.trim(),
      beta_tester: document.getElementById('signup-beta').checked,
      newsletter_opt_in: document.getElementById('signup-newsletter').checked,
    };
    const password = document.getElementById('signup-password').value;

    btn.disabled = true;
    btn.textContent = 'Creating account…';
    try {
      const { data, error } = await client.auth.signUp({
        email: registration.email,
        password,
        options: {
          emailRedirectTo: `${window.location.origin}/account/`,
          data: {
            full_name: registration.full_name,
            display_name: registration.display_name || registration.full_name,
            preferred_platform: registration.preferred_platform,
            device_model: registration.device_model,
            beta_tester: registration.beta_tester,
            newsletter_opt_in: registration.newsletter_opt_in,
            notes: registration.notes,
          },
        },
      });

      if (error) {
        showStatus(formatAuthError(error), 'err');
        return;
      }

      if (data && data.session && data.user) {
        const profileErr = await saveInitialProfile(data.user, registration);
        if (profileErr) {
          showStatus(`Account created, but saving profile table returned: ${formatAuthError(profileErr)}`, 'warn');
          return;
        }
        window.location.replace(resolvePostAuthDestination('../account/'));
        return;
      }

      pendingVerificationEmail = registration.email;
      showStatus(`Registration submitted for ${registration.email}. Check your inbox to confirm your email, then sign in.`, 'ok');
      panels.signup.reset();
    } finally {
      btn.disabled = false;
      btn.textContent = 'Create Wave account';
    }
  });

  panels.reset.addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    const btn = document.getElementById('reset-submit');
    const email = document.getElementById('reset-email').value.trim();

    btn.disabled = true;
    btn.textContent = 'Sending…';
    try {
      const { error } = await client.auth.resetPasswordForEmail(email, {
        redirectTo: `${window.location.origin}/account/#password`,
      });
      if (error) {
        showStatus(formatAuthError(error), 'err');
        return;
      }
      showStatus(`If an account exists for ${email}, a password reset email is on the way.`, 'ok');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Send password reset link';
    }
  });
})();
