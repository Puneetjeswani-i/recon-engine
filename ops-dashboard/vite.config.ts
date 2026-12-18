import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// Dev server on :5173. Anything under /api goes to recon-service on :8082 with /api cut off, so
// the browser talks to ONE address (no CORS) and /api/breaks reaches the backend's /breaks.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: {
      '/api': {
        target: process.env.RECON_URL ?? 'http://localhost:8082',
        rewrite: (path) => path.replace(/^\/api/, ''),
      },
    },
  },
})
