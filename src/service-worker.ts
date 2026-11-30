/// <reference types="@sveltejs/kit" />
/// <reference no-default-lib="true"/>
/// <reference lib="esnext" />
/// <reference lib="webworker" />

const sw = self as unknown as ServiceWorkerGlobalScope;

import { assets, version } from 'virtual:douapp-precache';

const CACHE = `douapp-cache-${version}`;
const ASSETS: string[] = assets;

sw.addEventListener('install', (event: ExtendableEvent) => {
	async function addFilesToCache() {
		const cache = await caches.open(CACHE);
		await cache.addAll(ASSETS);
	}
	event.waitUntil(addFilesToCache());
});

// Allow the app's "Rechercher une mise à jour" button to activate a freshly downloaded version immediately
// without touching IndexedDB or localStorage (preserving the user's connected Lyon 1 session!).
sw.addEventListener('message', (event: ExtendableMessageEvent) => {
	if (event.data && event.data.type === 'SKIP_WAITING') {
		sw.skipWaiting();
	}
});

sw.addEventListener('activate', (event: ExtendableEvent) => {
	async function deleteOldCaches() {
		for (const key of await caches.keys()) {
			if (key.startsWith('douapp-cache-') && key !== CACHE) await caches.delete(key);
		}
		await sw.clients.claim();
	}
	event.waitUntil(deleteOldCaches());
});

sw.addEventListener('fetch', (event: FetchEvent) => {
	if (event.request.method !== 'GET') return;

	const url = new URL(event.request.url);

	// Security: never intercept or cache /api/* routes or cross-origin requests
	if (url.origin !== sw.location.origin || url.pathname.startsWith('/api/')) {
		return;
	}

	async function respond(): Promise<Response> {
		const cache = await caches.open(CACHE);

		// Always fetch version.json fresh from network so online update checks detect new releases immediately
		if (url.pathname.endsWith('/version.json') || url.pathname === '/service-worker.js') {
			return fetch(event.request, { cache: 'no-store' });
		}

		if (ASSETS.includes(url.pathname)) {
			const cachedResponse = await cache.match(url.pathname);
			if (cachedResponse) return cachedResponse;
		}

		try {
			const response = await fetch(event.request);
			return response;
		} catch {
			const cachedResponse = await cache.match(event.request);
			if (cachedResponse) return cachedResponse;
			return new Response('Hors-ligne', { status: 503 });
		}
	}

	event.respondWith(respond());
});
