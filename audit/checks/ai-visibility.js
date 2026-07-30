// Check 4: AI visibility — the killer check.
// Asks Claude (with web search) the questions a potential client would ask,
// then records which firms get named and whether the target or the
// competitor appears. Raw responses are saved as evidence.

import fs from 'node:fs/promises';
import path from 'node:path';
import { apiFetch, normalizeDomain, sleep } from '../lib/fetcher.js';

const ANTHROPIC_URL = 'https://api.anthropic.com/v1/messages';
const MODEL = 'claude-sonnet-4-6';

const FIRM_NAME_RE =
  /([A-Z][\w&'’.,-]*(?:\s+(?:[A-Z&][\w&'’.,-]*|of|and|the|for)){0,6}\s+(?:Law(?:\s+(?:Firm|Group|Office|Offices|Center|Centre))?|Attorneys?(?:\s+at\s+Law)?|Lawyers?|Legal(?:\s+Group|\s+Services)?|PLLC|LLP|LLC|P\.?C\.?|&\s+Associates))/g;

export function buildQueries(service, city) {
  return [
    `best ${service} in ${city}`,
    `who should I hire for ${service} in ${city}`,
    `${service} ${city} recommendations`,
  ];
}

/**
 * @param {object} opts { domain, competitor, service, city, targetName, competitorName, evidenceDir }
 */
export async function checkAiVisibility(opts) {
  const { domain, competitor, service, city, evidenceDir } = opts;
  if (!process.env.ANTHROPIC_API_KEY) {
    return { assessed: false, error: 'ANTHROPIC_API_KEY not set' };
  }

  await fs.mkdir(evidenceDir, { recursive: true });
  const queries = buildQueries(service, city);
  const results = [];
  let anySucceeded = false;

  for (let i = 0; i < queries.length; i++) {
    const query = queries[i];
    const res = await askClaude(query);
    const evidenceBase = path.join(evidenceDir, `query-${i + 1}`);

    if (res.raw != null) {
      await fs.writeFile(`${evidenceBase}.json`, JSON.stringify(res.raw, null, 2));
    }
    if (res.text) {
      await fs.writeFile(`${evidenceBase}.txt`, `QUERY: ${query}\n\n${res.text}\n`);
    }

    if (res.error) {
      results.push({ query, error: res.error, evidence: null });
    } else {
      anySucceeded = true;
      results.push({
        query,
        error: null,
        evidence: `${path.basename(evidenceDir)}/query-${i + 1}.txt`,
        firmsNamed: extractFirmNames(res.text),
        targetMentioned: mentions(res.text, domain, opts.targetName),
        competitorMentioned: mentions(res.text, competitor, opts.competitorName),
        competitorQuote: res.text
          ? findQuote(res.text, competitor, opts.competitorName)
          : null,
        responseText: res.text,
      });
    }
    if (i < queries.length - 1) await sleep(2000);
  }

  if (!anySucceeded) {
    return {
      assessed: false,
      error: `all AI queries failed (${results[0]?.error || 'unknown error'})`,
      queries: results,
    };
  }

  const ok = results.filter((r) => !r.error);
  return {
    assessed: true,
    error: null,
    queries: results,
    queriesRun: ok.length,
    targetMentionCount: ok.filter((r) => r.targetMentioned).length,
    competitorMentionCount: ok.filter((r) => r.competitorMentioned).length,
    bestCompetitorQuote: ok.map((r) => r.competitorQuote).find(Boolean) || null,
  };
}

async function askClaude(query) {
  const res = await apiFetch(
    ANTHROPIC_URL,
    {
      method: 'POST',
      headers: {
        'x-api-key': process.env.ANTHROPIC_API_KEY,
        'anthropic-version': '2023-06-01',
        'content-type': 'application/json',
      },
      body: JSON.stringify({
        model: MODEL,
        max_tokens: 2000,
        messages: [{ role: 'user', content: query }],
        tools: [{ type: 'web_search_20250305', name: 'web_search', max_uses: 3 }],
      }),
    },
    180_000
  );

  if (!res.ok || !res.json) {
    const detail = res.json?.error?.message || res.error || `HTTP ${res.status}`;
    return { error: detail, text: null, raw: res.json };
  }
  const text = (res.json.content || [])
    .filter((block) => block.type === 'text')
    .map((block) => block.text)
    .join('\n');
  return { error: null, text, raw: res.json };
}

/** Name variants worth searching for: the domain itself, its base, and a spaced form. */
function nameVariants(domain, explicitName) {
  const d = normalizeDomain(domain);
  const base = d.replace(/\.[a-z.]+$/, ''); // smithlaw.com -> smithlaw
  const variants = new Set([d, base]);
  // smithlaw -> "smith law", smith-law -> "smith law"
  variants.add(base.replace(/-/g, ' '));
  variants.add(base.replace(/(law(?:yers?|firm|group)?|legal|attorneys?|injury)$/i, ' $1').trim());
  if (explicitName) variants.add(explicitName.toLowerCase());
  return [...variants].filter((v) => v.length >= 4);
}

function mentions(text, domain, explicitName) {
  if (!text) return false;
  const haystack = text.toLowerCase();
  return nameVariants(domain, explicitName).some((v) => haystack.includes(v));
}

/** The exact sentence where the competitor is named — the screenshot moment. */
function findQuote(text, domain, explicitName) {
  const variants = nameVariants(domain, explicitName);
  const sentences = text.split(/(?<=[.!?])\s+|\n+/);
  for (const sentence of sentences) {
    const lower = sentence.toLowerCase();
    if (variants.some((v) => lower.includes(v))) {
      return sentence.trim().replace(/^[-*#\d.)\s]+/, '');
    }
  }
  return null;
}

function extractFirmNames(text) {
  if (!text) return [];
  const names = new Set();
  for (const m of text.matchAll(FIRM_NAME_RE)) {
    const name = m[1].trim();
    // Skip generic phrases the regex can over-match.
    if (/^(The|A|An|Best|Top|Local|Your|Their|These|Other|Most|Many|Some)\s/i.test(name) && name.split(/\s+/).length <= 2) continue;
    if (name.length > 60) continue;
    names.add(name);
  }
  return [...names];
}
