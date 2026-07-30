// Minimal CSV parser (quoted fields, commas inside quotes, CRLF).
// Expected columns: domain,competitor,service,city — header row optional.

export function parseBatchCsv(text) {
  const rows = parseCsv(text).filter((r) => r.some((cell) => cell.trim() !== ''));
  if (!rows.length) return [];

  let start = 0;
  const first = rows[0].map((c) => c.trim().toLowerCase());
  if (first[0] === 'domain') start = 1; // header row

  const jobs = [];
  for (let i = start; i < rows.length; i++) {
    const [domain, competitor, service, city] = rows[i].map((c) => c.trim());
    if (!domain || !competitor || !service || !city) {
      throw new Error(
        `CSV line ${i + 1}: expected 4 columns (domain,competitor,service,city), got: ${rows[i].join(',')}`
      );
    }
    jobs.push({ domain, competitor, service, city });
  }
  return jobs;
}

function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = '';
  let inQuotes = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          field += '"';
          i++;
        } else inQuotes = false;
      } else field += ch;
    } else if (ch === '"') inQuotes = true;
    else if (ch === ',') {
      row.push(field);
      field = '';
    } else if (ch === '\n' || ch === '\r') {
      if (ch === '\r' && text[i + 1] === '\n') i++;
      row.push(field);
      rows.push(row);
      row = [];
      field = '';
    } else field += ch;
  }
  if (field !== '' || row.length) {
    row.push(field);
    rows.push(row);
  }
  return rows;
}
