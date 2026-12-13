(() => {
  if (!window.WaveAuth) return;
  const { client, requireAuth, signOut, formatAuthError, isSchemaMissingError } = window.WaveAuth;

  const gateLoading = document.getElementById('gate-loading');
  const protectedView = document.getElementById('protected-view');
  const statusBox = document.getElementById('account-status');
  const navSignoutBtn = document.getElementById('nav-signout-btn');
  const signoutBtn = document.getElementById('signout-btn');
  const greetingEl = document.getElementById('account-greeting');
  const emailEl = document.getElementById('meta-email');
  const uidEl = document.getElementById('meta-uid');
  const apiPill = document.getElementById('api-verify-pill');
  const deviceListEl = document.getElementById('device-list');

  let currentUser = null;
  let currentSession = null;

  function showStatus(text, kind) {
    statusBox.textContent = text;
    statusBox.className = 'status-banner' + (kind ? ' is-' + kind : '');
    statusBox.hidden = false;
  }

  function clearStatus() {
    statusBox.hidden = true;
    statusBox.textContent = '';
  }

  function renderDevices(items) {
    deviceListEl.textContent = '';
    if (!items || !items.length) {
      const empty = document.createElement('li');
      empty.className = 'device-item';
      const note = document.createElement('span');
      note.className = 'muted';
      note.textContent = 'No devices registered yet.';
      empty.appendChild(note);
      deviceListEl.appendChild(empty);
      return;
    }

    items.forEach((item) => {
      const li = document.createElement('li');
      li.className = 'device-item';

      const meta = document.createElement('div');
      meta.className = 'device-meta';

      const title = document.createElement('strong');
      title.textContent = item.device_name;
      meta.appendChild(title);

      const sub = document.createElement('span');
      const parts = [item.platform, `v${item.app_version || '1.2.0'}`];
      if (item.notes) parts.push(item.notes);
      sub.textContent = parts.join(' · ');
      meta.appendChild(sub);

      const delBtn = document.createElement('button');
      delBtn.type = 'button';
      delBtn.className = 'btn btn-sm btn-danger';
      delBtn.textContent = 'Remove';
      delBtn.addEventListener('click', async () => {
        delBtn.disabled = true;
        const { error } = await client.from('app_registrations').delete().eq('id', item.id);
        if (error) {
          showStatus(formatAuthError(error), 'err');
          delBtn.disabled = false;
          return;
        }
        await loadDevices();
        showStatus(`Removed "${item.device_name}".`, 'ok');
      });

      li.appendChild(meta);
      li.appendChild(delBtn);
      deviceListEl.appendChild(li);
    });
  }

  function fillProfileForm(profile, user) {
    const meta = (user && user.user_metadata) || {};
    const fullName = (profile && profile.full_name) || meta.full_name || '';
    const displayName = (profile && profile.display_name) || meta.display_name || '';
    document.getElementById('prof-name').value = fullName;
    document.getElementById('prof-display').value = displayName;
    document.getElementById('prof-platform').value = (profile && profile.preferred_platform) || meta.preferred_platform || 'android';
    document.getElementById('prof-device').value = (profile && profile.device_model) || meta.device_model || '';
    document.getElementById('prof-genres').value = profile && Array.isArray(profile.favorite_genres) ? profile.favorite_genres.join(', ') : '';
    document.getElementById('prof-notes').value = (profile && profile.notes) || meta.notes || '';
    document.getElementById('prof-beta').checked = Boolean(profile ? profile.beta_tester : meta.beta_tester);
    document.getElementById('prof-newsletter').checked = Boolean(profile ? profile.newsletter_opt_in : meta.newsletter_opt_in);
    greetingEl.textContent = displayName || fullName ? `Welcome, ${displayName || fullName}` : 'Wave Account';
  }

  async function loadProfile() {
    const { data, error } = await client
      .from('profiles')
      .select('id,email,full_name,display_name,preferred_platform,device_model,favorite_genres,beta_tester,newsletter_opt_in,notes')
      .eq('id', currentUser.id)
      .maybeSingle();

    if (error) {
      if (isSchemaMissingError(error)) {
        showStatus(formatAuthError(error), 'warn');
      } else {
        showStatus(formatAuthError(error), 'err');
      }
      fillProfileForm(null, currentUser);
      return;
    }

    if (!data) {
      fillProfileForm(null, currentUser);
      return;
    }
    fillProfileForm(data, currentUser);
  }

  async function loadDevices() {
    const { data, error } = await client
      .from('app_registrations')
      .select('id,device_name,platform,app_version,notes,created_at')
      .order('created_at', { ascending: false });

    if (error) {
      if (!isSchemaMissingError(error)) {
        showStatus(formatAuthError(error), 'err');
      }
      renderDevices([]);
      return;
    }
    renderDevices(data || []);
  }

  async function verifyProtectedApi() {
    const { data } = await client.auth.getSession();
    const token = data && data.session ? data.session.access_token : null;
    if (!token) {
      apiPill.textContent = 'Server API: No session token';
      return;
    }
    try {
      const res = await fetch('/api/me', {
        headers: { Authorization: `Bearer ${token}` },
      });
      if (res.ok) {
        apiPill.textContent = 'Server API: Verified (200)';
        apiPill.className = 'pill ok';
      } else {
        apiPill.textContent = `Server API: HTTP ${res.status}`;
        apiPill.className = 'pill';
      }
    } catch {
      apiPill.textContent = 'Server API: Offline';
      apiPill.className = 'pill';
    }
  }

  async function init() {
    const authResult = await requireAuth('../login/');
    if (!authResult || !authResult.user) return;

    currentUser = authResult.user;
    currentSession = authResult.session;

    emailEl.textContent = currentUser.email || '—';
    uidEl.textContent = currentUser.id.slice(0, 8) + '…';

    gateLoading.hidden = true;
    protectedView.hidden = false;
    navSignoutBtn.hidden = false;

    client.auth.onAuthStateChange((event) => {
      if (event === 'SIGNED_OUT') {
        window.location.replace('../login/');
      }
    });

    await Promise.all([loadProfile(), loadDevices(), verifyProtectedApi()]);
  }

  navSignoutBtn.addEventListener('click', () => signOut('../login/'));
  signoutBtn.addEventListener('click', () => signOut('../login/'));
  document.getElementById('verify-api-btn').addEventListener('click', verifyProtectedApi);

  document.getElementById('profile-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    if (!currentUser) return;
    const btn = document.getElementById('prof-save-btn');
    btn.disabled = true;
    btn.textContent = 'Saving…';

    const genres = document.getElementById('prof-genres').value
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean)
      .slice(0, 12);

    const payload = {
      id: currentUser.id,
      email: currentUser.email || '',
      full_name: document.getElementById('prof-name').value.trim(),
      display_name: document.getElementById('prof-display').value.trim(),
      preferred_platform: document.getElementById('prof-platform').value,
      device_model: document.getElementById('prof-device').value.trim(),
      favorite_genres: genres,
      beta_tester: document.getElementById('prof-beta').checked,
      newsletter_opt_in: document.getElementById('prof-newsletter').checked,
      notes: document.getElementById('prof-notes').value.trim(),
    };

    try {
      const { error } = await client.from('profiles').upsert(payload, { onConflict: 'id' });
      if (error) {
        showStatus(formatAuthError(error), isSchemaMissingError(error) ? 'warn' : 'err');
        return;
      }
      greetingEl.textContent = payload.display_name || payload.full_name
        ? `Welcome, ${payload.display_name || payload.full_name}`
        : 'Wave Account';
      showStatus('Profile and registration info saved to Supabase.', 'ok');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Save profile';
    }
  });

  document.getElementById('device-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    if (!currentUser) return;
    const btn = document.getElementById('dev-add-btn');
    btn.disabled = true;
    btn.textContent = 'Registering…';

    const row = {
      user_id: currentUser.id,
      device_name: document.getElementById('dev-name').value.trim(),
      platform: document.getElementById('dev-platform').value,
      app_version: document.getElementById('dev-version').value.trim() || '1.2.0',
      registered_from: 'web',
      notes: document.getElementById('dev-notes').value.trim(),
    };

    try {
      const { error } = await client.from('app_registrations').insert(row);
      if (error) {
        showStatus(formatAuthError(error), isSchemaMissingError(error) ? 'warn' : 'err');
        return;
      }
      document.getElementById('device-form').reset();
      document.getElementById('dev-version').value = '1.2.0';
      await loadDevices();
      showStatus(`Registered device "${row.device_name}".`, 'ok');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Register device';
    }
  });

  document.getElementById('password-form').addEventListener('submit', async (event) => {
    event.preventDefault();
    clearStatus();
    const btn = document.getElementById('pwd-save-btn');
    const password = document.getElementById('new-password').value;
    btn.disabled = true;
    btn.textContent = 'Updating…';
    try {
      const { error } = await client.auth.updateUser({ password });
      if (error) {
        showStatus(formatAuthError(error), 'err');
        return;
      }
      document.getElementById('password-form').reset();
      showStatus('Password updated successfully.', 'ok');
    } finally {
      btn.disabled = false;
      btn.textContent = 'Update password';
    }
  });

  init();
})();
