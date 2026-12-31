import fs from 'node:fs'
import { defineConfig } from '@playwright/test'

const backendPort = process.env.E2E_BACKEND_PORT || '18080'
const frontendPort = process.env.E2E_FRONTEND_PORT || '15173'
const backendBaseURL = `http://127.0.0.1:${backendPort}/xinlijiankangxitong`
const frontendBaseURL = `http://127.0.0.1:${frontendPort}`

const chromeCandidates = [
  process.env.E2E_CHROME_PATH,
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
  '/usr/bin/google-chrome',
  '/usr/bin/google-chrome-stable'
].filter((p) => Boolean(p))

const executablePath = chromeCandidates.find((p) => fs.existsSync(p))

export default defineConfig({
  testDir: './e2e',
  outputDir: 'test-results',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [
    ['list'],
    ['html', { outputFolder: 'playwright-report', open: 'never' }]
  ],
  use: {
    baseURL: frontendBaseURL,
    testIdAttribute: 'data-test',
    headless: true,
    screenshot: 'only-on-failure',
    trace: 'retain-on-failure',
    // 不录制视频：视频依赖额外 ffmpeg 二进制（避免下载 Playwright 浏览器组件）
    video: 'off',
    // 优先复用系统 Chrome（不下载 Playwright 浏览器）；找不到时回退到 channel=chrome
    launchOptions: executablePath ? { executablePath } : undefined,
    channel: executablePath ? undefined : 'chrome'
  },
  webServer: [
    {
      command: 'node e2e/start-backend.mjs',
      url: `${backendBaseURL}/knowledgeArticle/list`,
      reuseExistingServer: false,
      timeout: 180_000
    },
    {
      command: `npm run dev -- --host 127.0.0.1 --port ${frontendPort} --strictPort`,
      url: frontendBaseURL,
      reuseExistingServer: false,
      timeout: 60_000,
      env: {
        VITE_API_PROXY_TARGET: backendBaseURL
      }
    }
  ]
})
