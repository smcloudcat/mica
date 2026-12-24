export const CHROME_BOOKMARKS_BYTES: number;
export const CHROME_BOOKMARKS_MAX: number;
export function parseChromeBookmarks(raw: string, now?: number): {
  records: Array<{ url: string; title: string; folder?: string; time: number }>;
  invalid: number;
  now: number;
};
