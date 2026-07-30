// Check 2: Structured data (JSON-LD) across homepage + up to 5 internal pages.
// Reports presence of LocalBusiness / Attorney / LegalService / FAQPage /
// Review / AggregateRating schema, and NAP consistency (schema vs visible HTML).

import * as cheerio from 'cheerio';
import { fetchPage, baseUrl, normalizeDomain } from '../lib/fetcher.js';

const INTERNAL_PAGE_HINTS =
  /contact|about|practice|service|attorney|our-team|team|lawyer|areas/i;
const MAX_INTERNAL_PAGES = 5;

export async function checkSchema(domain) {
  const home = await fetchPage(baseUrl(domain));
  if (!home.ok) {
    return {
      assessed: false,
      error: `could not fetch homepage (${home.error || `HTTP ${home.status}`})`,
    };
  }

  const pagesScanned = [home.finalUrl];
  const jsonLdBlocks = [];
  const $home = cheerio.load(home.body);
  jsonLdBlocks.push(...extractJsonLd($home, home.finalUrl));

  for (const url of pickInternalLinks($home, home.finalUrl, domain)) {
    const page = await fetchPage(url);
    if (!page.ok) continue;
    pagesScanned.push(page.finalUrl);
    jsonLdBlocks.push(...extractJsonLd(cheerio.load(page.body), page.finalUrl));
  }

  const nodes = flattenNodes(jsonLdBlocks.map((b) => b.data));
  const types = new Set();
  for (const node of nodes) {
    for (const t of asArray(node['@type'])) types.add(String(t));
  }

  const hasType = (...names) =>
    names.some((n) => [...types].some((t) => t.toLowerCase() === n.toLowerCase()));

  const found = {
    localBusiness: hasType('LocalBusiness', 'LegalService', 'Attorney'), // subtypes count
    attorneyOrLegalService: hasType('Attorney', 'LegalService'),
    faqPage: hasType('FAQPage'),
    reviewOrRating: hasType('Review', 'AggregateRating') || nodes.some((n) => n.aggregateRating),
  };

  const nap = checkNap(nodes, $home);

  return {
    assessed: true,
    error: null,
    pagesScanned,
    jsonLdBlockCount: jsonLdBlocks.length,
    typesFound: [...types].sort(),
    found,
    nap,
  };
}

function pickInternalLinks($, pageUrl, domain) {
  const host = normalizeDomain(domain);
  const seen = new Set();
  const links = [];
  $('a[href]').each((_, el) => {
    if (links.length >= MAX_INTERNAL_PAGES) return;
    const href = $(el).attr('href');
    let url;
    try {
      url = new URL(href, pageUrl);
    } catch {
      return;
    }
    if (!/^https?:$/.test(url.protocol)) return;
    if (normalizeDomain(url.hostname) !== host) return;
    url.hash = '';
    const key = url.href.replace(/\/$/, '');
    if (seen.has(key) || key === pageUrl.replace(/\/$/, '')) return;
    if (!INTERNAL_PAGE_HINTS.test(url.pathname)) return;
    seen.add(key);
    links.push(url.href);
  });
  return links;
}

function extractJsonLd($, sourceUrl) {
  const blocks = [];
  $('script[type="application/ld+json"]').each((_, el) => {
    const raw = $(el).contents().text();
    if (!raw || !raw.trim()) return;
    try {
      blocks.push({ sourceUrl, data: JSON.parse(raw.trim()) });
    } catch {
      // Some sites emit JSON with trailing commas or comments; try a light cleanup.
      try {
        blocks.push({ sourceUrl, data: JSON.parse(raw.replace(/,\s*([}\]])/g, '$1')) });
      } catch {
        /* unparseable block — skip */
      }
    }
  });
  return blocks;
}

/** Flatten JSON-LD (arrays, @graph, nested objects) into a list of typed nodes. */
function flattenNodes(items) {
  const out = [];
  const walk = (node) => {
    if (Array.isArray(node)) return node.forEach(walk);
    if (!node || typeof node !== 'object') return;
    if (node['@type']) out.push(node);
    if (node['@graph']) walk(node['@graph']);
    for (const value of Object.values(node)) {
      if (value && typeof value === 'object') walk(value);
    }
  };
  walk(items);
  return out;
}

function asArray(v) {
  return v == null ? [] : Array.isArray(v) ? v : [v];
}

/** Compare name / address / phone in schema against the visible homepage HTML. */
function checkNap(nodes, $home) {
  const bizNode = nodes.find((n) =>
    asArray(n['@type']).some((t) =>
      /localbusiness|legalservice|attorney|organization/i.test(String(t))
    )
  );

  const schemaName = bizNode?.name ? String(bizNode.name) : null;
  const schemaPhone = bizNode?.telephone ? normalizePhone(String(bizNode.telephone)) : null;
  const addr = bizNode?.address;
  const schemaAddress = addr
    ? typeof addr === 'string'
      ? addr
      : [addr.streetAddress, addr.addressLocality, addr.addressRegion, addr.postalCode]
          .filter(Boolean)
          .join(', ')
    : null;

  const bodyText = $home('body').text();
  const htmlPhones = new Set();
  $home('a[href^="tel:"]').each((_, el) => {
    const p = normalizePhone($home(el).attr('href').replace(/^tel:/, ''));
    if (p) htmlPhones.add(p);
  });
  for (const m of bodyText.matchAll(/\(?\d{3}\)?[\s.-]\d{3}[\s.-]\d{4}/g)) {
    const p = normalizePhone(m[0]);
    if (p) htmlPhones.add(p);
  }

  const issues = [];
  if (!bizNode) {
    issues.push('No business schema found, so search engines get no structured name/address/phone at all.');
  } else {
    if (!schemaName) issues.push('Business schema is missing a name.');
    if (!schemaPhone) issues.push('Business schema is missing a telephone number.');
    if (!schemaAddress) issues.push('Business schema is missing an address.');
    if (schemaPhone && htmlPhones.size > 0 && !htmlPhones.has(schemaPhone)) {
      issues.push(
        `Phone number in schema (${schemaPhone}) does not match any phone number visible on the page.`
      );
    }
  }

  return {
    schemaName,
    schemaPhone,
    schemaAddress,
    htmlPhones: [...htmlPhones],
    consistent: issues.length === 0,
    issues,
  };
}

function normalizePhone(raw) {
  const digits = String(raw).replace(/\D/g, '');
  if (digits.length === 11 && digits.startsWith('1')) return digits.slice(1);
  return digits.length === 10 ? digits : digits || null;
}
