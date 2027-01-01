const { httpUrl } = require('../shared/core.cjs');

// Command-line input is a URL request, never a renderer command or a file path.
function commandLineUrls(args) {
  if (!Array.isArray(args)) return [];
  const urls = [];
  for (const value of args.slice(1, 129)) {
    if (urls.length >= 16) break;
    if (typeof value !== 'string' || value.length > 8192 || !/^https?:\/\//i.test(value) ||
        /[\s\\\u0000-\u001f\u007f-\u009f]/.test(value)) continue;
    try {
      const url = httpUrl(value);
      const host = new URL(url).hostname.toLowerCase().replace(/\.+$/, '');
      if (host === 'appassets.androidplatform.net' || host.endsWith('.appassets.androidplatform.net')) continue;
      urls.push(url);
    } catch { }
  }
  return urls;
}

module.exports = { commandLineUrls };
