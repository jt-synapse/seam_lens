import path from 'node:path';
import { fileURLToPath } from 'node:url';
import react from '@vitejs/plugin-react';
import { configDefaults, defineConfig } from 'vitest/config';

const rootDir = path.dirname(fileURLToPath(import.meta.url));

export default defineConfig({
  plugins: [react()],
  resolve: {
    alias: {
      '@': path.resolve(rootDir, './src'),
    },
  },
  test: {
    exclude: [...configDefaults.exclude, '**/.worktrees/**'],
    environment: 'node',
    pool: 'vmThreads',
    // Bound concurrent PGlite instances during the full release suite.
    maxWorkers: 3,
  },
});
