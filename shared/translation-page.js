(function (command) {
  'use strict';
  const key = '__micaTranslationV1';
  const excluded = 'script,style,noscript,template,pre,code,kbd,samp,svg,math,canvas,iframe,object,embed,input,textarea,select,option,form,[contenteditable]:not([contenteditable="false"]),[role="textbox"],[role="combobox"],[translate="no"],[data-mica-translation],[hidden],[inert],[aria-hidden="true"]';
  const limit = 160, characterLimit = 40000, segmentLimit = 1200;
  if (!command || typeof command.id !== 'string' || !/^[a-zA-Z0-9-]{1,80}$/.test(command.id)) return null;
  const previous = globalThis[key];
  if (command.operation === 'restore') {
    if (!previous || previous.id !== command.id) return false;
    previous.rows.forEach(row => {
      if (row.span) row.span.remove();
      if (row.node.isConnected && row.translated !== undefined && row.node.nodeValue === row.translated)
        row.node.nodeValue = row.original;
    });
    delete globalThis[key];
    return true;
  }
  if (command.operation === 'apply') {
    if (!previous || previous.id !== command.id || !Array.isArray(command.entries) || command.entries.length > limit) return 0;
    let applied = 0;
    for (const entry of command.entries) {
      if (!Number.isInteger(entry.index) || typeof entry.text !== 'string' || !entry.text.trim() || entry.text.length > 6000) continue;
      const row = previous.rows[entry.index];
      if (!row || row.span || row.translated !== undefined || !row.node.isConnected || row.node.nodeValue !== row.original ||
          !row.node.parentElement || row.node.parentElement.closest(excluded)) continue;
      if (previous.mode === 'translated') {
        row.translated = entry.text;
        row.node.nodeValue = entry.text;
      } else {
        const span = document.createElement('span');
        span.setAttribute('data-mica-translation', '');
        span.setAttribute('translate', 'no');
        span.setAttribute('lang', previous.target);
        span.setAttribute('dir', 'auto');
        span.style.cssText = 'display:block;white-space:pre-wrap;overflow-wrap:anywhere;margin-block:0.3em 0.6em;line-height:1.65;';
        span.textContent = entry.text;
        row.node.after(span);
        row.span = span;
      }
      applied++;
    }
    return applied;
  }
  if (command.operation !== 'collect' || previous || !document.body || document.body.matches(excluded) || !['bilingual', 'translated'].includes(command.mode)) return null;
  let range;
  if (command.scope === 'selection') {
    const selection = globalThis.getSelection();
    if (!selection || selection.isCollapsed || selection.rangeCount !== 1) return { texts: [], truncated: false };
    range = selection.getRangeAt(0);
  }
  const rows = [], texts = [];
  const exhausted = {};
  let inspected = 0;
  const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT, {
    acceptNode(node) {
      if (++inspected > 30000) throw exhausted;
      if (node.nodeType === Node.ELEMENT_NODE) {
        if (node.matches(excluded)) return NodeFilter.FILTER_REJECT;
        const style = getComputedStyle(node);
        if (style.display === 'none' || style.visibility === 'hidden' || style.visibility === 'collapse' || style.opacity === '0' || style.contentVisibility === 'hidden')
          return NodeFilter.FILTER_REJECT;
        return NodeFilter.FILTER_SKIP;
      }
      return NodeFilter.FILTER_ACCEPT;
    }
  });
  let node, characters = 0, truncated = false;
  try { while ((node = walker.nextNode())) {
    if (!node.parentElement || !node.nodeValue.trim() || !/\p{L}/u.test(node.nodeValue)) continue;
    const rects = node.parentElement.getClientRects();
    if (!rects.length || !Array.from(rects).some(rect => rect.width > 0 && rect.height > 0)) continue;
    let text = node.nodeValue;
    if (range) {
      if (!range.intersectsNode(node)) continue;
      const start = range.startContainer === node ? range.startOffset : 0;
      const end = range.endContainer === node ? range.endOffset : text.length;
      text = text.slice(start, end);
      if (!text.trim()) continue;
    }
    if (text.length > segmentLimit) { truncated = true; continue; }
    if (texts.length >= limit || characters + text.length > characterLimit || (range && characters + text.length + texts.length > segmentLimit)) {
      truncated = true; break;
    }
    characters += text.length;
    texts.push(text);
    rows.push({ node, original: node.nodeValue });
  } } catch (error) { if (error !== exhausted) throw error; truncated = true; }
  if (range) return { texts: texts.length ? [texts.join('\n')] : [], truncated };
  globalThis[key] = { id: command.id, rows, mode: command.mode, target: command.target };
  return { texts, truncated };
})
