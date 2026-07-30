// End-to-end pipeline test with a stubbed network.
// Simulates a weak prospect (weakfirm.com) vs a strong competitor
// (strongfirm.com), plus PageSpeed and Anthropic API responses, then runs
// the real runAudit() and asserts on the scorecard, gaps, and output files.
//
//   node test/run-fixtures.js

import assert from 'node:assert';
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';

process.env.AUDIT_DELAY_MS = '0';
process.env.ANTHROPIC_API_KEY = 'test-key';
process.env.PAGESPEED_API_KEY = 'test-key';

/* ---------------- fixtures ---------------- */

const STRONG_SCHEMA = {
  '@context': 'https://schema.org',
  '@graph': [
    {
      '@type': 'LegalService',
      name: 'Strong Firm Law Group',
      telephone: '+1-972-555-0100',
      address: {
        '@type': 'PostalAddress',
        streetAddress: '100 Main St',
        addressLocality: 'Plano',
        addressRegion: 'TX',
        postalCode: '75024',
      },
      aggregateRating: { '@type': 'AggregateRating', ratingValue: '4.9', reviewCount: '312' },
    },
    {
      '@type': 'FAQPage',
      mainEntity: [
        {
          '@type': 'Question',
          name: 'How much does a personal injury lawyer cost?',
          acceptedAnswer: { '@type': 'Answer', text: 'Nothing up front.' },
        },
      ],
    },
  ],
};

const weakHome = `<!DOCTYPE html><html><head>
  <title>Weak Firm</title>
  <meta name="generator" content="WordPress 5.8.2">
</head><body>
  <h1>Weak Firm Attorneys</h1>
  <p>We are a law firm. Call us at (214) 555-0123 for help with your case.</p>
  <h2>Our Services</h2><p>We handle many kinds of cases across Texas.</p>
  <a href="/contact">Contact</a> <a href="/about">About</a>
  <img src="/wp-content/themes/oldtheme2014/logo.png">
  <footer>&copy; 2019 Weak Firm. All rights reserved.</footer>
</body></html>`;

const weakSubpage = `<!DOCTYPE html><html><head><title>Page</title></head>
<body><p>Reach us at (214) 555-0123.</p></body></html>`;

const strongHome = `<!DOCTYPE html><html><head>
  <title>Strong Firm Law Group</title>
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <script type="application/ld+json">${JSON.stringify(STRONG_SCHEMA)}</script>
</head><body>
  <h1>Strong Firm Law Group — Plano Personal Injury Lawyers</h1>
  <p>${'Our attorneys have recovered millions of dollars for injured Texans and their families. '.repeat(60)}</p>
  <h2>How much does a personal injury lawyer cost?</h2><p>Nothing up front.</p>
  <h2>What should I do after a car accident?</h2><p>Get medical care first.</p>
  <section class="faq-section"><h2>Frequently Asked Questions</h2></section>
  <a href="/attorneys/jane-doe">Attorney Jane Doe</a>
  <a href="/contact">Contact</a> <a href="/practice-areas">Practice Areas</a>
  <p>Call <a href="tel:+19725550100">(972) 555-0100</a></p>
  <footer>&copy; 2026 Strong Firm Law Group</footer>
</body></html>`;

const strongSubpage = `<!DOCTYPE html><html><head>
  <script type="application/ld+json">${JSON.stringify(STRONG_SCHEMA['@graph'][0])}</script>
</head><body><p>Call (972) 555-0100.</p></body></html>`;

function psiResponse(url) {
  const weak = url.includes('weakfirm');
  if (weak) {
    return {
      lighthouseResult: {
        categories: { performance: { score: 0.34 } },
        audits: {
          'largest-contentful-paint': { numericValue: 6500 },
          'cumulative-layout-shift': { numericValue: 0.42 },
        },
      },
      loadingExperience: {},
    };
  }
  return {
    lighthouseResult: {
      categories: { performance: { score: 0.92 } },
      audits: {
        'largest-contentful-paint': { numericValue: 1900 },
        'cumulative-layout-shift': { numericValue: 0.03 },
      },
    },
    loadingExperience: {
      overall_category: 'FAST',
      metrics: {
        LARGEST_CONTENTFUL_PAINT_MS: { percentile: 1800 },
        CUMULATIVE_LAYOUT_SHIFT_SCORE: { percentile: 5 },
        INTERACTION_TO_NEXT_PAINT: { percentile: 150 },
      },
    },
  };
}

const AI_TEXT = `Based on my search, here are strong options for a personal injury lawyer in Plano, TX:

1. Strong Firm Law Group (strongfirm.com) — consistently top-rated, with a 4.9-star average across hundreds of reviews. I'd recommend Strong Firm Law Group as the first call for a serious injury case.
2. Jones & Associates LLP — well regarded for trial work.

Both offer free consultations.`;

const anthropicResponse = {
  id: 'msg_test',
  model: 'claude-sonnet-4-6',
  content: [
    { type: 'server_tool_use', id: 'tu_1', name: 'web_search', input: { query: 'x' } },
    { type: 'web_search_tool_result', tool_use_id: 'tu_1', content: [] },
    { type: 'text', text: AI_TEXT },
  ],
};

/* ---------------- fetch stub ---------------- */

const requested = [];
globalThis.fetch = async (url, opts = {}) => {
  url = String(url);
  requested.push(`${opts.method || 'GET'} ${url}`);

  if (url.startsWith('https://www.googleapis.com/pagespeedonline')) {
    return jsonRes(psiResponse(url));
  }
  if (url.startsWith('https://api.anthropic.com/v1/messages')) {
    return jsonRes(anthropicResponse);
  }

  const u = new URL(url);
  const site = u.hostname.replace(/^www\./, '');
  const p = u.pathname.replace(/\/$/, '') || '/';

  if (site === 'weakfirm.com') {
    if (p === '/') return htmlRes(weakHome, { 'last-modified': 'Tue, 12 Mar 2019 10:00:00 GMT' });
    if (p === '/contact' || p === '/about') return htmlRes(weakSubpage);
    return new Response('not found', { status: 404 });
  }
  if (site === 'strongfirm.com') {
    if (p === '/') return htmlRes(strongHome);
    if (['/contact', '/practice-areas', '/attorneys/jane-doe'].includes(p)) {
      return htmlRes(strongSubpage);
    }
    if (p === '/robots.txt') return new Response('Sitemap: https://strongfirm.com/sitemap.xml', { status: 200 });
    if (p === '/sitemap.xml') return new Response('<urlset/>', { status: 200 });
    return new Response('not found', { status: 404 });
  }
  return new Response('unknown host', { status: 502 });
};

function htmlRes(body, headers = {}) {
  return new Response(body, { status: 200, headers: { 'content-type': 'text/html', ...headers } });
}
function jsonRes(obj) {
  return new Response(JSON.stringify(obj), { status: 200, headers: { 'content-type': 'application/json' } });
}

/* ---------------- run ---------------- */

const { runAudit } = await import('../audit.js');
const { parseBatchCsv } = await import('../lib/csv.js');

const outDir = await fs.mkdtemp(path.join(os.tmpdir(), 'audit-test-'));
await runAudit(
  {
    domain: 'weakfirm.com',
    competitor: 'strongfirm.com',
    service: 'personal injury lawyer',
    city: 'Plano, TX',
    targetLabel: 'Weak Firm',
    competitorLabel: 'Strong Firm Law Group',
  },
  outDir
);

/* ---------------- assertions ---------------- */

const summary = JSON.parse(await fs.readFile(path.join(outDir, 'summary.json'), 'utf8'));
const md = await fs.readFile(path.join(outDir, 'report.md'), 'utf8');
const html = await fs.readFile(path.join(outDir, 'report.html'), 'utf8');

const sc = summary.scorecard;
assert.equal(sc.Speed.you, 34, 'weak PSI score');
assert.equal(sc.Speed.competitor, 92, 'strong PSI score');
assert.equal(sc.Mobile.you, 0, 'weak has no viewport + fails CWV');
assert.equal(sc.Mobile.competitor, 100, 'strong viewport + CWV pass');
assert.equal(sc.Schema.you, 0, 'weak has no schema');
assert.equal(sc.Schema.competitor, 100, 'strong has all four schema buckets');
assert.equal(sc['AI Visibility'].you, 0, 'weak never mentioned by AI');
assert.equal(sc['AI Visibility'].competitor, 100, 'strong mentioned in all 3');
assert.equal(sc['Content Structure'].you, 0, 'weak content thin');
assert.equal(sc['Content Structure'].competitor, 100, 'strong content complete');

// Check details
const t = summary.checks.target;
assert.equal(t.tech.framework, 'WordPress', 'framework detected');
assert.equal(t.tech.frameworkVersion, '5.8.2', 'WP version from generator');
assert.equal(t.tech.theme, 'oldtheme2014', 'theme detected');
assert.equal(t.tech.copyrightYear, 2019, 'stale copyright year');
assert.equal(t.tech.copyrightStale, true);
assert.equal(t.tech.sitemapXml, false);
assert.equal(t.tech.viewport.present, false);
assert.ok(t.schema.nap.issues.length > 0, 'weak NAP flagged');
assert.equal(t.pagespeed.metricSource, 'lab', 'weak falls back to lab metrics');
assert.equal(t.pagespeed.coreWebVitals.pass, false);

const c = summary.checks.competitor;
assert.equal(c.schema.found.localBusiness, true);
assert.equal(c.schema.found.faqPage, true);
assert.equal(c.schema.found.reviewOrRating, true);
assert.equal(c.schema.nap.consistent, true, 'strong NAP consistent (phone matches)');
assert.equal(c.tech.sitemapXml, true);
assert.ok(c.schema.pagesScanned.length > 1, 'internal pages followed');
assert.ok(c.content.wordCount >= 600, 'strong wordcount');
assert.equal(c.content.hasFaqSection, true);
assert.ok(c.content.questionHeadingCount >= 2, 'question headings detected');
assert.equal(c.content.hasBioPages, true);

// AI visibility
const ai = summary.checks.aiVisibility;
assert.equal(ai.assessed, true);
assert.equal(ai.targetMentionCount, 0);
assert.equal(ai.competitorMentionCount, 3);
assert.ok(ai.bestCompetitorQuote.includes('Strong Firm Law Group'), 'quote captured');
assert.ok(
  ai.queries[0].firmsNamed.some((n) => n.includes('Strong Firm Law Group')),
  'firm names extracted'
);
assert.ok(
  ai.queries[0].firmsNamed.some((n) => n.includes('Jones & Associates')),
  'other firms extracted'
);

// Evidence files
for (let i = 1; i <= 3; i++) {
  const raw = await fs.readFile(path.join(outDir, 'evidence', `query-${i}.json`), 'utf8');
  assert.ok(JSON.parse(raw).content, `evidence query-${i}.json is raw API response`);
  await fs.access(path.join(outDir, 'evidence', `query-${i}.txt`));
}

// Gaps: AI invisibility must be gap #1, phrased as business impact
assert.equal(summary.gaps.length, 3, 'exactly 3 gaps');
assert.equal(summary.gaps[0].title, 'Invisible to AI search');
assert.ok(
  summary.gaps[0].impact.includes(
    'When potential clients ask AI for a personal injury lawyer in Plano, TX, Strong Firm Law Group is recommended. Your firm is not mentioned.'
  ),
  'gap 1 uses the outreach phrasing'
);

// Reports
assert.ok(md.includes('| Speed | **34/100** | 92/100 |'), 'markdown scorecard row');
assert.ok(md.includes('## 3 Fixable Gaps'), 'gaps section in md');
assert.ok(html.includes('<td class="lose">34/100</td>'), 'html scorecard highlights loss');
assert.ok(html.includes('3 Fixable Gaps'), 'gaps section in html');
assert.ok(!/undefined|NaN|null\b/.test(md), 'no leaked placeholders in md');

// CSV parser
const jobs = parseBatchCsv(
  'domain,competitor,service,city\nweakfirm.com,strongfirm.com,"personal injury lawyer","Plano, TX"\n'
);
assert.deepEqual(jobs, [
  {
    domain: 'weakfirm.com',
    competitor: 'strongfirm.com',
    service: 'personal injury lawyer',
    city: 'Plano, TX',
  },
]);

console.log(`\nAll assertions passed. Output: ${outDir}`);
console.log(`Fetches made: ${requested.length}`);
