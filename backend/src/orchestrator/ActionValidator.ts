import { AllowedActionType, StructuredAction } from '../types/provider';

const ALLOWED_ACTIONS: ReadonlySet<AllowedActionType> = new Set([
  'call_contact',
  'call_number',
  'search_contact',
  'redial_call',
  'open_app',
  'open_settings',
  'open_website',
  'set_alarm',
  'schedule_reminder',
  'save_note',
  'save_memory',
  'search_memory',
  'update_memory',
  'delete_memory',
  'list_memories',
  'list_notes',
  'device_info'
]);

const CONFIRMATION_REQUIRED_ACTIONS: ReadonlySet<AllowedActionType> = new Set([
  'call_contact',
  'call_number',
  'redial_call',
  'open_app',
  'open_settings',
  'open_website',
  'set_alarm',
  'save_memory',
  'update_memory',
  'delete_memory'
]);

const ACTION_TAG_REGEX = /<eve_action>\s*([\s\S]*?)\s*<\/eve_action>/i;
const FORBIDDEN_PATTERNS = [
  /[`;]|&&|\|\|/,
  /\b(rm\s+-rf|DROP\s+TABLE|DELETE\s+FROM|SELECT\s+\*|Runtime\.getRuntime|ProcessBuilder|eval\()\b/i
];

export interface ParsedAssistantOutput {
  cleanText: string;
  action?: StructuredAction;
}

/**
 * Extracts and strictly validates an optional structured <eve_action> payload
 * against the registered capability allowlist. Rejects arbitrary code/shell/SQL.
 */
export class ActionValidator {
  static parseAndValidate(rawText: string): ParsedAssistantOutput {
    const match = ACTION_TAG_REGEX.exec(rawText);
    if (!match) {
      return { cleanText: rawText.trim() };
    }

    const strippedText = rawText.replace(ACTION_TAG_REGEX, '').trim();
    const jsonCandidate = match[1].trim();

    let parsed: any;
    try {
      parsed = JSON.parse(jsonCandidate);
    } catch {
      return { cleanText: strippedText || rawText.trim() };
    }

    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return { cleanText: strippedText };
    }

    const type = parsed.type as AllowedActionType;
    if (typeof type !== 'string' || !ALLOWED_ACTIONS.has(type)) {
      return { cleanText: strippedText };
    }

    const rawParams = parsed.params && typeof parsed.params === 'object' && !Array.isArray(parsed.params)
      ? parsed.params
      : {};

    const cleanParams: Record<string, string | number | boolean> = {};
    for (const [k, v] of Object.entries(rawParams)) {
      if (!/^[a-zA-Z0-9_]{1,32}$/.test(k)) continue;
      if (typeof v === 'string') {
        const trimmed = v.trim();
        if (trimmed.length === 0 || trimmed.length > 300) continue;
        if (FORBIDDEN_PATTERNS.some((pat) => pat.test(trimmed))) {
          return { cleanText: strippedText };
        }
        cleanParams[k] = trimmed;
      } else if (typeof v === 'number' && Number.isFinite(v)) {
        cleanParams[k] = v;
      } else if (typeof v === 'boolean') {
        cleanParams[k] = v;
      }
    }

    if (!this.hasRequiredParams(type, cleanParams)) {
      return { cleanText: strippedText };
    }

    const clarification =
      typeof parsed.clarificationQuestion === 'string' && parsed.clarificationQuestion.trim().length > 0
        ? parsed.clarificationQuestion.trim().slice(0, 240)
        : undefined;

    const action: StructuredAction = {
      type,
      params: cleanParams,
      // Policy enforcement: sensitive external actions ALWAYS require explicit confirmation
      requiresConfirmation: CONFIRMATION_REQUIRED_ACTIONS.has(type)
        ? true
        : Boolean(parsed.requiresConfirmation),
      clarificationQuestion: clarification
    };

    const fallbackText = clarification || strippedText || 'Let me check that for you.';
    return {
      cleanText: strippedText || fallbackText,
      action
    };
  }

  private static hasRequiredParams(
    type: AllowedActionType,
    params: Record<string, string | number | boolean>
  ): boolean {
    switch (type) {
      case 'call_contact':
      case 'search_contact':
        return typeof params.contactName === 'string' && params.contactName.length > 0;
      case 'call_number':
        return typeof params.phoneNumber === 'string' && /^\+?\d[\d\s\-()]{2,20}$/.test(params.phoneNumber);
      case 'open_app':
        return typeof params.appName === 'string' && params.appName.length > 0;
      case 'open_website':
        return typeof params.url === 'string' && /^https?:\/\/[^\s]+$/i.test(params.url);
      case 'open_settings':
        return typeof params.target === 'string' &&
          ['MAIN', 'WIFI', 'BLUETOOTH', 'BATTERY', 'APP_DETAILS'].includes(params.target.toUpperCase());
      case 'set_alarm':
        return typeof params.hour24 === 'number' && params.hour24 >= 0 && params.hour24 <= 23 &&
          typeof params.minute === 'number' && params.minute >= 0 && params.minute <= 59;
      case 'schedule_reminder':
        return typeof params.text === 'string' && params.text.length > 0 &&
          typeof params.delayMinutes === 'number' && params.delayMinutes >= 1 && params.delayMinutes <= 10080;
      case 'save_note':
      case 'save_memory':
        return typeof params.content === 'string' && params.content.length > 0;
      case 'search_memory':
        return typeof params.query === 'string' && params.query.length > 0;
      case 'update_memory':
        return typeof params.targetQuery === 'string' && params.targetQuery.length > 0 &&
          typeof params.newContent === 'string' && params.newContent.length > 0;
      case 'delete_memory':
        return typeof params.targetQuery === 'string' && params.targetQuery.length > 0;
      case 'list_memories':
        return true;
      case 'device_info':
        return typeof params.metric === 'string' &&
          ['time', 'battery', 'connectivity', 'device'].includes(params.metric.toLowerCase());
      case 'redial_call':
      case 'list_notes':
        return true;
      default:
        return false;
    }
  }
}
