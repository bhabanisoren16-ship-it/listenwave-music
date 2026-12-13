import { createClient } from '@supabase/supabase-js';

const DEFAULT_SUPABASE_URL = 'https://jfcszjyhlykswgpgrwsv.supabase.co';
const DEFAULT_SUPABASE_KEY = 'sb_publishable_-1vZlcrLdKNOoSREbORZ1w_It0Qn_P0';
const ALLOWED_PLATFORMS = new Set(['android', 'android_tv', 'windows', 'macos', 'linux', 'other']);
const MAX_JSON_BODY_BYTES = 16_384;
const ALLOWED_ORIGINS = new Set(['https://add-free-music.vercel.app']);

function sendJson(res, statusCode, body) {
  res.statusCode = statusCode;
  res.setHeader('Content-Type', 'application/json; charset=utf-8');
  res.setHeader('Cache-Control', 'no-store');
  res.setHeader('Pragma', 'no-cache');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('X-Frame-Options', 'DENY');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.end(JSON.stringify(body));
}

function isTrustedOrigin(req) {
  const origin = req.headers?.origin || req.headers?.Origin;
  if (!origin) return true;
  if (typeof origin !== 'string') return false;
  if (ALLOWED_ORIGINS.has(origin)) return true;
  try {
    const parsed = new URL(origin);
    if (parsed.protocol === 'http:' && (parsed.hostname === 'localhost' || parsed.hostname === '127.0.0.1')) {
      return true;
    }
    const host = req.headers?.host;
    return Boolean(host && parsed.protocol === 'https:' && parsed.host === host);
  } catch {
    return false;
  }
}

function extractBearerToken(req) {
  const raw = req.headers?.authorization || req.headers?.Authorization || '';
  if (typeof raw !== 'string') return null;
  const match = raw.match(/^Bearer\s+(.+)$/i);
  if (!match) return null;
  const token = match[1].trim();
  return token.length > 0 ? token : null;
}

function sanitizeProfileInput(input) {
  if (!input || typeof input !== 'object' || Array.isArray(input)) {
    return { error: 'Request body must be a JSON object.' };
  }
  const platform = input.preferred_platform ?? 'android';
  if (!ALLOWED_PLATFORMS.has(platform)) {
    return { error: 'Invalid preferred_platform value.' };
  }
  const genres = Array.isArray(input.favorite_genres)
    ? input.favorite_genres.map((item) => String(item).trim()).filter(Boolean).slice(0, 12)
    : [];

  return {
    data: {
      full_name: String(input.full_name ?? '').trim().slice(0, 120),
      display_name: String(input.display_name ?? '').trim().slice(0, 80),
      preferred_platform: platform,
      device_model: String(input.device_model ?? '').trim().slice(0, 120),
      favorite_genres: genres,
      beta_tester: Boolean(input.beta_tester),
      newsletter_opt_in: Boolean(input.newsletter_opt_in),
      notes: String(input.notes ?? '').trim().slice(0, 500),
    },
  };
}

function defaultCreateScopedClient(token) {
  const url = process.env.SUPABASE_URL || DEFAULT_SUPABASE_URL;
  const key = process.env.SUPABASE_PUBLISHABLE_KEY || DEFAULT_SUPABASE_KEY;
  return createClient(url, key, {
    auth: { persistSession: false, autoRefreshToken: false },
    global: token ? { headers: { Authorization: `Bearer ${token}` } } : undefined,
  });
}

export function createMeHandler(deps = {}) {
  const createScopedClient = deps.createScopedClient || defaultCreateScopedClient;

  return async function handler(req, res) {
    if (req.method !== 'GET' && req.method !== 'PUT') {
      res.setHeader('Allow', 'GET, PUT');
      return sendJson(res, 405, { error: 'Method not allowed' });
    }

    if (req.method === 'PUT' && !isTrustedOrigin(req)) {
      return sendJson(res, 403, { error: 'Cross-origin mutation rejected' });
    }

    const token = extractBearerToken(req);
    if (!token) {
      return sendJson(res, 401, { error: 'Missing Bearer access token' });
    }

    const supabase = createScopedClient(token);
    const { data: authData, error: authError } = await supabase.auth.getUser(token);
    if (authError || !authData?.user) {
      return sendJson(res, 401, { error: 'Invalid or expired Supabase session' });
    }

    const user = authData.user;

    if (req.method === 'GET') {
      const [profileRes, regRes] = await Promise.all([
        supabase
          .from('profiles')
          .select('id,email,full_name,display_name,preferred_platform,device_model,favorite_genres,beta_tester,newsletter_opt_in,notes,registered_at,updated_at')
          .eq('id', user.id)
          .maybeSingle(),
        supabase
          .from('app_registrations')
          .select('id,device_name,platform,app_version,registered_from,notes,created_at')
          .order('created_at', { ascending: false }),
      ]);

      return sendJson(res, 200, {
        authenticated: true,
        user: { id: user.id, email: user.email || null },
        profile: profileRes.data || null,
        registrations: regRes.data || [],
        schemaMissing: Boolean(
          profileRes.error &&
            (profileRes.error.code === '42P01' || profileRes.error.code === 'PGRST205'),
        ),
      });
    }

    let body = req.body;
    if (typeof body === 'string') {
      if (Buffer.byteLength(body, 'utf8') > MAX_JSON_BODY_BYTES) {
        return sendJson(res, 413, { error: 'Request payload too large' });
      }
      try {
        body = JSON.parse(body);
      } catch {
        return sendJson(res, 400, { error: 'Malformed JSON body' });
      }
    } else if (body && Buffer.byteLength(JSON.stringify(body), 'utf8') > MAX_JSON_BODY_BYTES) {
      return sendJson(res, 413, { error: 'Request payload too large' });
    }

    const parsed = sanitizeProfileInput(body);
    if (parsed.error) {
      return sendJson(res, 400, { error: parsed.error });
    }

    const { data, error } = await supabase
      .from('profiles')
      .upsert({
        id: user.id,
        email: user.email || '',
        ...parsed.data,
      }, { onConflict: 'id' })
      .select('id,email,full_name,display_name,preferred_platform,device_model,favorite_genres,beta_tester,newsletter_opt_in,notes,updated_at')
      .single();

    if (error) {
      const schemaMissing = error.code === '42P01' || error.code === 'PGRST205';
      return sendJson(
        res,
        schemaMissing ? 503 : 400,
        { error: schemaMissing ? 'Database migration pending' : 'Unable to save profile' },
      );
    }

    return sendJson(res, 200, { authenticated: true, profile: data });
  };
}

export default createMeHandler();
