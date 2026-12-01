import { ChatMessage } from '../types/provider';

const MAX_RECENT_NON_SYSTEM_MESSAGES = 12;
const MAX_SUMMARY_CHARS = 900;

export interface ManagedContext {
  messages: ChatMessage[];
  summary?: string;
}

/**
 * Manages conversation history windowing and produces a compact extractive
 * summary of older turns so free-tier context limits are respected.
 */
export class ContextManager {
  static manage(
    messages: ChatMessage[],
    existingSummary?: string
  ): ManagedContext {
    const systemMessages = messages.filter((m) => m.role === 'system');
    const conversational = messages.filter((m) => m.role !== 'system');

    if (conversational.length <= MAX_RECENT_NON_SYSTEM_MESSAGES) {
      const resultMessages = [...systemMessages];
      if (existingSummary && existingSummary.trim().length > 0) {
        resultMessages.push({
          role: 'system',
          content: `Prior conversation summary: ${existingSummary.trim().slice(0, MAX_SUMMARY_CHARS)}`
        });
      }
      resultMessages.push(...conversational);
      return {
        messages: resultMessages,
        summary: existingSummary?.trim() || undefined
      };
    }

    const cutoff = conversational.length - MAX_RECENT_NON_SYSTEM_MESSAGES;
    const evicted = conversational.slice(0, cutoff);
    const recent = conversational.slice(cutoff);

    const summary = this.buildExtractiveSummary(evicted, existingSummary);
    const managedMessages: ChatMessage[] = [
      ...systemMessages,
      {
        role: 'system',
        content: `Earlier conversation summary: ${summary}`
      },
      ...recent
    ];

    return { messages: managedMessages, summary };
  }

  private static buildExtractiveSummary(
    evicted: ChatMessage[],
    priorSummary?: string
  ): string {
    const snippets: string[] = [];
    if (priorSummary && priorSummary.trim().length > 0) {
      snippets.push(priorSummary.trim());
    }

    for (const msg of evicted) {
      const compact = msg.content.replace(/\s+/g, ' ').trim();
      if (!compact) continue;
      const prefix = msg.role === 'user' ? 'User' : 'EVE';
      const clipped = compact.length > 100 ? `${compact.slice(0, 97)}...` : compact;
      snippets.push(`${prefix}: ${clipped}`);
    }

    let joined = snippets.join(' | ');
    if (joined.length > MAX_SUMMARY_CHARS) {
      joined = joined.slice(joined.length - MAX_SUMMARY_CHARS);
      const sepIndex = joined.indexOf(' | ');
      if (sepIndex > 0 && sepIndex < 120) {
        joined = joined.slice(sepIndex + 3);
      }
    }
    return joined;
  }
}
