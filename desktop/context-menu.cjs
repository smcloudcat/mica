const { userScriptUrl } = require("../shared/userscripts.cjs");
const { selectionQuery } = require("../shared/selection.cjs");

const MAX_COPY = 8192;

function safeUrl(value) {
  if (typeof value !== "string" || value.length > 8192) return "";
  return userScriptUrl(value)?.href || "";
}
function label(value, max = 30) {
  const text = String(value || "").replace(/[\x00-\x1f\x7f]/g, " ").trim();
  return text.length > max ? text.slice(0, max) + "…" : text;
}
function cleanTemplate(items) {
  const result = [];
  for (const item of items) {
    if (!item) continue;
    if (item.type === "separator" && (!result.length || result.at(-1).type === "separator")) continue;
    result.push(item);
  }
  while (result.length && result.at(-1).type === "separator") result.pop();
  return result;
}

// Builds a bounded, data-only menu description. All callbacks live in main.cjs;
// no arbitrary page JavaScript or privileged file/network API is exposed.
function contextMenuTemplate(params = {}, ctx = {}) {
  const selected = selectionQuery(params.selectionText || "");
  const link = safeUrl(params.linkURL);
  const media = ["image", "video", "audio"].includes(params.mediaType) ? safeUrl(params.srcURL) : "";
  const page = safeUrl(params.pageURL);
  const mainFrame = !params.frame || !params.frame.parent;
  const items = [];

  if (params.isEditable) {
    items.push({ label: "剪切", role: "cut", enabled: !!params.editFlags?.canCut });
    items.push({ label: "复制", role: "copy", enabled: !!params.editFlags?.canCopy });
    items.push({ label: "粘贴", role: "paste", enabled: !!params.editFlags?.canPaste });
    items.push({ label: "删除", role: "delete", enabled: !!params.editFlags?.canDelete });
    items.push({ type: "separator" });
    items.push({ label: "全选", role: "selectAll" });
  } else if (selected) {
    items.push({ label: "复制", role: "copy" });
  }

  if (selected && !params.isEditable) {
    items.push({ label: `搜索“${label(selected, 24)}”`, click: () => ctx.searchSelection?.(selected) });
    if (!ctx.isPrivate && ctx.pageToolsAvailable && mainFrame)
      items.push({ label: "翻译选中文本", click: () => ctx.translateSelection?.() });
  }

  if (link) {
    items.push({ type: "separator" });
    items.push({ label: "在新标签页打开链接", click: () => ctx.openLink?.(link, false) });
    if (ctx.privateAvailable && !ctx.isPrivate)
      items.push({ label: "在无痕窗口打开链接", click: () => ctx.openLink?.(link, true) });
    items.push({ label: "复制链接地址", click: () => ctx.copy?.(link) });
    if (!ctx.isPrivate)
      items.push({ label: "收藏此链接", click: () => ctx.bookmarkLink?.(link, params.linkText) });
  }

  if (media) {
    const kind = params.mediaType === "image" ? "图片" : params.mediaType === "video" ? "视频" : "音频";
    items.push({ type: "separator" });
    items.push({ label: `在新标签页打开${kind}`, click: () => ctx.openLink?.(media, false) });
    items.push({ label: `复制${kind}地址`, click: () => ctx.copy?.(media) });
    if (params.mediaType === "image" && !ctx.isPrivate)
      items.push({ label: "下载图片", click: () => ctx.download?.(media) });
  }

  if (mainFrame) {
    items.push({ type: "separator" });
    if (ctx.canGoBack) items.push({ label: "后退", click: () => ctx.back?.() });
    if (ctx.canGoForward) items.push({ label: "前进", click: () => ctx.forward?.() });
    items.push({ label: "重新加载", click: () => ctx.reload?.() });
    if (!ctx.isPrivate) {
      items.push({ label: "保存网页长截图", click: () => ctx.savePage?.("png") });
      items.push({ label: "保存网页 PDF", click: () => ctx.savePage?.("pdf") });
      items.push({ label: "收藏此页", click: () => ctx.bookmarkLink?.(page, ctx.title) });
    }
    if (page) items.push({ label: "复制页面地址", click: () => ctx.copy?.(page) });
    if (!ctx.isPrivate && ctx.pageToolsAvailable) {
      items.push({ type: "separator" });
      items.push({ label: "翻译此页", click: () => ctx.translatePage?.() });
      items.push({ label: "查看网页源代码", accelerator: "CmdOrCtrl+U", click: () => ctx.viewSource() });
      items.push({ label: ctx.developerMode ? "检查元素" : "开启开发者模式并检查…",
        accelerator: "F12", click: () => ctx.devTools(params.x, params.y) });
    }
  }
  return cleanTemplate(items);
}

module.exports = { contextMenuTemplate, safeUrl, MAX_COPY };
