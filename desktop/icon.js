// Loaded once for a normal document. Keep image decoding in the page's
// sandboxed renderer, not the main process or the trusted browser interface.
(async () => {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 4500);
  try {
    if (!/^https?:$/.test(location.protocol)) return null;
    const links = document.querySelectorAll('link[rel~="icon" i]');
    let candidate = null;
    for (let i=0; i<Math.min(links.length,16); i++) {
      const url = new URL(links[i].href, location.href);
      if (url.origin === location.origin && url.href.startsWith(location.origin + '/')) {
        candidate = url; break;
      }
      if (/^data:image\/(png|x-icon|jpeg|webp);base64,/i.test(url.href) && url.href.length < 65536) {
        candidate = url; break;
      }
    }
    if (!candidate) candidate = new URL('/favicon.ico', location.origin);
    const response = await fetch(candidate.href, {credentials:'omit', redirect:'error', mode:'same-origin',
      referrerPolicy:'no-referrer', cache:'force-cache', signal:controller.signal});
    if (!response.ok || !response.body) return null;
    const stream = response.body.getReader();
    const chunks = [];
    let total = 0;
    for (;;) {
      const {value,done} = await stream.read();
      if (done) break;
      if ((total += value.length) > 262144) { await stream.cancel(); return null; }
      chunks.push(value);
    }
    const image = await createImageBitmap(new Blob(chunks), {resizeWidth:32, resizeHeight:32, resizeQuality:'high'});
    try {
      const canvas = document.createElement('canvas');
      canvas.width = canvas.height = 32;
      canvas.getContext('2d').drawImage(image, 0, 0, 32, 32);
      return canvas.toDataURL('image/png');
    } finally { image.close(); }
  } catch { return null; }
  finally { clearTimeout(timer); controller.abort(); }
})()
