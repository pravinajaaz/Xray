// Turns raw check results into a 0-100 scorecard per area and picks the
// "3 Fixable Gaps" — the worst findings, phrased as business impact so the
// section can be pasted straight into outreach email #1.

export const AREAS = ['Speed', 'Mobile', 'Schema', 'AI Visibility', 'Content Structure'];

/** Score one site's results. Any area that couldn't be assessed is null. */
export function scoreSite(r) {
  const scores = {};

  scores.Speed = r.pagespeed?.assessed ? r.pagespeed.performanceScore : null;

  if (r.tech?.assessed) {
    let mobile = r.tech.viewport.present ? 50 : 0;
    if (r.pagespeed?.assessed && r.pagespeed.coreWebVitals.pass != null) {
      mobile += r.pagespeed.coreWebVitals.pass ? 50 : 0;
    } else {
      mobile = r.tech.viewport.present ? 100 : 0; // CWV unknown: judge on viewport alone
    }
    scores.Mobile = mobile;
  } else scores.Mobile = null;

  if (r.schema?.assessed) {
    const f = r.schema.found;
    scores.Schema =
      25 * [f.localBusiness, f.attorneyOrLegalService, f.faqPage, f.reviewOrRating].filter(Boolean)
        .length;
  } else scores.Schema = null;

  scores['AI Visibility'] = null;
  scores['Content Structure'] = r.content?.assessed
    ? 25 *
      [
        r.content.wordCount >= 600,
        r.content.hasFaqSection,
        r.content.questionHeadingCount > 0,
        r.content.hasBioPages,
      ].filter(Boolean).length
    : null;

  return scores;
}

/** AI visibility is scored from the shared query run, one score per side. */
export function scoreAi(ai) {
  if (!ai?.assessed || !ai.queriesRun) return { target: null, competitor: null };
  return {
    target: Math.round((ai.targetMentionCount / ai.queriesRun) * 100),
    competitor: Math.round((ai.competitorMentionCount / ai.queriesRun) * 100),
  };
}

/**
 * Build ranked gap candidates and return the top 3.
 * ctx: { service, city, competitorLabel, target, competitor, ai }
 */
export function pickGaps(ctx) {
  const { service, city, competitorLabel, target, competitor, ai } = ctx;
  const gaps = [];
  const add = (severity, title, impact) => gaps.push({ severity, title, impact });

  // --- AI visibility (the killer finding) ---
  if (ai?.assessed) {
    if (ai.targetMentionCount === 0 && ai.competitorMentionCount > 0) {
      add(
        100,
        'Invisible to AI search',
        `When potential clients ask AI for a ${service} in ${city}, ${competitorLabel} is recommended. Your firm is not mentioned.` +
          (ai.bestCompetitorQuote ? ` The AI's exact words: “${ai.bestCompetitorQuote}”` : '')
      );
    } else if (ai.targetMentionCount === 0) {
      add(
        85,
        'Invisible to AI search',
        `We asked AI assistants ${ai.queriesRun} different ways for a ${service} in ${city}. Your firm was never mentioned — every one of those potential clients was sent somewhere else.`
      );
    } else if (ai.targetMentionCount < ai.queriesRun) {
      add(
        55,
        'Inconsistent AI visibility',
        `Your firm appeared in only ${ai.targetMentionCount} of ${ai.queriesRun} AI answers for a ${service} in ${city}. The searches where you're missing are clients you never hear from.`
      );
    }
  }

  const t = target;
  const c = competitor;

  // --- Security / trust ---
  if (t.tech?.assessed && (!t.tech.https.certValid || t.tech.https.httpOnlyFallback)) {
    add(
      95,
      'Site is not secure',
      `Your website doesn't have a working secure connection. Browsers warn visitors “Not Secure” before they even see your firm — most leave immediately.`
    );
  }

  // --- Speed ---
  if (t.pagespeed?.assessed && t.pagespeed.performanceScore != null && t.pagespeed.performanceScore < 50) {
    const vs =
      c.pagespeed?.assessed && c.pagespeed.performanceScore != null
        ? ` ${competitorLabel} scores ${c.pagespeed.performanceScore}/100 on the same test.`
        : '';
    add(
      70,
      'Slow on mobile',
      `Google scores your mobile experience ${t.pagespeed.performanceScore}/100.${vs} Slow pages lose visitors before they read a word — and Google ranks them lower.`
    );
  } else if (t.pagespeed?.assessed && t.pagespeed.coreWebVitals.pass === false) {
    add(
      60,
      'Failing Core Web Vitals',
      `Your site fails Google's Core Web Vitals — the speed and stability standards Google uses when deciding who ranks. Failing them is a direct ranking penalty.`
    );
  }

  // --- Mobile ---
  if (t.tech?.assessed && !t.tech.viewport.present) {
    add(
      75,
      'Not mobile-ready',
      `Your site isn't set up for phones, where the majority of “${service} near me” searches happen. Visitors get a shrunken desktop page and pinch-zoom to read it.`
    );
  }

  // --- Schema ---
  if (t.schema?.assessed) {
    const f = t.schema.found;
    if (!f.localBusiness && !f.attorneyOrLegalService) {
      const vs = c.schema?.assessed && (c.schema.found.localBusiness || c.schema.found.attorneyOrLegalService)
        ? ` ${competitorLabel} has this in place.`
        : '';
      add(
        68,
        'No business schema markup',
        `Your site never tells Google or AI assistants, in the structured format they read, that you're a law firm in ${city}.${vs} You're relying on machines to guess.`
      );
    }
    if (!f.faqPage) {
      add(
        48,
        'No FAQ schema',
        `Question-and-answer markup is how firms get featured in Google's “People also ask” boxes and quoted by AI assistants. Your site has none.`
      );
    }
    if (!f.reviewOrRating) {
      add(
        45,
        'No review markup',
        `Star ratings in search results come from review schema. Your site doesn't publish any, so your results show no stars — even if your clients love you.`
      );
    }
    if (!t.schema.nap.consistent) {
      add(
        55,
        'Inconsistent business details',
        `Your name, address, and phone details are incomplete or inconsistent between your page and your site's structured data (${t.schema.nap.issues[0]}). Mismatched details make search engines trust your listing less — and rank it lower in local results.`
      );
    }
  }

  // --- Content ---
  if (t.content?.assessed) {
    if (t.content.wordCount < 600) {
      add(
        45,
        'Thin homepage content',
        `Your homepage has about ${t.content.wordCount} words. Search engines and AI assistants have almost nothing to quote when deciding whether to recommend you for “${service}”.`
      );
    }
    if (!t.content.hasFaqSection && t.content.questionHeadingCount === 0) {
      add(
        42,
        'No answers to client questions',
        `Clients now search by asking full questions. Your site doesn't answer any — no FAQ, no question-style headings — so the answers (and the client) come from someone else's site.`
      );
    }
    if (!t.content.hasBioPages) {
      add(
        40,
        'No attorney bio pages found',
        `Google and AI assistants weigh who is behind the advice. Without attorney bio pages, your site has no named experts to trust — a direct hit to credibility signals.`
      );
    }
  }

  // --- Freshness / housekeeping ---
  if (t.tech?.assessed) {
    if (t.tech.copyrightStale) {
      add(
        38,
        'Site looks abandoned',
        `Your footer still says © ${t.tech.copyrightYear}. To a potential client (and to Google), a site that hasn't been touched in years reads as a firm that might not be either.`
      );
    }
    if (!t.tech.sitemapXml) {
      add(
        35,
        'No sitemap',
        `Your site has no sitemap.xml, so search engines have to stumble across your pages instead of being handed a map. Pages they never find can never rank.`
      );
    }
    if (t.tech.framework === 'WordPress' && t.tech.frameworkVersion) {
      add(
        30,
        'WordPress version publicly exposed',
        `Your site announces it runs WordPress ${t.tech.frameworkVersion}. Advertising your exact software version is an open invitation to automated hacking tools.`
      );
    }
  }

  gaps.sort((a, b) => b.severity - a.severity);
  return gaps.slice(0, 3);
}
