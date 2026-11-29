import React, { useState } from 'react';
import {
  Globe,
  ExternalLink,
  ChevronDown,
  ChevronUp,
  AlertTriangle,
  Info,
  WifiOff,
  Sparkles,
  ShieldCheck
} from 'lucide-react';
import {
  isSafeHttpUrl,
  formatProviderStatusBadge,
  parseMarkdownBlocks,
  stripModelCitationArtifacts
} from '../utils/chatFormatters';

/**
 * Shared provider pill for ChatAssistantPage and PraharChatbot headers.
 */
export function ProviderStatusBadge({ serviceStatus, compact = false }) {
  const badge = formatProviderStatusBadge(serviceStatus);

  const badgeStyle =
    badge.mode === 'offline'
      ? compact
        ? 'bg-red-500/20 text-red-300 border-red-500/30'
        : 'bg-red-100 dark:bg-red-950/80 text-red-700 dark:text-red-300 border-red-300 dark:border-red-800'
      : badge.mode === 'live'
      ? compact
        ? 'bg-emerald-500/20 text-emerald-200 border-emerald-400/30'
        : 'bg-emerald-100 dark:bg-emerald-950/80 text-emerald-800 dark:text-emerald-300 border-emerald-300 dark:border-emerald-800'
      : badge.mode === 'degraded'
      ? compact
        ? 'bg-amber-500/20 text-amber-200 border-amber-400/30'
        : 'bg-amber-100 dark:bg-amber-950/80 text-amber-800 dark:text-amber-300 border-amber-300 dark:border-amber-800'
      : compact
      ? 'bg-blue-500/20 text-blue-300 border-blue-400/30'
      : 'bg-blue-100 dark:bg-blue-950/80 text-blue-700 dark:text-blue-300 border-blue-300 dark:border-blue-800';

  return (
    <div className="flex items-center gap-1.5 flex-wrap">
      <span
        className={`${compact ? 'text-[10px] px-2 py-0.5' : 'text-[11px] px-2.5 py-0.5 font-semibold'} rounded-full border font-medium inline-flex items-center gap-1 ${badgeStyle}`}
        title={badge.detail}
      >
        {badge.mode === 'offline' && <WifiOff className="w-2.5 h-2.5" />}
        {badge.mode === 'live' && <Sparkles className="w-2.5 h-2.5" />}
        {badge.mode === 'degraded' && <AlertTriangle className="w-2.5 h-2.5" />}
        {badge.mode === 'rules' && <ShieldCheck className="w-2.5 h-2.5" />}
        <span>{badge.label}</span>
      </span>

      {badge.webSearchReady && (
        <span
          className={`${compact ? 'text-[9px] px-1.5 py-0.5 bg-sky-500/20 text-sky-200 border-sky-400/30' : 'text-[10px] px-2 py-0.5 bg-sky-100 dark:bg-sky-950/80 text-sky-800 dark:text-sky-300 border-sky-300 dark:border-sky-800 font-semibold'} rounded-full border inline-flex items-center gap-1`}
          title="Tavily live web search enabled for current cyber advisories"
        >
          <Globe className="w-2.5 h-2.5" />
          <span>Web Search</span>
        </span>
      )}
    </div>
  );
}

/**
 * Compact per-message badges for live web grounding, search notices, and fallback transparency.
 */
export function MessageStatusBadges({ msg }) {
  if (!msg || msg.role !== 'assistant' || msg.id === 'welcome') {
    return null;
  }

  const showWebBadge = msg.webSearchUsed;
  const showFallbackNotice = !msg.isOfflineFallback && msg.fallbackUsed && msg.fallbackReason;
  const showSearchNotice = Boolean(msg.searchNotice);

  if (!showWebBadge && !showFallbackNotice && !showSearchNotice) {
    return null;
  }

  return (
    <div className="mb-2 space-y-1.5">
      <div className="flex flex-wrap items-center gap-1.5">
        {showWebBadge && (
          <span className="px-2 py-0.5 rounded-full bg-sky-50 dark:bg-sky-950/60 border border-sky-200 dark:border-sky-800 text-sky-700 dark:text-sky-300 text-[10px] font-semibold inline-flex items-center gap-1">
            <Globe className="w-3 h-3" />
            <span>
              Web-grounded{msg.sourcesCount > 0 ? ` (${msg.sourcesCount} source${msg.sourcesCount === 1 ? '' : 's'})` : ''}
            </span>
          </span>
        )}
        {!msg.isOfflineFallback && msg.fallbackUsed && (
          <span className="px-2 py-0.5 rounded-full bg-amber-50 dark:bg-amber-950/60 border border-amber-200 dark:border-amber-800 text-amber-800 dark:text-amber-200 text-[10px] font-semibold inline-flex items-center gap-1">
            <AlertTriangle className="w-3 h-3" />
            <span>Fallback Guidance</span>
          </span>
        )}
      </div>

      {showFallbackNotice && (
        <div className="px-2.5 py-1.5 rounded-lg bg-amber-50/70 dark:bg-amber-950/30 border border-amber-200 dark:border-amber-800/70 text-[11px] text-amber-800 dark:text-amber-200 flex items-start gap-1.5">
          <AlertTriangle className="w-3.5 h-3.5 shrink-0 mt-0.5" />
          <span>{msg.fallbackReason}</span>
        </div>
      )}

      {showSearchNotice && (
        <div className="px-2.5 py-1.5 rounded-lg bg-slate-100/80 dark:bg-slate-800/70 border border-slate-200 dark:border-slate-700 text-[11px] text-slate-600 dark:text-slate-300 flex items-start gap-1.5">
          <Info className="w-3.5 h-3.5 shrink-0 mt-0.5 text-slate-500" />
          <span>{msg.searchNotice}</span>
        </div>
      )}
    </div>
  );
}

/**
 * Expandable verified web citations panel from Tavily search results.
 */
export function CitationSourcesPanel({ citations }) {
  const [expanded, setExpanded] = useState(false);

  if (!Array.isArray(citations) || citations.length === 0) {
    return null;
  }

  return (
    <div className="mt-2.5 pt-2 border-t border-slate-200/80 dark:border-slate-800">
      <button
        type="button"
        onClick={() => setExpanded((prev) => !prev)}
        className="w-full flex items-center justify-between text-[11px] font-semibold text-sky-700 dark:text-sky-300 hover:text-sky-900 dark:hover:text-sky-200 transition-colors py-1"
      >
        <span className="inline-flex items-center gap-1.5">
          <Globe className="w-3.5 h-3.5" />
          <span>Verified Web Sources ({citations.length})</span>
        </span>
        {expanded ? <ChevronUp className="w-3.5 h-3.5" /> : <ChevronDown className="w-3.5 h-3.5" />}
      </button>

      {expanded && (
        <div className="mt-1.5 space-y-1.5">
          {citations.map((src, idx) => (
            <a
              key={`${src.url}_${idx}`}
              href={src.url}
              target="_blank"
              rel="noopener noreferrer"
              className="block p-2 rounded-xl bg-slate-50 dark:bg-slate-900/70 hover:bg-sky-50/70 dark:hover:bg-sky-950/30 border border-slate-200 dark:border-slate-800 transition-colors"
            >
              <div className="flex items-start justify-between gap-2">
                <span className="text-[11px] font-semibold text-slate-800 dark:text-slate-100 line-clamp-1">
                  {src.title}
                </span>
                <ExternalLink className="w-3 h-3 text-slate-400 shrink-0 mt-0.5" />
              </div>
              {src.domain && (
                <div className="text-[10px] font-mono text-sky-700 dark:text-sky-400 mt-0.5">
                  {src.domain}
                </div>
              )}
              {src.summary && (
                <p className="text-[11px] text-slate-600 dark:text-slate-300 mt-1 leading-snug line-clamp-2">
                  {src.summary}
                </p>
              )}
            </a>
          ))}
        </div>
      )}
    </div>
  );
}

/**
 * Safe Markdown renderer supporting headings, tables, fenced code blocks, blockquotes,
 * ordered/unordered lists, bold, italics, inline code, and verified HTTP(S) links.
 */
export function renderFormattedMarkdown(text) {
  if (!text) return null;
  const cleanedText = stripModelCitationArtifacts(String(text));
  const blocks = parseMarkdownBlocks(cleanedText);

  return blocks.map((block, idx) => {
    switch (block.type) {
      case 'codeblock':
        return (
          <div key={idx} className="my-2 rounded-xl overflow-hidden border border-slate-200 dark:border-slate-700 bg-slate-900 text-slate-100">
            {block.language && (
              <div className="px-3 py-1 bg-slate-800 text-[10px] font-mono uppercase tracking-wider text-slate-300 border-b border-slate-700">
                {block.language}
              </div>
            )}
            <pre className="p-3 overflow-x-auto text-[11px] font-mono leading-relaxed">
              <code>{block.content}</code>
            </pre>
          </div>
        );

      case 'table':
        return (
          <div key={idx} className="my-2.5 overflow-x-auto rounded-xl border border-slate-200 dark:border-slate-700">
            <table className="w-full text-left border-collapse text-[11px] sm:text-xs">
              <thead className="bg-slate-100 dark:bg-slate-800/90 text-slate-800 dark:text-slate-100">
                <tr>
                  {block.headers.map((header, hIdx) => (
                    <th key={hIdx} className="px-2.5 py-2 font-bold border-b border-slate-200 dark:border-slate-700">
                      {parseInlineMarkdown(header)}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-200 dark:divide-slate-800 bg-white dark:bg-dark-900">
                {block.rows.map((row, rIdx) => (
                  <tr key={rIdx} className="hover:bg-slate-50/70 dark:hover:bg-slate-800/40">
                    {row.map((cell, cIdx) => (
                      <td key={cIdx} className="px-2.5 py-1.5 align-top text-slate-700 dark:text-slate-200">
                        {parseInlineMarkdown(cell)}
                      </td>
                    ))}
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        );

      case 'heading': {
        const sizeClass =
          block.level <= 2
            ? 'text-sm mt-2 mb-1'
            : 'text-[13px] mt-1.5 mb-1';
        return (
          <h4 key={idx} className={`font-bold text-slate-900 dark:text-white ${sizeClass}`}>
            {parseInlineMarkdown(block.text)}
          </h4>
        );
      }

      case 'hr':
        return <hr key={idx} className="my-2 border-slate-200 dark:border-slate-800" />;

      case 'blockquote':
        return (
          <div
            key={idx}
            className="pl-2.5 py-1 my-1 border-l-2 border-amber-400 dark:border-amber-600 bg-amber-50/50 dark:bg-amber-950/20 text-[11px] text-slate-700 dark:text-slate-200 rounded-r"
          >
            {parseInlineMarkdown(block.text)}
          </div>
        );

      case 'bullet':
        return (
          <div key={idx} className="flex items-start gap-1.5 my-0.5">
            <span className="text-blue-600 dark:text-blue-400 font-bold shrink-0">•</span>
            <span>{parseInlineMarkdown(block.text)}</span>
          </div>
        );

      case 'numbered':
        return (
          <div key={idx} className="flex items-start gap-1.5 my-0.5">
            <span className="font-bold text-slate-500 shrink-0">{block.number}.</span>
            <span>{parseInlineMarkdown(block.text)}</span>
          </div>
        );

      case 'spacer':
        return <div key={idx} className="h-1.5" />;

      default:
        return <div key={idx}>{parseInlineMarkdown(block.text)}</div>;
    }
  });
}

function parseInlineMarkdown(str) {
  const parts = [];
  let remaining = String(str);
  let key = 0;

  while (remaining.length > 0) {
    const boldMatch = remaining.match(/\*\*(.+?)\*\*/);
    const italicMatch = remaining.match(/(?<!\*)\*([^*\n]+?)\*(?!\*)/);
    const codeMatch = remaining.match(/`([^`]+)`/);
    const linkMatch = remaining.match(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/);
    const bareUrlMatch = remaining.match(/(?<![(\w])https?:\/\/[^\s<>"'`)\]]+/);

    const candidates = [
      boldMatch ? { type: 'bold', match: boldMatch } : null,
      italicMatch ? { type: 'italic', match: italicMatch } : null,
      codeMatch ? { type: 'code', match: codeMatch } : null,
      linkMatch ? { type: 'link', match: linkMatch } : null,
      bareUrlMatch ? { type: 'bareUrl', match: bareUrlMatch } : null
    ].filter(Boolean);

    if (candidates.length === 0) {
      parts.push(<span key={key++}>{remaining}</span>);
      break;
    }

    candidates.sort((a, b) => a.match.index - b.match.index);
    const earliest = candidates[0];
    const idx = earliest.match.index;

    if (idx > 0) {
      parts.push(<span key={key++}>{remaining.substring(0, idx)}</span>);
    }

    if (earliest.type === 'bold') {
      parts.push(
        <strong key={key++} className="font-bold">
          {earliest.match[1]}
        </strong>
      );
      remaining = remaining.substring(idx + earliest.match[0].length);
    } else if (earliest.type === 'italic') {
      parts.push(
        <em key={key++} className="italic">
          {earliest.match[1]}
        </em>
      );
      remaining = remaining.substring(idx + earliest.match[0].length);
    } else if (earliest.type === 'code') {
      parts.push(
        <code
          key={key++}
          className="px-1 py-0.5 rounded bg-slate-100 dark:bg-slate-800 font-mono text-[11px] text-blue-700 dark:text-blue-300"
        >
          {earliest.match[1]}
        </code>
      );
      remaining = remaining.substring(idx + earliest.match[0].length);
    } else if (earliest.type === 'link') {
      const label = earliest.match[1];
      const href = earliest.match[2];
      if (isSafeHttpUrl(href)) {
        parts.push(
          <a
            key={key++}
            href={href}
            target="_blank"
            rel="noopener noreferrer"
            className="text-blue-600 dark:text-blue-400 underline hover:text-blue-800 dark:hover:text-blue-300 break-all"
          >
            {label}
          </a>
        );
      } else {
        parts.push(<span key={key++}>{label}</span>);
      }
      remaining = remaining.substring(idx + earliest.match[0].length);
    } else if (earliest.type === 'bareUrl') {
      const rawUrl = earliest.match[0];
      const cleanedUrl = rawUrl.replace(/[.,;:!?]+$/, '');
      const trailingPunct = rawUrl.slice(cleanedUrl.length);
      if (isSafeHttpUrl(cleanedUrl)) {
        parts.push(
          <a
            key={key++}
            href={cleanedUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="text-blue-600 dark:text-blue-400 underline hover:text-blue-800 dark:hover:text-blue-300 break-all"
          >
            {cleanedUrl}
          </a>
        );
      } else {
        parts.push(<span key={key++}>{cleanedUrl}</span>);
      }
      if (trailingPunct) {
        parts.push(<span key={key++}>{trailingPunct}</span>);
      }
      remaining = remaining.substring(idx + earliest.match[0].length);
    }
  }

  return parts;
}
