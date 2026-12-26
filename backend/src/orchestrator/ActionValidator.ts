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
const ACTION_TAG_GLOBAL_REGEX = /<eve_action>\s*[\s\S]*?\s*<\/eve_action>/gi;
const PLAN_TAG_REGEX = /<eve_plan>\s*([\s\S]*?)\s*<\/eve_plan>/i;
const PLAN_TAG_GLOBAL_REGEX = /<eve_plan>\s*[\s\S]*?\s*<\/eve_plan>/gi;
const MAX_PLAN_STEPS = 5;
const FORBIDDEN_PARAM_KEYS = new Set(['__proto__', 'constructor', 'prototype']);
const CONTROL_CHAR_REGEX = /[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/;
const FORBIDDEN_PATTERNS = [
  /[`;]|&&|\|\|/,
  /\b(rm\s+-rf|DROP\s+TABLE|DELETE\s+FROM|SELECT\s+\*|Runtime\.getRuntime|ProcessBuilder|eval\()\b/i
];

export interface ParsedAssistantOutput {
  cleanText: string;
  action?: StructuredAction;
  planSteps?: StructuredAction[];
}

/**
 * Extracts and strictly validates optional structured <eve_action> and <eve_plan>
 * payloads against the registered capability allowlist. Rejects arbitrary code/shell/SQL.
 */
export class ActionValidator {
  static parseAndValidate(rawText: string): ParsedAssistantOutput {
    const strippedAll = rawText
      .replace(ACTION_TAG_GLOBAL_REGEX, '')
      .replace(PLAN_TAG_GLOBAL_REGEX, '')
      .trim();

    const planMatches = rawText.match(PLAN_TAG_GLOBAL_REGEX) || [];
    if (planMatches.length === 1) {
      const planMatch = PLAN_TAG_REGEX.exec(rawText);
      if (planMatch) {
        try {
          const parsedPlan = JSON.parse(planMatch[1].trim());
          if (parsedPlan && Array.isArray(parsedPlan.steps) && parsedPlan.steps.length > 0 && parsedPlan.steps.length <= MAX_PLAN_STEPS) {
            const validatedSteps: StructuredAction[] = [];
            for (const step of parsedPlan.steps) {
              const valid = this.validateSingleObject(step);
              if (!valid) {
                return { cleanText: strippedAll || 'I could not validate the requested multi-step plan.' };
              }
              validatedSteps.push(valid);
            }
            return {
              cleanText: strippedAll || 'Here is the step-by-step plan for your approval.',
              planSteps: validatedSteps
            };
          }
        } catch {
          return { cleanText: strippedAll || rawText.trim() };
        }
      }
    } else if (planMatches.length > 1) {
      return { cleanText: strippedAll };
    }

    const allMatches = rawText.match(ACTION_TAG_GLOBAL_REGEX) || [];
    const match = ACTION_TAG_REGEX.exec(rawText);
    if (!match) {
      return { cleanText: strippedAll };
    }

    const strippedText = strippedAll;
    if (allMatches.length > 1) {
      // Reject responses attempting to smuggle multiple <eve_action> blocks
      return { cleanText: strippedText };
    }
    const jsonCandidate = match[1].trim();

    let parsed: any;
    try {
      parsed = JSON.parse(jsonCandidate);
    } catch {
      return { cleanText: strippedText || rawText.trim() };
    }

    const action = this.validateSingleObject(parsed);
    if (!action) {
      return { cleanText: strippedText };
    }

    const fallbackText = action.clarificationQuestion || strippedText || 'Let me check that for you.';
    return {
      cleanText: strippedText || fallbackText,
      action
    };
  }

  private static validateSingleObject(parsed: any): StructuredAction | undefined {
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return undefined;
    }

    const type = parsed.type as AllowedActionType;
    if (typeof type !== 'string' || !ALLOWED_ACTIONS.has(type)) {
      return undefined;
    }

    const rawParams = parsed.params && typeof parsed.params === 'object' && !Array.isArray(parsed.params)
      ? parsed.params
      : {};

    const cleanParams: Record<string, string | number | boolean> = {};
    for (const [k, v] of Object.entries(rawParams)) {
      if (FORBIDDEN_PARAM_KEYS.has(k) || !/^[a-zA-Z0-9_]{1,32}$/.test(k)) continue;
      if (typeof v === 'string') {
        const trimmed = v.trim();
        if (trimmed.length === 0 || trimmed.length > 300 || CONTROL_CHAR_REGEX.test(trimmed)) continue;
        if (FORBIDDEN_PATTERNS.some((pat) => pat.test(trimmed))) {
          return undefined;
        }
        cleanParams[k] = trimmed;
      } else if (typeof v === 'number' && Number.isFinite(v)) {
        cleanParams[k] = v;
      } else if (typeof v === 'boolean') {
        cleanParams[k] = v;
      }
    }

    if (!this.hasRequiredParams(type, cleanParams)) {
      return undefined;
    }

    const clarification =
      typeof parsed.clarificationQuestion === 'string' && parsed.clarificationQuestion.trim().length > 0
        ? parsed.clarificationQuestion.trim().slice(0, 240)
        : undefined;

    return {
      type,
      params: cleanParams,
      // Policy enforcement: sensitive external actions ALWAYS require explicit confirmation
      requiresConfirmation: CONFIRMATION_REQUIRED_ACTIONS.has(type)
        ? true
        : Boolean(parsed.requiresConfirmation),
      clarificationQuestion: clarification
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
