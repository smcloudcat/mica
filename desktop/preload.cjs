const { contextBridge, ipcRenderer } = require('electron');
const actions = new Set(['snapshot','viewport','newTab','setTabPinned','moveTab','reopenTab','findInPage','stopFind','setSiteZoom','copyLink','videoControl','savePage','copyScreenshot','searchSelection','sleepTab','downloadBatch','pickWallpaper','readArticle','translatePage','setSiteMedia','clearSiteData','closePrivateTabs','setAdBlock','pausePrivateSite','switchTab','closeTab','closeTabs','copyTabLink','setTabMuted','navigate','back','forward','reload','bookmark','removeBookmark','removeBookmarks','moveBookmarks','editBookmark','pickBookmarkFile','importBookmarks','importChromeBookmarks','exportBookmarks','removeHistory','clearHistory',
  'removeSearchQuery','removeSearchQueries','clearSearchQueries',
  'credentialHint','fillCredential','captureCredential','saveCredential','removeCredential','copyCredential','copyDiagnostics','importCredentialCsv','credentialSubmission','translationSettings','showMoreMenu',
  'exportBackup','pickBackupFile','previewBackup','applyBackup','cancelBackup',
  'settings','download','downloadAction','openDownload','openFolder','importProfile','removeProfile','connectProxy','disconnectProxy','cancelProxyConnection','selectNode','checkNetworkPrivacy','checkUpdate','openRelease','window','openExternal','previewUserScript','installUserScript','setUserScriptEnabled','removeUserScript','runUserScriptCommand','openDevTools']);
contextBridge.exposeInMainWorld('mica', {
  invoke(action, payload = {}) {
    if (!actions.has(action)) return Promise.reject(new Error('Unknown action'));
    return ipcRenderer.invoke('mica:invoke', action, payload).then(value => {
      if (value && typeof value === 'object' && Object.hasOwn(value, 'micaError')) {
        const error = value.micaError;
        const code = error?.version === 1 && typeof error.code === 'string' && /^[A-Z_]{1,32}$/.test(error.code)
          ? error.code : 'OPERATION_FAILED';
        // Only this bounded code crosses contextBridge's Error serialization.
        throw new Error('MICA_ACTION_ERROR_V1:' + code);
      }
      return value;
    });
  },
  onEvent(listener) {
    const handler = (_event, data) => listener(data);
    ipcRenderer.on('mica:event', handler);
    return () => ipcRenderer.removeListener('mica:event', handler);
  },
});
