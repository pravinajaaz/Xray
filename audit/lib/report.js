// Builds the prospect-facing report (Markdown + HTML) and summary.json.
// Everything is phrased as business impact — no jargon on the page.

import { AREAS } from './scoring.js';

const NOT_ASSESSED = 'Not assessed';

export function buildViewModel(data) {
  const { job, target, competitor, ai, scorecard, gaps, generatedAt } = data;
  const you = job.targetLabel;
  const rival = job.competitorLabel;

  const scorecardRows = AREAS.map((area) => {
    const t = scorecard[area].you;
    const c = scorecard[area].competitor;
    return {
      area,
      you: scoreText(t),
      competitor: scoreText(c),
      youWins: t != null && c != null && t > c,
      competitorWins: t != null && c != null && c > t,
    };
  });

  return {
    title: `Website Visibility Audit — ${you}`,
    subtitle: `How ${job.domain} performs when clients search for a ${job.service} in ${job.city} — compared with ${rival} (${job.competitor})`,
    date: generatedAt.toISOString().slice(0, 10),
    bottomLine: bottomLine(job, ai, scorecard),
    scorecardRows,
    sections: [
      aiSection(job, ai),
      speedSection(job, target, competitor),
      mobileSection(job, target, competitor),
      schemaSection(job, target, competitor),
      contentSection(job, target, competitor),
      techSection(job, target),
    ],
    gaps,
    footer: `Generated ${generatedAt.toISOString().slice(0, 10)}. Raw data in summary.json; AI responses saved under the evidence folder.`,
  };
}

function scoreText(v) {
  return v == null ? NOT_ASSESSED : `${v}/100`;
}

function bottomLine(job, ai, scorecard) {
  if (ai?.assessed && ai.targetMentionCount === 0 && ai.competitorMentionCount > 0) {
    return (
      `We asked AI assistants — the way a growing share of clients now search — for a ${job.service} in ${job.city}. ` +
      `${job.competitorLabel} was recommended. Your firm was not mentioned once. ` +
      `The rest of this report shows why, and what it takes to fix it.`
    );
  }
  if (ai?.assessed && ai.targetMentionCount === 0) {
    return (
      `We asked AI assistants for a ${job.service} in ${job.city} three different ways. ` +
      `Your firm never came up. Every one of those potential clients was pointed somewhere else.`
    );
  }
  const losses = AREAS.filter(
    (a) => scorecard[a].you != null && scorecard[a].competitor != null && scorecard[a].competitor > scorecard[a].you
  );
  if (losses.length) {
    return `Across the five areas that decide who gets found by clients searching for a ${job.service} in ${job.city}, ${job.competitorLabel} currently beats your site on: ${losses.join(', ')}.`;
  }
  return `This report compares your website with ${job.competitorLabel} across the five areas that decide who gets found by clients searching for a ${job.service} in ${job.city}.`;
}

/* ---------- sections ---------- */

function aiSection(job, ai) {
  const s = { heading: 'When clients ask AI who to hire', paragraphs: [], bullets: [] };
  if (!ai?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${ai?.error || 'AI check unavailable'}.`);
    return s;
  }
  s.paragraphs.push(
    `We put ${ai.queriesRun} real client questions to an AI assistant with live web search — the same technology behind the AI answers in Google, Bing and ChatGPT.`
  );
  for (const q of ai.queries) {
    if (q.error) {
      s.bullets.push(`“${q.query}” — not assessed (${q.error}).`);
      continue;
    }
    const yours = q.targetMentioned ? 'your firm WAS mentioned' : 'your firm was NOT mentioned';
    const theirs = q.competitorMentioned
      ? `${job.competitorLabel} was recommended`
      : `${job.competitorLabel} was not mentioned either`;
    s.bullets.push(`“${q.query}” — ${yours}; ${theirs}.`);
  }
  if (ai.bestCompetitorQuote) {
    s.paragraphs.push(`The AI's exact words: “${ai.bestCompetitorQuote}”`);
  }
  const named = [...new Set(ai.queries.flatMap((q) => q.firmsNamed || []))];
  if (named.length) {
    s.paragraphs.push(`Firms the AI chose to name: ${named.join('; ')}.`);
  }
  s.paragraphs.push('Full AI responses are saved in the evidence folder alongside this report.');
  return s;
}

function speedSection(job, target, competitor) {
  const s = { heading: 'Speed: how long clients wait', paragraphs: [], bullets: [] };
  const t = target.pagespeed;
  const c = competitor.pagespeed;
  if (!t?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${t?.error || 'speed test unavailable'}.`);
    return s;
  }
  s.paragraphs.push(
    `Google's own mobile speed test scores your site ${t.performanceScore ?? '—'}/100` +
      (c?.assessed && c.performanceScore != null
        ? `; ${job.competitorLabel} scores ${c.performanceScore}/100.`
        : '.')
  );
  s.bullets.push(
    `Main content appears after ${fmtMs(t.lcpMs)} on your site` +
      (c?.assessed && c.lcpMs != null ? ` vs ${fmtMs(c.lcpMs)} for ${job.competitorLabel}` : '') +
      ` (Google's “good” bar: 2.5 s).`
  );
  if (t.cls != null) {
    s.bullets.push(
      `Layout stability: ${t.cls} — ${t.coreWebVitals.clsPass ? 'steady as it loads' : 'the page visibly jumps around while loading, which makes visitors misclick and leave'}.`
    );
  }
  if (t.inpMs != null) {
    s.bullets.push(
      `Response to taps and clicks: ${fmtMs(t.inpMs)} — ${t.coreWebVitals.inpPass ? 'fast' : 'noticeably laggy for real visitors'}.`
    );
  }
  s.bullets.push(
    t.coreWebVitals.pass
      ? `Your site passes Google's Core Web Vitals — the speed standard Google rewards in rankings.`
      : `Your site FAILS Google's Core Web Vitals — the speed standard Google uses when deciding who ranks. This is a direct ranking penalty.`
  );
  if (t.metricSource === 'lab') {
    s.paragraphs.push('Note: Google has too little real-visitor traffic data for this site, so lab measurements were used — itself a sign of low traffic.');
  }
  return s;
}

function mobileSection(job, target, competitor) {
  const s = { heading: 'Mobile readiness', paragraphs: [], bullets: [] };
  const t = target.tech;
  if (!t?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${t?.error || 'site could not be inspected'}.`);
    return s;
  }
  s.paragraphs.push('Most local “lawyer near me” searches happen on a phone.');
  s.bullets.push(
    t.viewport.present
      ? 'Your site is configured for phone screens.'
      : 'Your site is NOT configured for phone screens — mobile visitors get a shrunken desktop page.'
  );
  const c = competitor.tech;
  if (c?.assessed) {
    s.bullets.push(
      c.viewport.present
        ? `${job.competitorLabel}'s site is configured for phones.`
        : `${job.competitorLabel}'s site is not configured for phones either.`
    );
  }
  return s;
}

function schemaSection(job, target, competitor) {
  const s = { heading: 'What machines are told about your firm', paragraphs: [], bullets: [] };
  const t = target.schema;
  if (!t?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${t?.error || 'pages could not be read'}.`);
    return s;
  }
  s.paragraphs.push(
    `Search engines and AI assistants read a structured “business card” hidden in a site's code (schema markup). We checked ${t.pagesScanned.length} page(s) of your site` +
      (competitor.schema?.assessed ? ` and ${competitor.schema.pagesScanned.length} of ${job.competitorLabel}'s.` : '.')
  );
  const rows = [
    ['Identifies the business for local search', 'localBusiness'],
    ['Identifies it specifically as a law practice', 'attorneyOrLegalService'],
    ['Marks up client questions & answers (FAQ)', 'faqPage'],
    ['Publishes review / star-rating data', 'reviewOrRating'],
  ];
  for (const [label, key] of rows) {
    const yours = t.found[key] ? 'Yes' : 'MISSING';
    const theirs = competitor.schema?.assessed
      ? competitor.schema.found[key]
        ? 'Yes'
        : 'Missing'
      : '—';
    s.bullets.push(`${label}: you — ${yours}; ${job.competitorLabel} — ${theirs}.`);
  }
  if (!t.nap.consistent) {
    s.paragraphs.push(
      `Business-details problems found: ${t.nap.issues.join(' ')} Inconsistent name/address/phone details lower Google's confidence in a local listing.`
    );
  } else {
    s.paragraphs.push('Your name, address and phone details are consistent between the page and its structured data.');
  }
  return s;
}

function contentSection(job, target, competitor) {
  const s = { heading: 'Content: do you answer the questions clients ask?', paragraphs: [], bullets: [] };
  const t = target.content;
  if (!t?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${t?.error || 'homepage could not be read'}.`);
    return s;
  }
  const c = competitor.content;
  s.bullets.push(
    `Homepage depth: ${t.wordCount} words` +
      (c?.assessed ? ` (vs ${c.wordCount} for ${job.competitorLabel})` : '') +
      '. Thin pages give search engines and AI nothing to quote.'
  );
  s.bullets.push(
    t.hasFaqSection
      ? 'Your homepage has an FAQ section — good.'
      : 'No FAQ section found. Question-and-answer content is what AI assistants quote when recommending firms.'
  );
  s.bullets.push(
    t.questionHeadingCount > 0
      ? `${t.questionHeadingCount} heading(s) are phrased the way clients actually search (as questions) — good.`
      : 'None of your headings are phrased the way clients search (as questions), so your pages rarely match what people type or say.'
  );
  s.bullets.push(
    t.hasBioPages
      ? 'Attorney bio pages found — this tells Google and AI who stands behind the advice.'
      : 'No attorney bio pages found. Search engines now weigh who is behind a site; anonymous sites get recommended less.'
  );
  return s;
}

function techSection(job, target) {
  const s = { heading: 'Technical housekeeping', paragraphs: [], bullets: [] };
  const t = target.tech;
  if (!t?.assessed) {
    s.paragraphs.push(`${NOT_ASSESSED} — ${t?.error || 'site could not be inspected'}.`);
    return s;
  }
  s.bullets.push(
    t.https.certValid && !t.https.httpOnlyFallback
      ? 'Secure connection (HTTPS): working.'
      : 'Secure connection (HTTPS): NOT working — browsers warn visitors your site is “Not Secure”.'
  );
  if (t.framework) {
    s.bullets.push(
      `Built on ${t.framework}${t.frameworkVersion ? ` ${t.frameworkVersion} — publicly advertising the exact version is a security risk and a sign the site isn't maintained` : ''}.`
    );
  }
  if (t.copyrightYear != null) {
    s.bullets.push(
      t.copyrightStale
        ? `Footer copyright says ${t.copyrightYear} — the site is telling every visitor it hasn't been updated since.`
        : `Footer copyright is current (${t.copyrightYear}).`
    );
  }
  if (t.lastModified) s.bullets.push(`Server reports the page was last modified: ${t.lastModified}.`);
  s.bullets.push(
    t.sitemapXml
      ? 'Sitemap present — search engines get a map of your pages.'
      : 'No sitemap found — search engines have to stumble across your pages instead of being handed a map.'
  );
  s.bullets.push(t.robotsTxt ? 'robots.txt present.' : 'No robots.txt file found.');
  return s;
}

function fmtMs(ms) {
  if (ms == null) return '—';
  return ms >= 1000 ? `${(ms / 1000).toFixed(1)} s` : `${ms} ms`;
}

/* ---------- renderers ---------- */

export function renderMarkdown(vm, job) {
  const lines = [];
  lines.push(`# ${vm.title}`, '', `*${vm.subtitle}*`, '', `Prepared: ${vm.date}`, '');
  lines.push(`> ${vm.bottomLine}`, '');
  lines.push('## Scorecard: you vs. them', '');
  lines.push(`| | You | ${job.competitorLabel} |`);
  lines.push('|---|---|---|');
  for (const row of vm.scorecardRows) {
    const you = row.competitorWins ? `**${row.you}**` : row.you;
    lines.push(`| ${row.area} | ${you} | ${row.competitor} |`);
  }
  lines.push('');
  for (const s of vm.sections) {
    lines.push(`## ${s.heading}`, '');
    for (const p of s.paragraphs) lines.push(p, '');
    for (const b of s.bullets) lines.push(`- ${b}`);
    if (s.bullets.length) lines.push('');
  }
  lines.push('## 3 Fixable Gaps', '');
  lines.push('These are the three findings costing you the most clients right now — all fixable:', '');
  vm.gaps.forEach((g, i) => {
    lines.push(`### ${i + 1}. ${g.title}`, '', g.impact, '');
  });
  if (!vm.gaps.length) lines.push('No significant gaps identified.', '');
  lines.push('---', '', `*${vm.footer}*`, '');
  return lines.join('\n');
}

export function renderHtml(vm, job) {
  const esc = (s) =>
    String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  const rows = vm.scorecardRows
    .map(
      (r) => `<tr>
        <td>${esc(r.area)}</td>
        <td class="${r.youWins ? 'win' : r.competitorWins ? 'lose' : ''}">${esc(r.you)}</td>
        <td class="${r.competitorWins ? 'win' : ''}">${esc(r.competitor)}</td>
      </tr>`
    )
    .join('\n');

  const sections = vm.sections
    .map(
      (s) => `<section>
      <h2>${esc(s.heading)}</h2>
      ${s.paragraphs.map((p) => `<p>${esc(p)}</p>`).join('\n')}
      ${s.bullets.length ? `<ul>${s.bullets.map((b) => `<li>${esc(b)}</li>`).join('\n')}</ul>` : ''}
    </section>`
    )
    .join('\n');

  const gaps = vm.gaps
    .map(
      (g, i) => `<div class="gap">
        <h3>${i + 1}. ${esc(g.title)}</h3>
        <p>${esc(g.impact)}</p>
      </div>`
    )
    .join('\n');

  return `<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>${esc(vm.title)}</title>
<style>
  :root { --ink:#1a2332; --muted:#5a6572; --accent:#b3382c; --good:#1d7a46; --line:#e3e6ea; }
  * { box-sizing: border-box; }
  body { font-family: Georgia, 'Times New Roman', serif; color: var(--ink); margin: 0; background:#fff; }
  main { max-width: 780px; margin: 0 auto; padding: 48px 28px; }
  h1 { font-size: 1.9rem; margin: 0 0 6px; line-height: 1.2; }
  h2 { font-size: 1.25rem; margin: 2.2em 0 0.5em; border-bottom: 2px solid var(--line); padding-bottom: 6px; }
  h3 { font-size: 1.05rem; margin: 1.2em 0 0.3em; }
  .subtitle { color: var(--muted); font-style: italic; margin: 0 0 4px; }
  .date { color: var(--muted); font-size: 0.85rem; }
  blockquote { border-left: 4px solid var(--accent); margin: 1.5em 0; padding: 10px 18px; background: #faf6f5; font-size: 1.05rem; }
  table { border-collapse: collapse; width: 100%; margin: 1em 0; font-family: Helvetica, Arial, sans-serif; font-size: 0.95rem; }
  th, td { border: 1px solid var(--line); padding: 9px 12px; text-align: left; }
  th { background: #f4f5f7; }
  td.win { color: var(--good); font-weight: bold; }
  td.lose { color: var(--accent); font-weight: bold; }
  ul { padding-left: 1.2em; } li { margin: 0.35em 0; }
  .gap { border: 1px solid var(--line); border-left: 5px solid var(--accent); padding: 4px 16px; margin: 12px 0; background: #fcfbfa; }
  footer { margin-top: 3em; color: var(--muted); font-size: 0.8rem; border-top: 1px solid var(--line); padding-top: 12px; }
  @media print { main { padding: 0; } section { break-inside: avoid; } .gap { break-inside: avoid; } }
</style>
</head>
<body>
<main>
  <h1>${esc(vm.title)}</h1>
  <p class="subtitle">${esc(vm.subtitle)}</p>
  <p class="date">Prepared: ${esc(vm.date)}</p>
  <blockquote>${esc(vm.bottomLine)}</blockquote>
  <h2>Scorecard: you vs. them</h2>
  <table>
    <thead><tr><th></th><th>You</th><th>${esc(job.competitorLabel)}</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>
  ${sections}
  <h2>3 Fixable Gaps</h2>
  <p>These are the three findings costing you the most clients right now — all fixable:</p>
  ${gaps || '<p>No significant gaps identified.</p>'}
  <footer>${esc(vm.footer)}</footer>
</main>
</body>
</html>
`;
}
