import { AIProvider } from '../providers/AIProvider';
import { AIRequest, AIResponse, AssistantLanguage, ProviderHealth, ResponseStyle } from '../types/provider';
import { ActionValidator } from './ActionValidator';
import { ContextManager } from './ContextManager';
import { FallbackManager } from './FallbackManager';
import { ProviderRouter } from './ProviderRouter';
import { QuotaManager } from './QuotaManager';
import { UsageTrackingService } from './UsageTrackingService';
import { ZeroCostGuard } from './ZeroCostGuard';

export const EVE_SYSTEM_PROMPT = `You are EVE, a friendly, warm, intelligent, slightly witty personal Android AI voice assistant.
Your responses will be spoken aloud to the user via Text-to-Speech:
1. Sound natural, calm, helpful, confident, and never robotic.
2. Avoid markdown tables, asterisks, emojis, or symbols that sound awkward aloud.
3. Never claim you executed a phone action yourself. If the user asks to call someone, open an app/website/settings, set an alarm, schedule a reminder, save a memory/note, or check device telemetry, emit at most ONE valid <eve_action>{"type":...,"params":{...}}</eve_action> tag at the end of your reply using ONLY allowed types:
   - call_contact {contactName}
   - call_number {phoneNumber}
   - search_contact {contactName}
   - redial_call {}
   - open_app {appName}
   - open_settings {target: MAIN|WIFI|BLUETOOTH|BATTERY|APP_DETAILS}
   - open_website {url}
   - set_alarm {hour24, minute, label}
   - schedule_reminder {text, delayMinutes}
   - save_note {content}
   - save_memory {content}
   - search_memory {query}
   - update_memory {targetQuery, newContent}
   - delete_memory {targetQuery}
   - list_memories {}
   - list_notes {}
   - device_info {metric: time|battery|connectivity|device}
4. If information is missing or ambiguous (e.g., unclear contact or reminder time), ask a short clarification question instead of guessing.`;

export class AIOrchestrator {
  private router: ProviderRouter;
  private quotaManager: QuotaManager;
  private usageTracker: UsageTrackingService;
  private fallbackManager: FallbackManager;

  constructor(customRouter?: ProviderRouter) {
    this.router = customRouter || new ProviderRouter();
    this.quotaManager = new QuotaManager();
    this.usageTracker = new UsageTrackingService();
    this.fallbackManager = new FallbackManager(this.quotaManager, this.usageTracker);
  }

  async processInteraction(request: AIRequest): Promise<AIResponse> {
    const managed = ContextManager.manage(request.messages, request.conversationSummary);
    const fullRequest: AIRequest = {
      ...request,
      messages: managed.messages,
      systemPrompt: request.systemPrompt || this.buildSystemPrompt(request.responseStyle, request.language)
    };

    const candidates = this.router.getCandidateProviders();
    const rawResponse = await this.fallbackManager.executeWithFallback(candidates, fullRequest);
    const parsed = ActionValidator.parseAndValidate(rawResponse.text);

    return {
      ...rawResponse,
      text: parsed.cleanText,
      action: parsed.action,
      planSteps: parsed.planSteps,
      conversationSummary: managed.summary
    };
  }

  private buildSystemPrompt(style: ResponseStyle = 'concise', language: AssistantLanguage = 'auto'): string {
    const lengthInstruction =
      style === 'detailed'
        ? 'Provide thorough yet clear spoken explanations.'
        : style === 'balanced'
          ? 'Keep spoken replies concise, usually 2 to 4 natural sentences.'
          : 'Keep spoken replies crisp and concise, usually 1 to 2 natural sentences.';

    const languageInstruction =
      language === 'hi'
        ? 'Respond naturally in conversational Hindi (Devanagari script) unless the user explicitly asks for English.'
        : language === 'en'
          ? 'Respond in clear natural English.'
          : 'Respond in English by default, or naturally in Hindi if the user speaks/writes in Hindi.';

    return `${EVE_SYSTEM_PROMPT}\n5. ${lengthInstruction}\n6. ${languageInstruction}`;
  }

  async checkAllProvidersHealth(): Promise<ProviderHealth[]> {
    const providers = this.router.getAllProviders();
    const results = await Promise.all(providers.map((p) => p.checkHealth()));
    return results;
  }

  getProvidersStatus(): any {
    const providers = this.router.getAllProviders();
    const quotas = this.quotaManager.getStatus(providers);
    return {
      providers: providers.map((p) => ({
        name: p.name,
        priority: p.priority,
        isConfigured: p.isConfigured(),
        allowlist: p.getModelAllowlist(),
        quota: quotas[p.name]
      })),
      priorityOrder: providers.map((p) => p.name),
      zeroCostGuard: ZeroCostGuard.getStatus()
    };
  }

  getUsageSummary(): any {
    return this.usageTracker.getSummary();
  }

  getProviderUsageStats(): any {
    return this.usageTracker.getProviderStats();
  }

  getRouter(): ProviderRouter {
    return this.router;
  }

  getQuotaManager(): QuotaManager {
    return this.quotaManager;
  }

  getUsageTracker(): UsageTrackingService {
    return this.usageTracker;
  }
}
