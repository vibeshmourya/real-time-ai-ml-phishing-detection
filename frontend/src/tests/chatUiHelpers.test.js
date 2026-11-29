import test from 'node:test';
import assert from 'node:assert/strict';
import {
  isSafeHttpUrl,
  sanitizeCitations,
  mapChatResponseToMessage,
  formatProviderStatusBadge,
  stripModelCitationArtifacts,
  parseMarkdownBlocks
} from '../utils/chatFormatters.js';

test('1. isSafeHttpUrl accepts HTTP(S) URLs and rejects unsafe schemes', () => {
  assert.equal(isSafeHttpUrl('https://www.cert-in.org.in/advisory'), true);
  assert.equal(isSafeHttpUrl('http://cybercrime.gov.in'), true);
  assert.equal(isSafeHttpUrl('javascript:alert(1)'), false);
  assert.equal(isSafeHttpUrl('data:text/html,<script>alert(1)</script>'), false);
  assert.equal(isSafeHttpUrl('file:///etc/passwd'), false);
  assert.equal(isSafeHttpUrl(''), false);
  assert.equal(isSafeHttpUrl(null), false);
});

test('2. sanitizeCitations filters unsafe URLs and removes duplicates', () => {
  const input = [
    {
      title: 'RBI Cyber Safety Notice',
      domain: 'rbi.org.in',
      url: 'https://www.rbi.org.in/notice',
      summary: 'Official circular.'
    },
    {
      title: 'Duplicate RBI',
      domain: 'rbi.org.in',
      url: 'https://www.rbi.org.in/notice',
      summary: 'Duplicate entry.'
    },
    {
      title: 'XSS Vector',
      domain: 'evil.example',
      url: 'javascript:alert(1)',
      summary: 'Malicious.'
    }
  ];

  const result = sanitizeCitations(input);
  assert.equal(result.length, 1);
  assert.equal(result[0].title, 'RBI Cyber Safety Notice');
  assert.equal(result[0].url, 'https://www.rbi.org.in/notice');
});

test('3. mapChatResponseToMessage preserves Groq, Tavily citations, fallback metadata, and multilingual text', () => {
  const backendDto = {
    conversationId: 42,
    reply: 'సైబర్ మోసం జరిగితే వెంటనే 1930 కు కాల్ చేయండి / ಸೈಬರ್ ವಂಚನೆಯಾದರೆ 1930 ಗೆ ಕರೆ ಮಾಡಿ.',
    isLiveAi: true,
    provider: 'groq',
    intent: 'UPI_FRAUD',
    confidence: 0.96,
    webSearchUsed: true,
    sourcesCount: 1,
    citations: [
      {
        title: 'NPCI UPI Safety',
        domain: 'npci.org.in',
        url: 'https://www.npci.org.in/safety',
        summary: 'Never enter UPI PIN to receive money.'
      }
    ],
    searchNotice: null,
    fallbackUsed: false,
    fallbackReason: null,
    followUpSuggestions: ['How do I complain at cybercrime.gov.in?'],
    actionChecklist: []
  };

  const msg = mapChatResponseToMessage(backendDto, 'bot');
  assert.equal(msg.conversationId, 42);
  assert.equal(msg.isLiveAi, true);
  assert.equal(msg.provider, 'groq');
  assert.equal(msg.webSearchUsed, true);
  assert.equal(msg.sourcesCount, 1);
  assert.equal(msg.citations.length, 1);
  assert.equal(msg.fallbackUsed, false);
  assert.ok(msg.content.includes('1930'));
});

test('4. mapChatResponseToMessage handles fallback transparency cleanly', () => {
  const fallbackDto = {
    reply: 'External AI rate limit reached. Dial 1930 for urgent fraud containment.',
    isLiveAi: false,
    provider: 'groq_fallback',
    webSearchUsed: false,
    sourcesCount: 0,
    citations: [],
    searchNotice: 'Live web search rate limit reached; answering from Prahar knowledge.',
    fallbackUsed: true,
    fallbackReason: 'External AI rate limit or daily quota was reached. Showing verified Prahar guidance.'
  };

  const msg = mapChatResponseToMessage(fallbackDto, 'bot');
  assert.equal(msg.isLiveAi, false);
  assert.equal(msg.fallbackUsed, true);
  assert.ok(msg.fallbackReason.includes('rate limit'));
  assert.ok(msg.searchNotice.includes('Live web search'));
  assert.equal(msg.citations.length, 0);
});

test('5. formatProviderStatusBadge derives live, degraded, rules, and offline states accurately', () => {
  assert.equal(formatProviderStatusBadge({ isOnline: false }).mode, 'offline');

  const liveBadge = formatProviderStatusBadge({
    isOnline: true,
    configured: true,
    provider: 'groq',
    model: 'llama-3.3-70b-versatile',
    status: 'PROVIDER_AVAILABLE',
    tavily: { configured: true, status: 'AVAILABLE' }
  });
  assert.equal(liveBadge.mode, 'live');
  assert.equal(liveBadge.label, 'AI: groq');
  assert.equal(liveBadge.webSearchReady, true);

  const degradedBadge = formatProviderStatusBadge({
    isOnline: true,
    configured: true,
    provider: 'groq',
    status: 'PROVIDER_ERROR',
    lastError: 'HTTP 429 rate limit',
    tavily: { configured: false, status: 'UNCONFIGURED' }
  });
  assert.equal(degradedBadge.mode, 'degraded');
  assert.equal(degradedBadge.label, 'Fallback Active');
  assert.equal(degradedBadge.webSearchReady, false);

  const rulesBadge = formatProviderStatusBadge({
    isOnline: true,
    configured: false,
    provider: 'none'
  });
  assert.equal(rulesBadge.mode, 'rules');
  assert.equal(rulesBadge.label, 'Rule Safety Engine');
});

test('6. stripModelCitationArtifacts removes unsupported source markers while preserving legitimate URLs and text', () => {
  const dirty = 'CERT-In issued advisory CISG-2026-02 【4†source】. Visit https://www.cert-in.org.in/ [Official Portal](https://www.cert-in.org.in/) [Note: Golden Hour].';
  const cleaned = stripModelCitationArtifacts(dirty);
  assert.ok(!cleaned.includes('†source'));
  assert.ok(cleaned.includes('CISG-2026-02.'));
  assert.ok(cleaned.includes('https://www.cert-in.org.in/'));
  assert.ok(cleaned.includes('[Official Portal](https://www.cert-in.org.in/)'));
  assert.ok(cleaned.includes('[Note: Golden Hour]'));
});

test('7. parseMarkdownBlocks parses tables, fenced code blocks, headings, and lists accurately', () => {
  const md = [
    '### Latest Advisories',
    '',
    '| ID | Focus | Link |',
    '| --- | --- | --- |',
    '| **CISG-2026-02** | *AI Exploitation* | https://www.cert-in.org.in/ |',
    '',
    '```java',
    'PreparedStatement stmt = conn.prepareStatement("SELECT 1");',
    '```',
    '',
    '1. Call 1930 immediately'
  ].join('\n');

  const blocks = parseMarkdownBlocks(md);
  const heading = blocks.find((b) => b.type === 'heading');
  const table = blocks.find((b) => b.type === 'table');
  const codeblock = blocks.find((b) => b.type === 'codeblock');
  const numbered = blocks.find((b) => b.type === 'numbered');

  assert.equal(heading.text, 'Latest Advisories');
  assert.deepEqual(table.headers, ['ID', 'Focus', 'Link']);
  assert.equal(table.rows.length, 1);
  assert.equal(table.rows[0][0], '**CISG-2026-02**');
  assert.equal(codeblock.language, 'java');
  assert.ok(codeblock.content.includes('PreparedStatement'));
  assert.equal(numbered.number, '1');
});
