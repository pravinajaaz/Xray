// Check 5: Content structure.
// Word count, FAQ sections, question-format H2/H3 headings (AEO signal),
// attorney bio pages (E-E-A-T signal).

import * as cheerio from 'cheerio';
import { fetchPage, baseUrl, normalizeDomain } from '../lib/fetcher.js';

const QUESTION_START =
  /^(who|what|when|where|why|how|can|could|do|does|did|is|are|was|were|will|should|would)\b/i;
const BIO_LINK_RE = /attorney|lawyer|our-team|our-people|team|staff|bio|profile|about-us\/[a-z]/i;

export async function checkContent(domain) {
  const home = await fetchPage(baseUrl(domain));
  if (!home.ok) {
    return {
      assessed: false,
      error: `could not fetch homepage (${home.error || `HTTP ${home.status}`})`,
    };
  }

  const $ = cheerio.load(home.body);
  $('script, style, noscript, svg').remove();

  const bodyText = $('body').text().replace(/\s+/g, ' ').trim();
  const wordCount = bodyText ? bodyText.split(' ').length : 0;

  // FAQ detection: headings/sections/anchors that look like an FAQ.
  const hasFaqSection =
    /\bfaqs?\b|frequently asked question/i.test(
      $('h1, h2, h3, h4, [class*="faq" i], [id*="faq" i]')
        .map((_, el) => `${$(el).attr('class') || ''} ${$(el).attr('id') || ''} ${$(el).text()}`)
        .get()
        .join(' ')
    );

  // AEO signal: H2/H3 headings phrased as questions.
  const headings = $('h2, h3')
    .map((_, el) => $(el).text().replace(/\s+/g, ' ').trim())
    .get()
    .filter(Boolean);
  const questionHeadings = headings.filter(
    (h) => h.endsWith('?') || QUESTION_START.test(h)
  );

  // E-E-A-T signal: links to attorney/author bio pages.
  const host = normalizeDomain(domain);
  const bioLinks = new Set();
  $('a[href]').each((_, el) => {
    const href = $(el).attr('href');
    let url;
    try {
      url = new URL(href, home.finalUrl);
    } catch {
      return;
    }
    if (normalizeDomain(url.hostname) !== host) return;
    const label = $(el).text().trim();
    if (BIO_LINK_RE.test(url.pathname) || /attorney|meet (our|the) (team|attorneys)/i.test(label)) {
      bioLinks.add(url.pathname);
    }
  });

  return {
    assessed: true,
    error: null,
    wordCount,
    hasFaqSection,
    headingCount: headings.length,
    questionHeadings,
    questionHeadingCount: questionHeadings.length,
    bioPages: [...bioLinks].slice(0, 10),
    hasBioPages: bioLinks.size > 0,
  };
}
