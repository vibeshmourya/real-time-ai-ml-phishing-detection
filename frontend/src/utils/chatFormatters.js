/**
 * Pure formatting and mapping utilities for Ask Prahar chat messages,
 * markdown block/inline parsing, safety validation, web citations, and provider diagnostics.
 */

const MODEL_CITATION_ARTIFACT_REGEX = /\s*(?:【[^】]*†[^】]*】|\[\d+†source\])/g;

export function stripModelCitationArtifacts(text) {
  if (typeof text !== 'string') return '';
  return text
    .replace(MODEL_CITATION_ARTIFACT_REGEX, '')
    .replace(/\u202F|\u00A0/g, ' ')
    .trim();
}

export function isSafeHttpUrl(rawUrl) {
  if (typeof rawUrl !== 'string') return false;
  const trimmed = rawUrl.trim();
  if (!trimmed) return false;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:';
  } catch {
    return false;
  }
}

export function sanitizeCitations(rawCitations) {
  if (!Array.isArray(rawCitations)) return [];
  const seen = new Set();
  const safe = [];
  for (const item of rawCitations) {
    if (!item || !isSafeHttpUrl(item.url)) continue;
    const url = item.url.trim();
    if (seen.has(url)) continue;
    seen.add(url);
    safe.push({
      title: (item.title || item.domain || 'Verified Source').trim(),
      domain: (item.domain || '').trim(),
      url,
      summary: (item.summary || '').trim(),
      publishedDate: item.publishedDate || null
    });
  }
  return safe;
}

export function mapChatResponseToMessage(res, idPrefix = 'bot') {
  const safeCitations = sanitizeCitations(res?.citations);
  const rawReply = res?.reply || 'I am ready to help you with your cyber safety questions.';
  return {
    id: `${idPrefix}_${Date.now()}`,
    role: 'assistant',
    conversationId: res?.conversationId || null,
    content: stripModelCitationArtifacts(rawReply),
    timestamp: new Date().toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' }),
    isLiveAi: Boolean(res?.isLiveAi),
    provider: res?.provider || 'prahar_nlp',
    intent: res?.intent || null,
    confidence: res?.confidence ?? null,
    isOfflineFallback: Boolean(res?.isOfflineFallback),
    fallbackUsed: Boolean(res?.fallbackUsed || res?.isOfflineFallback || (typeof res?.provider === 'string' && res.provider.includes('fallback'))),
    fallbackReason: res?.fallbackReason || res?.offlineNotice || null,
    webSearchUsed: Boolean(res?.webSearchUsed),
    sourcesCount: typeof res?.sourcesCount === 'number' ? res.sourcesCount : safeCitations.length,
    citations: safeCitations,
    searchNotice: res?.searchNotice || null,
    actionChecklist: Array.isArray(res?.actionChecklist) ? res.actionChecklist : [],
    followUps: Array.isArray(res?.followUpSuggestions) ? res.followUpSuggestions : []
  };
}

export function formatProviderStatusBadge(serviceStatus) {
  if (!serviceStatus || serviceStatus.isOnline === false) {
    return {
      mode: 'offline',
      label: 'Offline',
      detail: 'Backend unreachable — offline safety guidance available',
      webSearchReady: false
    };
  }

  const groqConfigured = Boolean(serviceStatus.configured) && serviceStatus.provider !== 'none';
  const groqHealthy = groqConfigured && serviceStatus.status !== 'PROVIDER_ERROR';
  const tavilyReady = Boolean(serviceStatus.tavily?.configured)
    && serviceStatus.tavily?.status !== 'RATE_LIMITED'
    && serviceStatus.tavily?.status !== 'UNAUTHORIZED';

  if (groqHealthy) {
    return {
      mode: 'live',
      label: `AI: ${serviceStatus.provider || 'groq'}`,
      detail: tavilyReady
        ? `Live Groq reasoning + Tavily live search (${serviceStatus.model || 'active'})`
        : `Live Groq reasoning (${serviceStatus.model || 'active'})`,
      webSearchReady: tavilyReady
    };
  }

  if (groqConfigured && !groqHealthy) {
    return {
      mode: 'degraded',
      label: 'Fallback Active',
      detail: serviceStatus.lastError || 'External AI temporarily degraded — Prahar safety engine active',
      webSearchReady: tavilyReady
    };
  }

  return {
    mode: 'rules',
    label: 'Rule Safety Engine',
    detail: 'Operating with verified Prahar cybersecurity guidance',
    webSearchReady: tavilyReady
  };
}

function isTableRowLine(line) {
  const trimmed = line.trim();
  return trimmed.startsWith('|') && trimmed.endsWith('|') && trimmed.slice(1, -1).includes('|')
    || (trimmed.includes('|') && /^\s*\|?[^|\n]+\|[^|\n]+/.test(trimmed));
}

function isTableSeparatorLine(line) {
  const trimmed = line.trim().replace(/^\|/, '').replace(/\|$/, '');
  const cells = trimmed.split('|').map((c) => c.trim());
  return cells.length >= 2 && cells.every((c) => /^:?-{2,}:?$/.test(c));
}

function splitTableCells(line) {
  let trimmed = line.trim();
  if (trimmed.startsWith('|')) trimmed = trimmed.slice(1);
  if (trimmed.endsWith('|')) trimmed = trimmed.slice(0, -1);
  return trimmed.split('|').map((cell) => cell.trim());
}

/**
 * Parses assistant Markdown text into structured blocks (headings, blockquotes,
 * fenced code blocks, tables, ordered/unordered lists, blank spacing, paragraphs).
 */
export function parseMarkdownBlocks(text) {
  if (!text) return [];
  const lines = String(text).replace(/\r\n/g, '\n').split('\n');
  const blocks = [];

  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    const trimmed = line.trim();

    // 1. Fenced code block ```lang ... ```
    if (trimmed.startsWith('```')) {
      const language = trimmed.slice(3).trim() || null;
      const codeLines = [];
      i++;
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        codeLines.push(lines[i]);
        i++;
      }
      if (i < lines.length && lines[i].trim().startsWith('```')) {
        i++;
      }
      blocks.push({ type: 'codeblock', language, content: codeLines.join('\n') });
      continue;
    }

    // 2. Markdown table (header row + |---|---| separator + body rows)
    if (i + 1 < lines.length && isTableRowLine(trimmed) && isTableSeparatorLine(lines[i + 1])) {
      const headers = splitTableCells(trimmed);
      i += 2;
      const rows = [];
      while (i < lines.length && lines[i].trim() !== '' && lines[i].includes('|')) {
        const cells = splitTableCells(lines[i]);
        while (cells.length < headers.length) cells.push('');
        rows.push(cells.slice(0, headers.length));
        i++;
      }
      blocks.push({ type: 'table', headers, rows });
      continue;
    }

    // 3. Headings
    const headingMatch = trimmed.match(/^(#{1,4})\s+(.+)$/);
    if (headingMatch) {
      blocks.push({ type: 'heading', level: headingMatch[1].length, text: headingMatch[2] });
      i++;
      continue;
    }

    // 4. Horizontal rule
    if (/^(?:-{3,}|\*{3,}|_{3,})$/.test(trimmed)) {
      blocks.push({ type: 'hr' });
      i++;
      continue;
    }

    // 5. Blockquote
    if (trimmed.startsWith('> ')) {
      blocks.push({ type: 'blockquote', text: trimmed.slice(2) });
      i++;
      continue;
    }

    // 6. Unordered list item
    if (/^\s*[-*]\s+/.test(line)) {
      blocks.push({ type: 'bullet', text: line.replace(/^\s*[-*]\s+/, '') });
      i++;
      continue;
    }

    // 7. Ordered list item
    const numMatch = line.match(/^\s*(\d+)\.\s+(.*)$/);
    if (numMatch) {
      blocks.push({ type: 'numbered', number: numMatch[1], text: numMatch[2] });
      i++;
      continue;
    }

    // 8. Blank spacer
    if (trimmed === '') {
      blocks.push({ type: 'spacer' });
      i++;
      continue;
    }

    blocks.push({ type: 'paragraph', text: line });
    i++;
  }

  return blocks;
}
