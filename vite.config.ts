import adapter from '@sveltejs/adapter-static';
import { sveltekit } from '@sveltejs/kit/vite';
import tailwindcss from '@tailwindcss/vite';
import { defineConfig, type Plugin } from 'vite';
import {
	authenticateLyon1,
	fetchTeacherSchedule,
	fetchAuthenticatedIcs,
	validateExternalCalendarUrl
} from './api/lyon1-core.js';

function readJsonBody(req: any): Promise<any> {
	return new Promise((resolve, reject) => {
		let data = '';
		req.on('data', (chunk: any) => {
			data += chunk;
		});
		req.on('end', () => {
			try {
				resolve(data ? JSON.parse(data) : {});
			} catch (e) {
				reject(e);
			}
		});
		req.on('error', reject);
	});
}

function icsDevProxy(): Plugin {
	return {
		name: 'ics-dev-proxy',
		configureServer(server) {
			server.middlewares.use('/api/lyon1', async (req, res) => {
				res.setHeader('Access-Control-Allow-Origin', '*');
				res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
				res.setHeader('Access-Control-Allow-Headers', 'Content-Type');
				res.setHeader('Content-Type', 'application/json; charset=utf-8');

				const method = (req as any).method;
				if (method === 'OPTIONS') {
					res.statusCode = 200;
					res.end();
					return;
				}
				if (method !== 'POST') {
					res.statusCode = 405;
					res.end(JSON.stringify({ ok: false, error: 'Méthode non autorisée' }));
					return;
				}
				try {
					const body = await readJsonBody(req);
					if (body.action === 'login') {
						const result = await authenticateLyon1(body.username, body.password);
						res.statusCode = result.status || 200;
						res.end(JSON.stringify(result));
						return;
					}
					if (body.action === 'teacher_schedule') {
						const result = await fetchTeacherSchedule(
							body.teacherName,
							body.session,
							body.projectId || '1',
							body.resourceId || null
						);
						res.statusCode = 200;
						res.end(JSON.stringify(result));
						return;
					}
					if (body.action === 'fetch_ics') {
						const result = await fetchAuthenticatedIcs(body.url, body.session);
						res.statusCode = result.ok ? 200 : 502;
						res.end(JSON.stringify(result));
						return;
					}
					res.statusCode = 400;
					res.end(JSON.stringify({ ok: false, error: 'Action inconnue' }));
				} catch (err: any) {
					res.statusCode = 500;
					res.end(JSON.stringify({ ok: false, error: err?.message || 'Erreur serveur Lyon 1' }));
				}
			});

			server.middlewares.use('/api/proxy-calendar', async (req, res) => {
				try {
					const reqUrl = new URL((req as any).url || '', 'http://localhost:5173');
					const rawTarget = reqUrl.searchParams.get('url');
					if (!rawTarget) {
						res.statusCode = 400;
						res.end('Missing url query parameter');
						return;
					}

					const targetUrl = validateExternalCalendarUrl(rawTarget, false);

					const upstream = await fetch(targetUrl, {
						headers: {
							'User-Agent':
								'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36',
							Accept: 'text/calendar, text/plain, */*'
						}
					});

					const body = await upstream.text();
					res.setHeader('Cache-Control', 'no-store, private');
					res.setHeader('X-Content-Type-Options', 'nosniff');
					res.setHeader('Content-Type', 'text/calendar; charset=utf-8');
					res.statusCode = upstream.status;
					res.end(body);
				} catch (err: any) {
					res.statusCode = 400;
					res.end(err?.message || 'Proxy error');
				}
			});
		}
	};
}

export default defineConfig({
	plugins: [
		icsDevProxy(),
		tailwindcss(),
		sveltekit({
			compilerOptions: {
				runes: ({ filename }) =>
					filename.split(/[/\\]/).includes('node_modules') ? undefined : true
			},
			adapter: adapter()
		})
	],
	server: {
		host: true,
		port: 5173
	},
	preview: {
		host: true,
		port: 4173
	}
});
