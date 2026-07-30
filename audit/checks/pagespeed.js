// Check 1: Google PageSpeed Insights (mobile strategy).
// Free API; key read from PAGESPEED_API_KEY (works keyless at very low volume).

import { apiFetch, baseUrl } from '../lib/fetcher.js';

const PSI_ENDPOINT = 'https://www.googleapis.com/pagespeedonline/v5/runPagespeed';

// Google's Core Web Vitals thresholds ("good" ceiling).
const THRESHOLDS = { lcpMs: 2500, cls: 0.1, inpMs: 200 };

/**
 * Run PSI for one domain. Returns:
 * {
 *   assessed, error,
 *   performanceScore,          // 0-100 (Lighthouse mobile)
 *   lcpMs, cls, inpMs,         // field data when available, else lab (inp: field only)
 *   metricSource,              // 'field' | 'lab'
 *   coreWebVitals: { pass, lcpPass, clsPass, inpPass }
 * }
 */
export async function checkPagespeed(domain) {
  const params = new URLSearchParams({
    url: baseUrl(domain),
    strategy: 'mobile',
    category: 'performance',
  });
  if (process.env.PAGESPEED_API_KEY) params.set('key', process.env.PAGESPEED_API_KEY);

  const res = await apiFetch(`${PSI_ENDPOINT}?${params}`, {}, 120_000);
  if (!res.ok || !res.json) {
    const detail = res.json?.error?.message || res.error || `HTTP ${res.status}`;
    return { assessed: false, error: `PageSpeed Insights unavailable (${detail})` };
  }

  const data = res.json;
  const lighthouse = data.lighthouseResult || {};
  const audits = lighthouse.audits || {};
  const field = (data.loadingExperience && data.loadingExperience.metrics) || {};

  const performanceScore =
    lighthouse.categories?.performance?.score != null
      ? Math.round(lighthouse.categories.performance.score * 100)
      : null;

  // Prefer real-user (CrUX) field data; fall back to lab values.
  const fieldLcp = field.LARGEST_CONTENTFUL_PAINT_MS?.percentile;
  const fieldCls = field.CUMULATIVE_LAYOUT_SHIFT_SCORE?.percentile; // stored *100
  const fieldInp = field.INTERACTION_TO_NEXT_PAINT?.percentile;
  const hasField = fieldLcp != null || fieldCls != null || fieldInp != null;

  const lcpMs = fieldLcp ?? numeric(audits['largest-contentful-paint']);
  const cls = fieldCls != null ? fieldCls / 100 : numeric(audits['cumulative-layout-shift']);
  const inpMs = fieldInp ?? null; // INP is a real-user metric; no lab equivalent

  const lcpPass = lcpMs != null ? lcpMs <= THRESHOLDS.lcpMs : null;
  const clsPass = cls != null ? cls <= THRESHOLDS.cls : null;
  const inpPass = inpMs != null ? inpMs <= THRESHOLDS.inpMs : null;

  // Overall CWV verdict: Google's own category when present, else per-metric.
  let pass;
  const overall = data.loadingExperience?.overall_category;
  if (overall) pass = overall === 'FAST';
  else pass = [lcpPass, clsPass, inpPass].filter((v) => v != null).every(Boolean) &&
    [lcpPass, clsPass].some((v) => v != null);

  return {
    assessed: true,
    error: null,
    performanceScore,
    lcpMs: round(lcpMs),
    cls: cls != null ? Math.round(cls * 1000) / 1000 : null,
    inpMs: round(inpMs),
    metricSource: hasField ? 'field' : 'lab',
    coreWebVitals: { pass, lcpPass, clsPass, inpPass },
  };
}

function numeric(audit) {
  return audit && typeof audit.numericValue === 'number' ? audit.numericValue : null;
}

function round(v) {
  return v != null ? Math.round(v) : null;
}
