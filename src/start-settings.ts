import { label, webAddress } from './library';

export const START_STORAGE = 'mica.start.' + 'v1';
export const MAX_LINKS = 12;
export const MAX_NAME = 40;
export const presets = { mountain: '远山', tide: '潮汐', dusk: '星夜' } as const;
export type Preset = keyof typeof presets;
export type Wallpaper = { kind: Preset } | { kind: 'custom'; image: string };
export type StartLink = { name: string; url: string };
export type StartSettings = { layout: 'standard' | 'compact'; wallpaper: Wallpaper; links: StartLink[] };

export function defaultStartSettings(): StartSettings {
  return {
    layout: 'standard', wallpaper: { kind: 'mountain' },
    links: [
      { name: 'GitHub', url: 'https://github.com/' },
      { name: '哔哩哔哩', url: 'https://www.bilibili.com/' },
      { name: '知乎', url: 'https://www.zhihu.com/' },
      { name: '少数派', url: 'https://sspai.com/' },
    ],
  };
}

// The native picker re-encodes to JPEG. Never accept a path, remote URL, or SVG.
export function isWallpaperImage(value: unknown): value is string {
  const prefix = 'data:image/jpeg;base64,';
  if (typeof value !== 'string' || value.length > 700000 || !value.startsWith(prefix + '/9j/')) return false;
  const data = value.slice(prefix.length);
  if (data.length % 4 || !/^[A-Za-z0-9+/]+={0,2}$/.test(data)) return false;
  return atob(data.slice(-8)).endsWith('\xff\xd9');
}

export function validateLinks(rows: unknown): StartLink[] {
  if (!Array.isArray(rows) || rows.length > MAX_LINKS) throw new Error(`最多添加 ${MAX_LINKS} 个快捷网站。`);
  const seen = new Set<string>();
  return rows.map(row => {
    const name = typeof row?.name === 'string' ? label(row.name, MAX_NAME) : '';
    if (!name || name !== row.name) throw new Error(`请填写不含控制字符、最多 ${MAX_NAME} 个字的网站名称。`);
    const url = webAddress(row.url);
    if (!url) throw new Error('请输入以 https:// 或 http:// 开头、不带账号信息的完整网址。');
    if (seen.has(url.href)) throw new Error('该网址已在快捷网站中。');
    seen.add(url.href);
    return { name, url: url.href };
  });
}

export function moveLink(links: StartLink[], index: number, step: -1 | 1) {
  const target = index + step;
  if (!links[index] || !links[target]) return links;
  const next = links.slice();
  [next[index], next[target]] = [next[target], next[index]];
  return next;
}

function validateSettings(value: unknown): StartSettings {
  const { layout, links, wallpaper } = value as StartSettings;
  if (layout !== 'standard' && layout !== 'compact') throw new Error('无效的首页布局。');
  const { kind } = wallpaper;
  if (kind === 'custom') {
    if (!isWallpaperImage(wallpaper.image)) throw new Error('无效的本地图片。');
    return { layout, links: validateLinks(links), wallpaper: { kind, image: wallpaper.image } };
  }
  if (typeof kind === 'string' && Object.hasOwn(presets, kind)) {
    return { layout, links: validateLinks(links), wallpaper: { kind } };
  }
  throw new Error('无效的首页壁纸。');
}

// Read failures never rewrite storage. Commit the entire validated draft in one
// setItem: on a quota or access error both the previous value and draft survive.
export function readStartSettings(storage?: Pick<Storage, 'getItem'>) {
  try {
    const raw = (storage ?? window.localStorage).getItem(START_STORAGE);
    if (raw && raw.length <= 820000) return validateSettings(JSON.parse(raw));
  } catch { /* Missing DOM storage or malformed data: use a fresh default. */ }
  return defaultStartSettings();
}

export function saveStartSettings(settings: StartSettings, storage?: Pick<Storage, 'setItem'>) {
  const next = validateSettings(settings);
  (storage ?? window.localStorage).setItem(START_STORAGE, JSON.stringify(next));
  return next;
}
