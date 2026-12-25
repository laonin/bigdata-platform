const LOOPBACK_HOSTS = new Set(['localhost', '127.0.0.1', '::1', '[::1]']);

/**
 * Returns true only when the browser is accessing the console from the local host itself.
 * When accessed from a mobile device or remote Tailscale/LAN host, returns false so
 * localhost-only admin links (127.0.0.1:8081 / 8030 / 16010) can be safely disabled.
 */
export function isLocalBrowserHost(): boolean {
  if (typeof window === 'undefined') return true;
  const host = (window.location.hostname || '').toLowerCase();
  return LOOPBACK_HOSTS.has(host);
}

/**
 * Returns true if the target URL points to a loopback address (127.0.0.1 / localhost / ::1).
 */
export function isLoopbackUrl(url: string | null | undefined): boolean {
  if (!url) return false;
  try {
    const parsed = new URL(url);
    return LOOPBACK_HOSTS.has(parsed.hostname.toLowerCase());
  } catch {
    return url.includes('127.0.0.1') || url.includes('localhost');
  }
}

/**
 * Whether an external admin link should be disabled in the current browser context.
 * Also supports testing remote-link blocking via `?remotePreview=1` query flag without altering Tailscale.
 */
export function isRemoteBlockedLocalUrl(url: string | null | undefined): boolean {
  if (!isLoopbackUrl(url)) return false;
  if (typeof window !== 'undefined') {
    const params = new URLSearchParams(window.location.search);
    if (params.get('remotePreview') === '1') {
      return true;
    }
  }
  return !isLocalBrowserHost();
}
