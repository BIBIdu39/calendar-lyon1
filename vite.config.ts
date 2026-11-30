import { sveltekit } from '@sveltejs/kit/vite';
import adapter from '@sveltejs/adapter-static';
import { vitePreprocess } from '@sveltejs/vite-plugin-svelte';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig } from 'vite';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';

const precacheId = 'virtual:douapp-precache';

function precacheManifest() {
  const contents = readFileSync('.svelte-kit/output/client/.vite/manifest.json', 'utf8');
  const manifest = JSON.parse(contents) as Record<string, { file: string; css?: string[]; assets?: string[] }>;
  const built = Object.values(manifest).flatMap(({ file, css = [], assets = [] }) => [file, ...css, ...assets]);
  const published = readdirSync('static', { recursive: true, withFileTypes: true })
    .filter((entry) => entry.isFile())
    .map((entry) => (entry.parentPath + '/' + entry.name).slice('static/'.length).replace(/\\/g, '/'));
  const paths = [...new Set([...built, ...published])].map((path) => '/' + path);
  const version = createHash('sha256').update(contents).digest('hex').slice(0, 20);
  return `export const assets = ${JSON.stringify(['/', ...paths])}; export const version = ${JSON.stringify(version)};`;
}

export default defineConfig({
  plugins: [
    tailwindcss(),
    {
      name: 'douapp-precache-manifest',
      apply: 'build',
      resolveId: (id) => id === precacheId ? '\0' + id : undefined,
      load: (id) => id === '\0' + precacheId ? precacheManifest() : undefined
    },
    sveltekit({
      preprocess: vitePreprocess(),
      compilerOptions: {
        runes: ({ filename }) => filename.split(/[/\\]/).includes('node_modules') ? undefined : true
      },
      appDir: 'app',
      adapter: adapter(),
      csp: {
        mode: 'hash',
        directives: {
          'default-src': ['self'],
          'script-src': ['self'],
          'style-src': ['self', 'unsafe-inline'],
          'img-src': ['self', 'data:', 'blob:'],
          'font-src': ['self', 'data:'],
          'connect-src': ['self', 'https://api.github.com'],
          'worker-src': ['self', 'blob:'],
          'frame-src': ['none'],
          'object-src': ['none'],
          'base-uri': ['none'],
          'form-action': ['self']
        }
      },
      serviceWorker: { register: false }
    })
  ],
  server: { port: 5173 },
  preview: { port: 4173 }
});
