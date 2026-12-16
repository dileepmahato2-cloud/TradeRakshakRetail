// The engine as one file for the server: npm run build:server writes it into the backend's resources.
import { defineConfig } from 'vite';

export default defineConfig({
  ssr: { noExternal: true },
  build: {
    ssr: 'src/server/engine.ts',
    outDir: '../../backend/src/main/resources/strategy-builder',
    emptyOutDir: true,
    target: 'node20',
    minify: false,
    rollupOptions: { output: { entryFileNames: 'engine.mjs' } },
  },
});
