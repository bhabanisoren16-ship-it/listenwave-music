/** The cookie's value as Spotify sets it: a long URL-safe token. */
const SESSION_VALUE = /^[A-Za-z0-9_\-]{20,1024}$/;

/** Checks that a captured `sp_dc` cookie token matches the expected format. */
export const isSessionValue = (value: string): boolean => SESSION_VALUE.test(value);

/** Accepts `sp_dc` only when Secure and scoped to spotify.com or its subdomains. */
export function isSpotifyCookie(cookie: { name: string; domain?: string; secure?: boolean }): boolean {
  if (!cookie.secure || cookie.name !== 'sp_dc') return false;
  const domain = (cookie.domain ?? '').replace(/^\./, '').toLowerCase();
  return domain === 'spotify.com' || domain.endsWith('.spotify.com');
}

/** Allows only HTTPS navigations to Spotify or federated sign-in providers. */
export function isAllowedSpotifyNavigation(url: string): boolean {
  try {
    const { protocol, hostname } = new URL(url);
    return protocol === 'https:' && /(^|\.)(spotify\.com|google\.com|apple\.com|facebook\.com)$/.test(hostname);
  } catch {
    return false;
  }
}
