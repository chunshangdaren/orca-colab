// OAuth2 PKCE flow and token management for Google Colab Public API. See LICENSE and README.md.
import { spawn, spawnSync } from 'node:child_process';
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';

export const colabScope = 'https://www.googleapis.com/auth/colaboratory';
const scopes = ['openid', 'https://www.googleapis.com/auth/userinfo.email', colabScope].join(' ');

export function resolveDataDir() {
  return (
    process.env.COLAB_OPS_DATA_DIR ||
    process.env.ORCA_COLAB_DATA_DIR ||
    path.join(os.homedir(), '.orca-colab')
  );
}

export function resolveClientSecretPath(dataDir = resolveDataDir()) {
  return (
    process.env.COLAB_OPS_CLIENT_SECRET_PATH ||
    process.env.ORCA_COLAB_CLIENT_SECRET_PATH ||
    path.join(dataDir, 'client_secret.json')
  );
}

export function resolveTokenPath(dataDir = resolveDataDir()) {
  return path.join(dataDir, 'token.json');
}

export function openExternalUrl(url) {
  try {
    let child;
    if (process.platform === 'win32') {
      const rundll = path.join(process.env.SystemRoot || 'C:\\Windows', 'System32', 'rundll32.exe');
      child = spawn(rundll, ['url.dll,FileProtocolHandler', url], {
        detached: true,
        stdio: 'ignore',
        windowsHide: true,
      });
    } else if (process.platform === 'darwin') {
      child = spawn('open', [url], { detached: true, stdio: 'ignore' });
    } else {
      child = spawn('xdg-open', [url], { detached: true, stdio: 'ignore' });
    }
    child.on('error', () => {});
    child.unref();
  } catch {}
}

export function readJsonFile(file, fallback = null) {
  try {
    return JSON.parse(fs.readFileSync(file, 'utf8').replace(/^\uFEFF/, ''));
  } catch (err) {
    if (err.code === 'ENOENT') return fallback;
    throw new Error('Cannot parse JSON file: ' + path.basename(file));
  }
}

export function writeJsonAtomic(file, obj, { pretty = false } = {}) {
  const dir = path.dirname(file);
  fs.mkdirSync(dir, { recursive: true, mode: 0o700 });
  const temp = file + '.' + crypto.randomUUID() + '.tmp';
  const body = pretty ? JSON.stringify(obj, null, 2) + '\n' : JSON.stringify(obj);
  try {
    fs.writeFileSync(temp, body, { flag: 'wx', mode: 0o600, encoding: 'utf8' });
    fs.renameSync(temp, file);
  } finally {
    fs.rmSync(temp, { force: true });
  }
}

function clientConfig(dataDir = resolveDataDir()) {
  const file = resolveClientSecretPath(dataDir);
  const raw = readJsonFile(file, null);
  const client = raw?.installed;
  if (!client?.client_id) {
    throw new Error('Provide a Desktop app client_secret.json before login (expected at ' + file + ').');
  }
  return client;
}

function saveToken(dataDir, client, result, previousRefreshToken) {
  if (!result.access_token) throw new Error('OAuth response is missing an access token.');
  const lifetime = Number(result.expires_in);
  const token = {
    client_id: client.client_id,
    access_token: result.access_token,
    refresh_token: result.refresh_token || previousRefreshToken || '',
    expires_at: Date.now() + (Number.isFinite(lifetime) ? Math.max(0, lifetime - 60) : 0) * 1000,
  };
  writeJsonAtomic(resolveTokenPath(dataDir), token);
  return token.access_token;
}

let systemProxyCache = { at: 0, value: null };

function normalizeProxyUrl(raw) {
  const value = String(raw || '').trim();
  if (!value) return null;
  try {
    const parsed = new URL(value.includes('://') ? value : 'http://' + value);
    if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') return null;
    if (!parsed.hostname) return null;
    return parsed;
  } catch {
    return null;
  }
}

function matchesBypass(hostname, rawList) {
  const host = String(hostname || '').toLowerCase().replace(/^\[|\]$/g, '');
  if (!host || host === 'localhost' || host === '127.0.0.1' || host === '::1' || host.startsWith('127.')) {
    return true;
  }
  const entries = String(rawList || '')
    .split(/[,;\s]+/)
    .map((s) => s.trim().toLowerCase())
    .filter(Boolean);
  for (const rawEntry of entries) {
    if (rawEntry === '*') return true;
    if (rawEntry === '<local>') {
      if (!host.includes('.')) return true;
      continue;
    }
    const entry = rawEntry.replace(/:\d+$/, '');
    if (entry.includes('*')) {
      const pattern = '^' + entry.replace(/[.+?^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$';
      if (new RegExp(pattern).test(host)) return true;
      continue;
    }
    const domain = entry.replace(/^\./, '');
    if (host === domain || host.endsWith('.' + domain)) return true;
  }
  return false;
}

function readSystemProxy(platform = process.platform) {
  if (platform === 'win32') {
    const res = spawnSync(
      'reg',
      ['query', 'HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings'],
      { encoding: 'utf8', timeout: 2000, windowsHide: true }
    );
    if (res.status !== 0 || !res.stdout) return null;
    const enable = /ProxyEnable\s+REG_DWORD\s+0x([0-9a-f]+)/i.exec(res.stdout);
    if (!enable || parseInt(enable[1], 16) === 0) return null;
    const serverMatch = /ProxyServer\s+REG_SZ\s+([^\r\n]+)/i.exec(res.stdout);
    if (!serverMatch) return null;
    const overrideMatch = /ProxyOverride\s+REG_SZ\s+([^\r\n]+)/i.exec(res.stdout);
    const rawServer = serverMatch[1].trim();
    const map = {};
    if (rawServer.includes('=')) {
      for (const part of rawServer.split(';')) {
        const idx = part.indexOf('=');
        if (idx > 0) map[part.slice(0, idx).trim().toLowerCase()] = part.slice(idx + 1).trim();
      }
    } else {
      map.http = rawServer;
      map.https = rawServer;
    }
    return {
      http: map.http || '',
      https: map.https || map.http || '',
      bypass: overrideMatch ? overrideMatch[1].trim() : '',
    };
  }
  if (platform === 'darwin') {
    const res = spawnSync('scutil', ['--proxy'], { encoding: 'utf8', timeout: 2000 });
    if (res.status !== 0 || !res.stdout) return null;
    const get = (key) => new RegExp('^\\s*' + key + '\\s*:\\s*(\\S+)', 'm').exec(res.stdout)?.[1] || '';
    const httpProxy = get('HTTPEnable') === '1' && get('HTTPProxy') ? `${get('HTTPProxy')}:${get('HTTPPort') || 80}` : '';
    const httpsProxy = get('HTTPSEnable') === '1' && get('HTTPSProxy') ? `${get('HTTPSProxy')}:${get('HTTPSPort') || 443}` : '';
    if (!httpProxy && !httpsProxy) return null;
    return { http: httpProxy, https: httpsProxy || httpProxy, bypass: '' };
  }
  return null;
}

export function resolveProxyUrl(target, { env = process.env, platform = process.platform, systemProxy } = {}) {
  const url = target instanceof URL ? target : new URL(String(target));
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return null;
  const isHttps = url.protocol === 'https:';
  const envNoProxy = env.NO_PROXY || env.no_proxy || '';
  if (matchesBypass(url.hostname, envNoProxy)) return null;

  const envProxy = isHttps
    ? env.HTTPS_PROXY || env.https_proxy || env.ALL_PROXY || env.all_proxy
    : env.HTTP_PROXY || env.http_proxy || env.ALL_PROXY || env.all_proxy;
  if (envProxy) return normalizeProxyUrl(envProxy);

  let sys = systemProxy;
  if (sys === undefined) {
    const now = Date.now();
    if (now - systemProxyCache.at > 15000) {
      systemProxyCache = { at: now, value: readSystemProxy(platform) };
    }
    sys = systemProxyCache.value;
  }
  if (!sys) return null;
  if (matchesBypass(url.hostname, sys.bypass)) return null;
  return normalizeProxyUrl(isHttps ? sys.https : sys.http);
}

function normalizeRequestBody(body, headers) {
  if (body == null) return null;
  if (body instanceof URLSearchParams) {
    const hasCt = Object.keys(headers).some((k) => k.toLowerCase() === 'content-type');
    if (!hasCt) headers['Content-Type'] = 'application/x-www-form-urlencoded;charset=UTF-8';
    return Buffer.from(body.toString(), 'utf8');
  }
  if (typeof body === 'string') return Buffer.from(body, 'utf8');
  if (Buffer.isBuffer(body)) return body;
  if (body instanceof Uint8Array) return Buffer.from(body);
  return Buffer.from(String(body), 'utf8');
}

function requestViaProxy(targetUrl, proxyUrl, init = {}) {
  const method = String(init.method || 'GET').toUpperCase();
  const headers = {};
  if (init.headers instanceof Headers) {
    for (const [k, v] of init.headers.entries()) headers[k] = v;
  } else if (init.headers && typeof init.headers === 'object') {
    for (const [k, v] of Object.entries(init.headers)) {
      if (v !== undefined) headers[k] = String(v);
    }
  }
  const bodyBuf = normalizeRequestBody(init.body, headers);
  if (bodyBuf && !Object.keys(headers).some((k) => k.toLowerCase() === 'content-length')) {
    headers['Content-Length'] = String(bodyBuf.length);
  }
  const signal = init.signal;
  if (signal?.aborted) {
    return Promise.reject(signal.reason || new DOMException('The operation was aborted.', 'AbortError'));
  }

  const proxyPort = Number(proxyUrl.port) || (proxyUrl.protocol === 'https:' ? 443 : 80);
  const proxyAuth = proxyUrl.username || proxyUrl.password
    ? 'Basic ' + Buffer.from(decodeURIComponent(proxyUrl.username) + ':' + decodeURIComponent(proxyUrl.password)).toString('base64')
    : '';
  const proxyMod = proxyUrl.protocol === 'https:' ? https : http;

  return new Promise((resolve, reject) => {
    let settled = false;
    let activeSocket = null;
    let activeReq = null;
    let proxyReq = null;

    const cleanup = () => {
      if (signal) signal.removeEventListener('abort', onAbort);
    };
    const fail = (err) => {
      if (settled) return;
      settled = true;
      cleanup();
      try { proxyReq?.destroy(); } catch {}
      try { activeReq?.destroy(); } catch {}
      try { activeSocket?.destroy(); } catch {}
      reject(err);
    };
    const onAbort = () => fail(signal.reason || new DOMException('The operation was aborted.', 'AbortError'));
    if (signal) signal.addEventListener('abort', onAbort, { once: true });

    const handleResponse = (res) => {
      const status = res.statusCode || 0;
      if (init.redirect === 'error' && [301, 302, 303, 307, 308].includes(status)) {
        res.resume();
        fail(new TypeError('Unexpected redirect response (HTTP ' + status + ').'));
        return;
      }
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('error', fail);
      res.on('end', () => {
        if (settled) return;
        settled = true;
        cleanup();
        const resHeaders = new Headers();
        for (const [k, v] of Object.entries(res.headers)) {
          if (Array.isArray(v)) {
            for (const item of v) resHeaders.append(k, item);
          } else if (v !== undefined) {
            resHeaders.set(k, v);
          }
        }
        const nullBody = status === 204 || status === 205 || status === 304;
        const payload = nullBody ? null : Buffer.concat(chunks);
        resolve(new Response(payload, { status, statusText: res.statusMessage || '', headers: resHeaders }));
      });
    };

    if (targetUrl.protocol === 'http:') {
      const reqHeaders = { ...headers, Host: targetUrl.host, Connection: 'close' };
      if (proxyAuth) reqHeaders['Proxy-Authorization'] = proxyAuth;
      activeReq = proxyMod.request(
        {
          hostname: proxyUrl.hostname,
          port: proxyPort,
          method,
          path: targetUrl.href,
          headers: reqHeaders,
          agent: false,
        },
        handleResponse
      );
      activeReq.on('error', fail);
      if (bodyBuf) activeReq.write(bodyBuf);
      activeReq.end();
      return;
    }

    const targetPort = Number(targetUrl.port) || 443;
    const rawHost = targetUrl.hostname.replace(/^\[|\]$/g, '');
    const authority = (rawHost.includes(':') ? `[${rawHost}]` : rawHost) + ':' + targetPort;
    const connectHeaders = { Host: authority };
    if (proxyAuth) connectHeaders['Proxy-Authorization'] = proxyAuth;

    proxyReq = proxyMod.request({
      hostname: proxyUrl.hostname,
      port: proxyPort,
      method: 'CONNECT',
      path: authority,
      headers: connectHeaders,
      agent: false,
    });
    proxyReq.on('error', fail);
    proxyReq.on('connect', (proxyRes, socket, head) => {
      activeSocket = socket;
      if (proxyRes.statusCode !== 200) {
        fail(new Error('HTTP proxy CONNECT failed (HTTP ' + proxyRes.statusCode + ').'));
        return;
      }
      if (head?.length) socket.unshift(head);
      const reqHeaders = { ...headers, Host: targetUrl.host, Connection: 'close' };
      activeReq = https.request(
        {
          socket,
          ...(net.isIP(rawHost) ? {} : { servername: rawHost }),
          hostname: rawHost,
          port: targetPort,
          method,
          path: targetUrl.pathname + targetUrl.search,
          headers: reqHeaders,
          agent: false,
        },
        handleResponse
      );
      activeReq.on('error', fail);
      if (bodyBuf) activeReq.write(bodyBuf);
      activeReq.end();
    });
    proxyReq.end();
  });
}

export async function fetchWithProxy(url, init = {}, proxyOpts) {
  const targetUrl = url instanceof URL ? url : new URL(String(url));
  const proxyUrl = resolveProxyUrl(targetUrl, proxyOpts);
  if (!proxyUrl) return globalThis.fetch(targetUrl, init);
  return requestViaProxy(targetUrl, proxyUrl, init);
}

async function exchange(client, fields) {
  const body = new URLSearchParams({ client_id: client.client_id, ...fields });
  if (client.client_secret) body.set('client_secret', client.client_secret);
  const response = await fetchWithProxy('https://oauth2.googleapis.com/token', {
    method: 'POST',
    body,
    redirect: 'error',
    signal: AbortSignal.timeout(15000),
  });
  if (!response.ok) {
    throw new Error('OAuth token request failed (HTTP ' + response.status + '). Run login to reauthorize.');
  }
  return response.json();
}

export async function login({ openBrowser = true, dataDir = resolveDataDir() } = {}) {
  const client = clientConfig(dataDir);
  const verifier = crypto.randomBytes(32).toString('base64url');
  const challenge = crypto.createHash('sha256').update(verifier).digest('base64url');
  const state = crypto.randomBytes(24).toString('base64url');
  const server = http.createServer();
  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  const redirect = 'http://127.0.0.1:' + server.address().port + '/callback';
  let timer;
  try {
    const code = await new Promise((resolve, reject) => {
      timer = setTimeout(() => reject(new Error('OAuth login timed out.')), 300000);
      server.on('request', (req, res) => {
        const prefix = '/callback?';
        const params = new URLSearchParams(req.url.slice(prefix.length));
        if (req.method !== 'GET' || !req.url.startsWith(prefix) || params.get('state') !== state) {
          res.writeHead(400).end('Invalid callback.');
          return;
        }
        const authCode = params.get('code');
        res.setHeader('Content-Type', 'text/plain; charset=utf-8');
        res.end('Return to the terminal to see the login result.');
        if (!authCode || params.has('error')) reject(new Error('Authorization declined or incomplete.'));
        else resolve(authCode);
      });
      const url = new URL('https://accounts.google.com/o/oauth2/v2/auth');
      url.search = new URLSearchParams({
        client_id: client.client_id,
        redirect_uri: redirect,
        response_type: 'code',
        scope: scopes,
        access_type: 'offline',
        prompt: 'consent',
        state,
        code_challenge: challenge,
        code_challenge_method: 'S256',
      }).toString();
      console.error('Open this URL on this computer to authorize:\n' + url.href);
      if (openBrowser) openExternalUrl(url.href);
    });
    const result = await exchange(client, {
      code,
      redirect_uri: redirect,
      code_verifier: verifier,
      grant_type: 'authorization_code',
    });
    if (result.scope && !result.scope.split(' ').includes(colabScope)) {
      throw new Error('Colab API scope was not granted.');
    }
    saveToken(dataDir, client, result);
    console.error('Colab login complete.');
  } finally {
    clearTimeout(timer);
    server.close();
    server.closeAllConnections();
  }
}

let refreshing;
export async function authHeaders({ forceRefresh = false, dataDir = resolveDataDir() } = {}) {
  const token = readJsonFile(resolveTokenPath(dataDir), null);
  if (!token) throw new Error('OAuth token not found. Run: node cli.mjs login');
  const client = clientConfig(dataDir);
  if (token.client_id && client.client_id !== token.client_id) {
    throw new Error('OAuth client changed. Run login again.');
  }
  const expiresAt = Number(token.expires_at ?? token.expiry_date ?? 0);
  let accessToken = token.access_token;
  if (forceRefresh || !Number.isFinite(expiresAt) || Date.now() >= expiresAt || !accessToken) {
    if (!token.refresh_token) throw new Error('Token expired and no refresh_token is stored. Run login again.');
    refreshing ??= exchange(client, { grant_type: 'refresh_token', refresh_token: token.refresh_token })
      .then((result) => saveToken(dataDir, client, result, token.refresh_token))
      .finally(() => { refreshing = undefined; });
    accessToken = await refreshing;
  }
  const headers = { Authorization: 'Bearer ' + accessToken };
  if (client.project_id) headers['X-Goog-User-Project'] = client.project_id;
  return headers;
}
