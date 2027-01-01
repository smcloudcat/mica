import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { createRequire } from 'node:module';
const { createIdentity } = createRequire(import.meta.url)('./scripts/build-identity.cjs');
export default defineConfig(({ command }) => ({
  base: './',
  plugins: [react(), { name: 'mica-build-identity', generateBundle() {
    this.emitFile({ type: 'asset', fileName: 'build-info.json', source: JSON.stringify(createIdentity(), null, 2) });
  } }, ...(command === 'serve' ? [{ name: 'mica-dev-csp', transformIndexHtml(html: string) { return html.replace("script-src 'self'", "script-src 'self' 'unsafe-inline'").replace("ws://127.0.0.1:5173", "ws://127.0.0.1:*"); } }] : [])],
  server: { host: '127.0.0.1', port: 5173, strictPort: true },
  build: { outDir: 'dist', target: 'es2022', sourcemap: false },
}));
