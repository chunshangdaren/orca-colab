// ntfy push notification client with optional Bearer auth, retries, and IPv4 fallback. See LICENSE and README.md.
import http from 'node:http';
import https from 'node:https';
import { setTimeout as delay } from 'node:timers/promises';
import { fetchWithProxy, resolveProxyUrl } from './oauth.mjs';

export const DEFAULT_NTFY_SERVER = 'https://ntfy.sh';
export const DEFAULT_NTFY_EVENTS = [
  'gpu_acquired',
  'round_failed',
  'watcher_stopped_error',
  'forward_event',
];

export function resolveNtfyConfig(cfg = {}) {
  const server = String(process.env.COLAB_NTFY_SERVER || cfg.ntfy_server || DEFAULT_NTFY_SERVER)
    .trim()
    .replace(/\/+$/, '');
  const topic = String(process.env.COLAB_NTFY_TOPIC || cfg.ntfy_topic || '').trim();
  const token = String(process.env.COLAB_NTFY_TOKEN || cfg.ntfy_token || '').trim();
  const ipv4Only =
    process.env.COLAB_NTFY_IPV4_ONLY === '1' ||
    Boolean(cfg.ntfy_ipv4_only);
  const events = Array.isArray(cfg.ntfy_events)
    ? cfg.ntfy_events.map((e) => String(e).trim()).filter(Boolean)
    : DEFAULT_NTFY_EVENTS;
  return { server, topic, token, ipv4Only, events };
}

function validateServerUrl(server) {
  let parsed;
  try {
    parsed = new URL(server);
  } catch {
    throw new Error('Invalid ntfy_server URL.');
  }
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new Error('ntfy_server must use http:// or https://.');
  }
  if (parsed.username || parsed.password) {
    throw new Error('Do not embed credentials in ntfy_server URL; use ntfy_token or COLAB_NTFY_TOKEN.');
  }
  return parsed;
}

function postJsonIpv4(urlObj, bodyStr, headers, timeoutMs) {
  return new Promise((resolve, reject) => {
    const mod = urlObj.protocol === 'http:' ? http : https;
    const req = mod.request(
      {
        protocol: urlObj.protocol,
        hostname: urlObj.hostname,
        port: urlObj.port || (urlObj.protocol === 'http:' ? 80 : 443),
        path: (urlObj.pathname.replace(/\/+$/, '') || '') + '/',
        method: 'POST',
        family: 4,
        headers: {
          ...headers,
          'Content-Length': Buffer.byteLength(bodyStr, 'utf8'),
        },
        timeout: timeoutMs,
      },
      (res) => {
        const chunks = [];
        res.on('data', (chunk) => chunks.push(chunk));
        res.on('end', () => {
          const text = Buffer.concat(chunks).toString('utf8');
          resolve({
            ok: res.statusCode >= 200 && res.statusCode < 300,
            status: res.statusCode || 0,
            text,
          });
        });
      }
    );
    req.on('timeout', () => req.destroy(new Error('ntfy request timed out.')));
    req.on('error', reject);
    req.write(bodyStr, 'utf8');
    req.end();
  });
}

export async function sendNtfyNotification(
  cfg,
  {
    event = '',
    title = 'Colab GPU Ops',
    message = '',
    priority = 3,
    tags = [],
  } = {},
  {
    maxAttempts = 3,
    timeoutMs = 15000,
    retryDelayMs = 2000,
    fetchImpl = fetchWithProxy,
  } = {}
) {
  const resolved = resolveNtfyConfig(cfg);
  if (!resolved.topic) {
    return { ok: false, skipped: true, reason: 'no_ntfy_topic' };
  }
  if (event && !resolved.events.includes(event)) {
    return { ok: false, skipped: true, reason: 'event_disabled' };
  }

  let baseUrl;
  try {
    baseUrl = validateServerUrl(resolved.server);
  } catch (err) {
    return { ok: false, error: err.message };
  }

  const normalizedPriority = Math.max(1, Math.min(5, Math.round(Number(priority) || 3)));
  const payload = JSON.stringify({
    topic: resolved.topic,
    title: String(title || 'Colab GPU Ops'),
    message: String(message || ''),
    priority: normalizedPriority,
    ...(Array.isArray(tags) && tags.length ? { tags: tags.map(String) } : {}),
  });

  const headers = { 'Content-Type': 'application/json; charset=utf-8' };
  if (resolved.token) headers.Authorization = 'Bearer ' + resolved.token;

  const targetUrl = baseUrl.href.replace(/\/+$/, '') + '/';
  let lastError = 'ntfy_send_failed';
  let ipv4 = resolved.ipv4Only;

  for (let attempt = 1; attempt <= Math.max(1, maxAttempts); attempt++) {
    try {
      let res;
      if (ipv4) {
        res = await postJsonIpv4(baseUrl, payload, headers, timeoutMs);
      } else {
        try {
          const fetched = await fetchImpl(targetUrl, {
            method: 'POST',
            headers,
            body: payload,
            redirect: 'error',
            signal: AbortSignal.timeout(timeoutMs),
          });
          res = {
            ok: fetched.ok,
            status: fetched.status,
            text: await fetched.text().catch(() => ''),
          };
        } catch (fetchErr) {
          // Use IPv4 for the next bounded delivery attempt when not routing through an HTTP proxy.
          if ((fetchImpl === globalThis.fetch || fetchImpl === fetchWithProxy) && !resolveProxyUrl(targetUrl)) ipv4 = true;
          throw fetchErr;
        }
      }

      if (res.ok) {
        return { ok: true, status: res.status, attempt };
      }
      lastError = 'HTTP ' + res.status;
      if (res.status >= 400 && res.status < 500 && res.status !== 408) {
        return { ok: false, status: res.status, error: lastError };
      }
    } catch (err) {
      lastError = err?.message || 'network_error';
    }

    if (attempt < maxAttempts) {
      await delay(retryDelayMs * attempt);
    }
  }

  return { ok: false, error: lastError };
}
