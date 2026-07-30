# audit — prospect visibility audit CLI

Generates a pre-outreach audit report for a law firm's website that shows how
invisible it is to modern search — Google's speed signals, schema markup, and
(the killer check) AI assistants with live web search — compared against one
competitor. Output is prospect-facing: every finding is phrased as business
impact, and the report ends with the "3 Fixable Gaps" that become the body of
outreach email #1.

## Usage

```bash
npm install

node audit.js --domain smithlaw.com --competitor joneslaw.com \
  --service "personal injury lawyer" --city "Plano, TX"
```

Writes `report.md`, `report.html`, `summary.json` to the current directory,
plus raw AI responses under `evidence/`.

### Batch mode

```bash
node audit.js --batch prospects.csv
```

CSV columns: `domain,competitor,service,city` (header row optional; quote
fields containing commas — see `prospects.example.csv`). Each prospect's
report is written to `reports/<domain>/`. One prospect failing never stops
the batch.

### All options

| Flag | Meaning |
|---|---|
| `--domain <d>` | prospect's domain |
| `--competitor <d>` | competitor's domain |
| `--service <s>` | service clients search for, e.g. `"personal injury lawyer"` |
| `--city <c>` | market, e.g. `"Plano, TX"` |
| `--name <n>` | prospect firm name (improves AI-mention matching) |
| `--competitor-name <n>` | competitor firm name (improves AI-mention matching) |
| `--batch <csv>` | run every row of a CSV |
| `--out <dir>` | override the output directory |

## Environment

| Variable | Used for |
|---|---|
| `PAGESPEED_API_KEY` | Google PageSpeed Insights (free key; works keyless at very low volume) |
| `ANTHROPIC_API_KEY` | AI visibility check (Claude + web search) |
| `AUDIT_DELAY_MS` | delay between site fetches (default `2000`) |
| `HTTPS_PROXY` | honored automatically for corporate/agent proxies |

Any check that can't run (missing key, unreachable site, quota) is marked
**"Not assessed"** in the report and the audit continues.

## Checks

1. **`checks/pagespeed.js`** — PSI mobile: performance score, LCP, CLS, INP,
   Core Web Vitals pass/fail (real-user field data preferred, lab fallback).
2. **`checks/schema.js`** — JSON-LD on homepage + up to 5 internal pages:
   LocalBusiness / Attorney / LegalService / FAQPage / Review-AggregateRating,
   plus NAP consistency (schema vs visible HTML).
3. **`checks/tech.js`** — HTTPS/cert, viewport meta, framework + version
   (WordPress theme detection), copyright year, `Last-Modified`,
   `sitemap.xml`, `robots.txt`.
4. **`checks/ai-visibility.js`** — asks Claude (`claude-sonnet-4-6`, web
   search enabled) 3 client-style queries; records which firms get named,
   whether target/competitor appears, and captures the exact sentence where
   the competitor is recommended. Raw responses saved to `evidence/`.
5. **`checks/content.js`** — homepage word count, FAQ sections,
   question-format H2/H3 headings (AEO), attorney bio pages (E-E-A-T).

All page fetches are sequential with a 2 s delay and a honest User-Agent.

## Scoring

Each area is scored 0–100 per side (details in `lib/scoring.js`):
Speed = PSI score; Mobile = viewport + CWV; Schema = 25 pts per schema
bucket; AI Visibility = % of queries where the firm is named; Content =
25 pts each for depth / FAQ / question headings / bios. The 3 Fixable Gaps
are the highest-severity findings where the prospect loses.

## Test

```bash
node test/run-fixtures.js
```

Runs the full pipeline against a stubbed network (weak prospect vs strong
competitor, canned PSI + Anthropic responses) and asserts on the scorecard,
gap selection, evidence files, and both report formats.
