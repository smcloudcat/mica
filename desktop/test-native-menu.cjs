// Shared only by opt-in, isolated acceptance runners.
function observe(Menu) {
  const original = Menu.prototype.popup;
  let current = null;
  Menu.prototype.popup = function(options) {
    if (this.getMenuItemById('proxy') && this.getMenuItemById('downloads')) {
      const menu = this, callback = options.callback;
      current = menu;
      options = {...options, callback() { if (current === menu) current = null; callback?.(); }};
    }
    return original.call(this, options);
  };
  return {
    get: () => current,
    choose(selector) {
      const match = /^\[data-testid=["'](more-proxy|more-downloads|more-settings|open-page-tools)["']\]$/.exec(selector);
      if (!current || !match) return false;
      const id = {'more-proxy':'proxy','more-downloads':'downloads','more-settings':'settings','open-page-tools':'tools'}[match[1]];
      const menu = current, item = menu.getMenuItemById(id);
      if (!item) throw new Error('Native test menu item missing');
      item.click(); menu.closePopup(); return true;
    },
    restore() { current?.closePopup(); Menu.prototype.popup = original; },
  };
}
module.exports = { observe };
