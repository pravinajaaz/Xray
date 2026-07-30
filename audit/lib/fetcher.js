// Polite, sequential HTTP client for auditing prospect websites.
// All page fetches go through a single queue with a fixed delay between
// requests so we never hammer a prospect's (often fragile) site.

import { EnvHttpProxyAgent, setGlobalDispatcher } from 'undici';

if (process.env.HTTPS_PROXY || process.env.https_proxy || process.env.HTTP_PROXY || process.env.http_proxy) {
  setGlobalDispatcher(new EnvHttpProxyAgent());
}

const DELAY_MS = Number(process.env.AUDIT_DELAY_MS ?? 2000);
const PAGE_TIMEOUT_MS = 30_000;

export const USER_AGENT =
  'Mozilla/5.0 (compatible; ProspectAuditBot/1.0; site audit tool; contact site owner on request)';

export function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

let queue = Promise.resolve();
let lastRequestAt = 0;

/**
 * Fetch through the sequential queue: at most one in-flight request,
 * with at least DELAY_MS between request starts.
 */
export function politeFetch(url, opts = {}) {
  const run = async () => {
    const wait = lastRequestAt + DELAY_MS - Date.now();
    if (wait > 0) await sleep(wait);
    lastRequestAt = Date.now();
    return fetch(url, {
      redirect: 'follow',
      ...opts,
      headers: {
        'User-Agent': USER_AGENT,
        Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
        'Accept-Language': 'en-US,en;q=0.9',
        ...(opts.headers || {}),
      },
      signal: opts.signal ?? AbortSignal.timeout(PAGE_TIMEOUT_MS),
    });
  };
  const p = queue.then(run, run);
  queue = p.then(
    () => {},
    () => {}
  );
  return p;
}

/**
 * Fetch a page and return a uniform result object; never throws.
 * { ok, status, headers, body, finalUrl, error }
 */
export async function fetchPage(url, opts = {}) {
  try {
    const res = await politeFetch(url, opts);
    const body = opts.method === 'HEAD' ? '' : await res.text();
    return {
      ok: res.ok,
      status: res.status,
      headers: res.headers,
      body,
      finalUrl: res.url || url,
      error: null,
    };
  } catch (err) {
    return {
      ok: false,
      status: 0,
      headers: new Headers(),
      body: '',
      finalUrl: url,
      error: errMessage(err),
    };
  }
}

/**
 * Plain (non-queued) fetch for third-party APIs (PageSpeed, Anthropic).
 * Longer timeout; never throws.
 */
export async function apiFetch(url, opts = {}, timeoutMs = 120_000) {
  try {
    const res = await fetch(url, {
      ...opts,
      signal: opts.signal ?? AbortSignal.timeout(timeoutMs),
    });
    const text = await res.text();
    let json = null;
    try {
      json = JSON.parse(text);
    } catch {
      /* non-JSON body */
    }
    return { ok: res.ok, status: res.status, json, text, error: null };
  } catch (err) {
    return { ok: false, status: 0, json: null, text: '', error: errMessage(err) };
  }
}

function errMessage(err) {
  if (err?.name === 'TimeoutError' || err?.name === 'AbortError') return 'request timed out';
  return err?.cause?.code || err?.code || err?.message || String(err);
}

/** Normalize user input like "https://www.smithlaw.com/" to "smithlaw.com". */
export function normalizeDomain(input) {
  let d = String(input || '').trim().toLowerCase();
  d = d.replace(/^https?:\/\//, '').replace(/\/.*$/, '').replace(/^www\./, '');
  return d;
}

export function baseUrl(domain) {
  return `https://${normalizeDomain(domain)}`;
}
