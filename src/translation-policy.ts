import type { Tab } from './types';

export function translationAllowed(tab?: Tab) {
  if (!tab || tab.isPrivate || tab.error || tab.loading || tab.url.length > 8192) return false;
  try {
    const url = new URL(tab.url), host = url.hostname;
    return url.protocol === 'https:' && !url.username && !url.password && host.includes('.') && !host.includes(':') && !host.endsWith('.') &&
      !/^[\d.]+$/.test(host) && !/(?:^|\.)appassets\.androidplatform\.net$/.test(host) &&
      !/(?:^|\.)(?:localhost|local|internal|home|lan|test|invalid|example|localdomain|onion|arpa|corp|private|intranet|alt)$/.test(host);
  } catch { return false; }
}
