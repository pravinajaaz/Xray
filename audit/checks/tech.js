// Check 3: Technical fingerprinting.
// HTTPS + cert validity, viewport meta, framework/generator detection,
// copyright year, last-modified header, sitemap.xml and robots.txt.

import * as cheerio from 'cheerio';
import { fetchPage, baseUrl, normalizeDomain } from '../lib/fetcher.js';

export async function checkTech(domain, { currentYear }) {
  const httpsUrl = baseUrl(domain);
  let page = await fetchPage(httpsUrl);

  const https = {
    available: page.ok || (page.status > 0 && page.status < 500),
    certValid: page.status > 0, // TLS handshake succeeded if we got any HTTP status
    error: page.error,
  };

  // If HTTPS failed at the transport level, see whether plain HTTP works.
  if (!https.certValid) {
    const insecure = await fetchPage(`http://${normalizeDomain(domain)}`);
    if (insecure.ok) {
      https.httpOnlyFallback = true;
      page = insecure;
    }
  }

  if (page.status === 0) {
    return {
      assessed: false,
      error: `site unreachable over HTTPS and HTTP (${page.error || 'unknown error'})`,
      https,
    };
  }

  const $ = cheerio.load(page.body);
  const html = page.body;

  const viewport = $('meta[name="viewport"]').attr('content') || null;

  // Framework / generator detection.
  const generator = $('meta[name="generator"]').attr('content') || null;
  let framework = null;
  let frameworkVersion = null;
  let theme = null;
  if (generator) {
    const m = generator.match(/^([A-Za-z][\w .-]*?)\s*([\d][\d.]*)?$/);
    if (m) {
      framework = m[1].trim();
      frameworkVersion = m[2] || null;
    } else framework = generator;
  }
  if (!framework && /wp-content|wp-includes|wp-json/i.test(html)) framework = 'WordPress';
  if (/wp-content/i.test(html)) {
    const t = html.match(/wp-content\/themes\/([a-z0-9_-]+)/i);
    if (t) theme = t[1];
    if (!framework) framework = 'WordPress';
  }
  if (!framework) {
    if (/cdn\.shopify\.com/i.test(html)) framework = 'Shopify';
    else if (/_next\/static/i.test(html)) framework = 'Next.js';
    else if (/wixstatic\.com|wix\.com/i.test(html)) framework = 'Wix';
    else if (/squarespace/i.test(html)) framework = 'Squarespace';
  }

  // Copyright year: prefer the footer, fall back to whole page.
  const footerText = $('footer').text() || $('[class*="footer"], [id*="footer"]').text();
  const copyrightYear = findCopyrightYear(footerText) ?? findCopyrightYear($('body').text());

  const lastModified = page.headers.get('last-modified') || null;

  const robots = await urlExists(`${httpsUrl}/robots.txt`);
  let sitemap = await urlExists(`${httpsUrl}/sitemap.xml`);
  if (!sitemap && robots) {
    // robots.txt often points at a differently-named sitemap.
    const robotsBody = (await fetchPage(`${httpsUrl}/robots.txt`)).body;
    sitemap = /^sitemap:\s*\S+/im.test(robotsBody);
  }

  return {
    assessed: true,
    error: null,
    https,
    viewport: { present: !!viewport, content: viewport },
    framework,
    frameworkVersion,
    generator,
    theme,
    copyrightYear,
    copyrightStale: copyrightYear != null && copyrightYear < currentYear,
    lastModified,
    sitemapXml: sitemap,
    robotsTxt: robots,
  };
}

function findCopyrightYear(text) {
  if (!text) return null;
  const matches = [
    ...text.matchAll(/(?:©|&copy;|\bcopyright\b)[^\d]{0,40}?(\d{4})(?:\s*[-–]\s*(\d{4}))?/gi),
  ];
  let best = null;
  for (const m of matches) {
    const year = parseInt(m[2] || m[1], 10);
    if (year >= 1990 && year <= 2100 && (best == null || year > best)) best = year;
  }
  return best;
}

async function urlExists(url) {
  const head = await fetchPage(url, { method: 'HEAD' });
  if (head.status === 405 || head.status === 403) {
    const get = await fetchPage(url);
    return get.ok;
  }
  return head.ok;
}
