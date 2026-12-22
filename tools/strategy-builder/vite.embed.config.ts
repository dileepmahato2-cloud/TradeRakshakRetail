// Builds the module for inclusion in an existing application.
//   --mode embed-react  -> dist-embed/react/   ES module, React is provided by the host
//   --mode embed-script -> dist-embed/script/  one script with React bundled, for any web page
// A mode, not an environment variable: EMBED=react vite … does not run on Windows.
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig(({ mode }) => {
const kind = mode === 'embed-script' ? 'script' : mode === 'embed-worker' ? 'worker' : 'react';
return {
  plugins: [react()],
  define: { 'process.env.NODE_ENV': JSON.stringify('production') },
  build: {
    outDir: `dist-embed/${kind}`,
    emptyOutDir: true,
    sourcemap: false, // the app serves this file as it is
    cssCodeSplit: false,
    // The worker is a third, React-free bundle: the rule engine alone, run off the page's thread.
    lib: kind === 'script'
      ? { entry: 'src/embed/script.ts', name: 'TradeRakshakStrategyBuilder', formats: ['iife'], fileName: () => 'strategy-builder.js' }
      : kind === 'worker'
        ? { entry: 'src/embed/ruleWorker.ts', name: 'TradeRakshakRuleWorker', formats: ['iife'], fileName: () => 'rule-worker.js' }
        : { entry: 'src/embed/react.ts', formats: ['es'], fileName: () => 'strategy-builder.js' },
    rollupOptions: {
      external: kind === 'react' ? ['react', 'react-dom', 'react-dom/client', 'react/jsx-runtime'] : [],
      output: { assetFileNames: (a) => (a.name?.endsWith('.css') ? 'strategy-builder.css' : '[name][extname]') },
    },
  },
};
});
