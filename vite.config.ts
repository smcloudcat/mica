import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
export default defineConfig(({ command }) => ({
  base: './',
  plugins: [react(), ...(command === 'serve' ? [{ name: 'mica-dev-csp', transformIndexHtml(html: string) { return html.replace("script-src 'self'", "script-src 'self' 'unsafe-inline'").replace("ws://127.0.0.1:5173", "ws://127.0.0.1:*"); } }] : [])],
  server: { host: '127.0.0.1', port: 5173, strictPort: true },
  build: { outDir: 'dist', target: 'es2022', sourcemap: false },
}));
