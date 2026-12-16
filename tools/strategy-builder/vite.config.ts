/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import { viteSingleFile } from 'vite-plugin-singlefile';

// SINGLE_FILE=1 produces one self-contained index.html (used for the hosted demo).
const singleFile = process.env.SINGLE_FILE === '1';

export default defineConfig({
  plugins: singleFile ? [react(), viteSingleFile()] : [react()],
  build: { outDir: singleFile ? 'dist-single' : 'dist', sourcemap: !singleFile },
  test: { environment: 'node', include: ['tests/**/*.test.ts'] },
});
