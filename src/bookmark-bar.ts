import type { Bookmark } from './types';
import { label, webAddress } from './library';

export type BookmarkBarEntry = {
  id: string;
  label: string;
  url?: string;
  children?: BookmarkBarEntry[];
};

// Native popup IDs deliberately contain no URL, title or numeric index syntax.
function letters(index: number): string {
  let value = '';
  do { value = String.fromCharCode(97 + index % 26) + value; index = Math.floor(index / 26) - 1; } while (index >= 0);
  return value;
}

export function menuLabel(value: string): string {
  const clean = label(value, 160);
  return clean.length > 76 ? `${label(clean, 73)}...` : clean;
}

export function bookmarkBarEntries(bookmarks: Bookmark[]): BookmarkBarEntry[] {
  const entries: BookmarkBarEntry[] = [], folders = new Map<string, BookmarkBarEntry>();
  for (const [index, bookmark] of bookmarks.slice(0, 2000).entries()) {
    const address = webAddress(bookmark.url);
    if (!address) continue;
    const row: BookmarkBarEntry = { id: `link-${letters(index)}`, label: menuLabel(bookmark.title) || address.hostname, url: address.href };
    const name = bookmark.folder?.trim();
    if (!name) { entries.push(row); continue; }
    let folder = folders.get(name);
    if (!folder) {
      folder = { id: `folder-${letters(index)}`, label: menuLabel(name) || '未命名文件夹', children: [] };
      folders.set(name, folder); entries.push(folder);
    }
    folder.children!.push(row);
  }
  return entries;
}

export function fitBookmarkBar(widths: number[], available: number, gap: number, overflowWidth: number): number {
  if (!widths.length || available <= 0) return 0;
  const total = widths.reduce((sum, width) => sum + width, 0) + gap * Math.max(0, widths.length - 1);
  if (total <= available) return widths.length;
  let used = 0, count = 0;
  for (const width of widths) {
    const next = used + (count ? gap : 0) + width;
    if (next + gap + overflowWidth > available) break;
    used = next; count++;
  }
  return count;
}

export const BOOKMARK_MENU_PAGE_SIZE = 18;
export function bookmarkMenuPage<T>(rows: T[], page: number) {
  const pages = Math.max(1, Math.ceil(rows.length / BOOKMARK_MENU_PAGE_SIZE));
  const current = Math.max(0, Math.min(pages - 1, Math.trunc(page) || 0));
  return { rows: rows.slice(current * BOOKMARK_MENU_PAGE_SIZE, (current + 1) * BOOKMARK_MENU_PAGE_SIZE),
    page: current, previous: current > 0, next: current + 1 < pages };
}
