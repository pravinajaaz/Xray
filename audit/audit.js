#!/usr/bin/env node
// Prospect audit CLI: generates a pre-outreach audit report showing how a
// law firm's website performs — against one competitor — in modern search.
//
//   node audit.js --domain smithlaw.com --competitor joneslaw.com \
//     --service "personal injury lawyer" --city "Plano, TX"
//
//   node audit.js --batch prospects.csv        # domain,competitor,service,city

import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { Command } from 'commander';

import { normalizeDomain } from './lib/fetcher.js';
import { checkPagespeed } from './checks/pagespeed.js';
import { checkSchema } from './checks/schema.js';
import { checkTech } from './checks/tech.js';
import { checkAiVisibility } from './checks/ai-visibility.js';
import { checkContent } from './checks/content.js';
import { scoreSite, scoreAi, pickGaps, AREAS } from './lib/scoring.js';
import { buildViewModel, renderMarkdown, renderHtml } from './lib/report.js';
import { parseBatchCsv } from './lib/csv.js';

const projectRoot = path.dirname(fileURLToPath(import.meta.url));

const isMain =
  process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;

const program = new Command();
program
  .name('audit')
  .description("Pre-outreach visibility audit for a law firm's website, vs one competitor.")
  .option('--domain <domain>', "prospect's domain, e.g. smithlaw.com")
  .option('--competitor <domain>', "competitor's domain, e.g. joneslaw.com")
  .option('--service <service>', 'service clients search for, e.g. "personal injury lawyer"')
  .option('--city <city>', 'city/market, e.g. "Plano, TX"')
  .option('--name <name>', "prospect firm's name (improves AI-mention matching)")
  .option('--competitor-name <name>', "competitor firm's name (improves AI-mention matching)")
  .option('--batch <csv>', 'CSV of domain,competitor,service,city; writes each report to reports/<domain>/')
  .option('--out <dir>', 'output directory (default: cwd for single runs, reports/<domain>/ for batch)');

if (isMain) {
  program.parse();
  const opts = program.opts();
  try {
    if (opts.batch) {
      await runBatch(opts);
    } else {
      for (const flag of ['domain', 'competitor', 'service', 'city']) {
        if (!opts[flag]) program.error(`missing required option --${flag} (or use --batch <csv>)`);
      }
      const outDir = opts.out ? path.resolve(opts.out) : process.cwd();
      await runAudit(jobFromOpts(opts), outDir);
    }
  } catch (err) {
    console.error(`fatal: ${err.message}`);
    process.exit(1);
  }
}

export function jobFromOpts(o) {
  return {
    domain: normalizeDomain(o.domain),
    competitor: normalizeDomain(o.competitor),
    service: o.service,
    city: o.city,
    targetLabel: o.name || normalizeDomain(o.domain),
    competitorLabel: o.competitorName || normalizeDomain(o.competitor),
  };
}

async function runBatch(o) {
  const csvPath = path.resolve(o.batch);
  const jobs = parseBatchCsv(await fs.readFile(csvPath, 'utf8'));
  if (!jobs.length) throw new Error(`no jobs found in ${csvPath}`);
  console.log(`Batch: ${jobs.length} prospect(s) from ${csvPath}\n`);

  const failures = [];
  for (let i = 0; i < jobs.length; i++) {
    const job = jobFromOpts(jobs[i]);
    const outDir = path.join(o.out ? path.resolve(o.out) : path.join(projectRoot, 'reports'), job.domain);
    console.log(`\n=== [${i + 1}/${jobs.length}] ${job.domain} vs ${job.competitor} ===`);
    try {
      await runAudit(job, outDir);
    } catch (err) {
      failures.push({ domain: job.domain, error: err.message });
      console.error(`  FAILED: ${err.message} — continuing with next prospect`);
    }
  }
  if (failures.length) {
    console.error(`\n${failures.length} audit(s) failed: ${failures.map((f) => f.domain).join(', ')}`);
    process.exitCode = 1;
  } else {
    console.log(`\nAll ${jobs.length} audits complete.`);
  }
}

export async function runAudit(job, outDir) {
  const generatedAt = new Date();
  await fs.mkdir(outDir, { recursive: true });
  const evidenceDir = path.join(outDir, 'evidence');

  console.log(`Auditing ${job.domain} vs ${job.competitor} (“${job.service}” in ${job.city})`);
  console.log(`Output: ${outDir}`);

  const target = {};
  const competitor = {};

  // Checks run sequentially — every site fetch is rate-limited to one
  // request per 2 s, and each check degrades to "not assessed" on failure.
  step('PageSpeed Insights (mobile) — your site');
  target.pagespeed = await checkPagespeed(job.domain);
  report(target.pagespeed);
  step('PageSpeed Insights (mobile) — competitor');
  competitor.pagespeed = await checkPagespeed(job.competitor);
  report(competitor.pagespeed);

  step('Schema markup — your site');
  target.schema = await checkSchema(job.domain);
  report(target.schema);
  step('Schema markup — competitor');
  competitor.schema = await checkSchema(job.competitor);
  report(competitor.schema);

  step('Technical fingerprint — your site');
  target.tech = await checkTech(job.domain, { currentYear: generatedAt.getFullYear() });
  report(target.tech);
  step('Technical fingerprint — competitor');
  competitor.tech = await checkTech(job.competitor, { currentYear: generatedAt.getFullYear() });
  report(competitor.tech);

  step('AI visibility (3 queries via Claude + web search)');
  const ai = await checkAiVisibility({
    domain: job.domain,
    competitor: job.competitor,
    service: job.service,
    city: job.city,
    targetName: job.targetLabel !== job.domain ? job.targetLabel : null,
    competitorName: job.competitorLabel !== job.competitor ? job.competitorLabel : null,
    evidenceDir,
  });
  report(ai);

  step('Content structure — your site');
  target.content = await checkContent(job.domain);
  report(target.content);
  step('Content structure — competitor');
  competitor.content = await checkContent(job.competitor);
  report(competitor.content);

  // Scores + gaps.
  const targetScores = scoreSite(target);
  const competitorScores = scoreSite(competitor);
  const aiScores = scoreAi(ai);
  targetScores['AI Visibility'] = aiScores.target;
  competitorScores['AI Visibility'] = aiScores.competitor;

  const scorecard = {};
  for (const area of AREAS) {
    scorecard[area] = { you: targetScores[area], competitor: competitorScores[area] };
  }

  const gaps = pickGaps({
    service: job.service,
    city: job.city,
    competitorLabel: job.competitorLabel,
    target,
    competitor,
    ai,
  });

  // Render + write.
  const vm = buildViewModel({ job, target, competitor, ai, scorecard, gaps, generatedAt });
  const summary = {
    generatedAt: generatedAt.toISOString(),
    input: job,
    scorecard,
    gaps,
    checks: {
      target: { ...target, ai: undefined },
      competitor: { ...competitor },
      aiVisibility: ai ? { ...ai, queries: ai.queries?.map(stripResponseText) } : ai,
    },
  };

  await fs.writeFile(path.join(outDir, 'report.md'), renderMarkdown(vm, job));
  await fs.writeFile(path.join(outDir, 'report.html'), renderHtml(vm, job));
  await fs.writeFile(path.join(outDir, 'summary.json'), JSON.stringify(summary, null, 2));

  console.log('\nDone:');
  console.log(`  ${path.join(outDir, 'report.md')}`);
  console.log(`  ${path.join(outDir, 'report.html')}`);
  console.log(`  ${path.join(outDir, 'summary.json')}`);
  if (ai?.assessed) console.log(`  ${evidenceDir}/ (raw AI responses)`);
}

function stripResponseText(q) {
  // Full text lives in evidence/*.txt; keep summary.json compact.
  const { responseText, ...rest } = q;
  return rest;
}

function step(label) {
  console.log(`\n→ ${label}`);
}

function report(result) {
  if (!result) return;
  console.log(result.assessed ? '  ok' : `  not assessed: ${result.error}`);
}
