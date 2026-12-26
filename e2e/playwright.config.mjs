import { defineConfig } from '@playwright/test';
export default defineConfig({ testDir: '.', timeout: 90_000, workers: 2, fullyParallel: true, reporter: 'list', use: { baseURL: process.env.APP_URL, viewport: { width: 1280, height: 850 } } });
