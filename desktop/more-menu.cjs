function menuItems(value) {
  if (!Array.isArray(value) || !value.length || value.length > 24) throw new Error('菜单项目无效');
  const ids = new Set();
  return value.map(row => {
    if (!row || typeof row.id !== 'string' || !/^[a-z-]{1,32}$/.test(row.id) || ids.has(row.id) ||
        typeof row.label !== 'string' || !row.label.trim() || row.label.length > 80 || /[\u0000-\u001f\u007f]/.test(row.label)) throw new Error('菜单项目无效');
    ids.add(row.id);
    return { id: row.id, label: row.label.replace(/&/g, '&&') };
  });
}
let pending = false;
function popup(Menu, window, payload, current) {
  if (pending) return Promise.resolve(null);
  const items = menuItems(payload.items);
  if (!current()) throw new Error('页面已变化，请重新打开菜单');
  pending = true;
  return new Promise((resolve, reject) => {
    let selected = null;
    try {
      const menu = Menu.buildFromTemplate(items.map(row => ({ id: row.id, label: row.label, click() { if (current()) selected = row.id; } })));
      menu.popup({ window, x: Math.max(0, Math.min(20000, Math.round(Number(payload.x) || 0))),
        y: Math.max(0, Math.min(20000, Math.round(Number(payload.y) || 0))), callback() { pending = false; resolve(current() ? selected : null); } });
    } catch { pending = false; reject(new Error('无法打开菜单')); }
  });
}
module.exports = { menuItems, popup };
