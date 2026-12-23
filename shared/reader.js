// Evaluated only on request in the active document. Return plain strings, never
// markup, URL attributes, form values, frames, or live DOM objects.
(() => {
  'use strict';
  const body = document.body;
  if (!body || !/^https?:$/.test(location.protocol)) return null;
  const omit = 'script,style,noscript,template,form,input,textarea,select,button,nav,footer,aside,iframe,object,svg,canvas,video,audio,[hidden],[inert],[aria-hidden="true"],[role="navigation"],[role="dialog"],[role="banner"],[role="complementary"],[contenteditable]:not([contenteditable="false"])';
  function visible(el) {
    if (el.closest(omit)) return false;
    const style = getComputedStyle(el);
    return style.display !== 'none' && style.visibility === 'visible' && style.opacity !== '0';
  }
  function clean(text, limit) {
    return text.slice(0, limit).replace(/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g, ' ')
      .replace(/\s+/g, ' ').trim().replace(/[\ud800-\udbff]$/, '');
  }
  // Prefer semantic article containers to side rails, page chrome and comments.
  let root = body;
  let best = 0;
  const candidates = document.querySelectorAll('article,main,[role="main"],[itemprop="articleBody"],.article-content,.post-content,.entry-content');
  for (let i = 0; i < Math.min(candidates.length, 48); i++) {
    const el = candidates[i];
    if (!visible(el)) continue;
    const score = Math.min(100000, el.innerText.length) * (el.matches('main,[role="main"]') ? 0.65 : 1);
    if (score > best && score >= 60) { root = el; best = score; }
  }
  const heading = root.querySelector('h1') || document.querySelector('h1');
  const title = clean(heading && visible(heading) ? heading.innerText : document.title, 240);
  const paragraphs = [];
  let remaining = 100000, truncated = false, visited = 0, line = '';
  function flush() {
    const value = clean(line, remaining);
    line = '';
    if (!value || (paragraphs.length === 0 && value === title)) return;
    paragraphs.push(value);
    remaining -= value.length;
  }
  function walk(node, depth) {
    if (truncated) return;
    if (++visited > 30000 || remaining <= 0 || paragraphs.length >= 800) { truncated = true; return; }
    if (node.nodeType === 3) {
      const room = remaining - line.length;
      line += node.data.slice(0, room);
      if (node.length > room) truncated = true;
      return;
    }
    if (node.nodeType !== 1 || depth > 80 || node.matches(omit)) return;
    if (node === heading) return;
    const style = getComputedStyle(node);
    if (style.display === 'none' || style.visibility !== 'visible' || style.opacity === '0') return;
    const block = node.tagName === 'BR' || !style.display.startsWith('inline') && style.display !== 'contents';
    if (block) flush();
    for (let child = node.firstChild; child && !truncated; child = child.nextSibling) walk(child, depth + 1);
    if (block) flush();
  }
  walk(root, 0);
  flush();
  if (100000 - remaining < 60) return null;
  return { title, paragraphs, truncated };
})()
