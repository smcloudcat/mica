import type { CredentialMeta } from './types';
type Indexed = { item: CredentialMeta; text: string; origin: string; index: number };
const cache = new WeakMap<CredentialMeta[], { entries: Indexed[]; origin: string; ordered: Indexed[] }>();
const fold = (text: string) => text.normalize('NFKC').toLowerCase();
function originOf(raw: string) {
  try { const url = new URL(raw); return ['http:', 'https:'].includes(url.protocol) ? url.origin : ''; } catch { return ''; }
}
export function filterCredentials(items: CredentialMeta[], query: string, origin: string) {
  let hit = cache.get(items);
  if (!hit) {
    const entries = items.map((item, index) => ({ item, index, origin: originOf(item.url),
      text: fold(`${item.label} ${item.host} ${item.username} ${item.url} ${item.note}`) }));
    hit = { entries, origin: '', ordered: [] }; cache.set(items, hit);
  }
  if (hit.origin !== origin || !hit.ordered.length && hit.entries.length) {
    hit.origin = origin;
    hit.ordered = [...hit.entries].sort((a, b) => Number(!!origin && b.origin === origin) - Number(!!origin && a.origin === origin) ||
      b.item.updated - a.item.updated || a.index - b.index);
  }
  const words = fold(query).trim().split(/\s+/).filter(Boolean);
  return hit.ordered.filter(row => words.every(word => row.text.includes(word))).map(row => row.item);
}
