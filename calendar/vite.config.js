import { defineConfig } from 'vite'

export default defineConfig({
  base: '/calendar/',
  build: { license: { fileName: 'THIRD-PARTY-NOTICES.md' } }
})
