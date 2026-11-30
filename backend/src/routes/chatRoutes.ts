import { Router, Request, Response } from 'express';
import { AIOrchestrator } from '../orchestrator/AIOrchestrator';
import { AIRequest, ChatMessage } from '../types/provider';

export function createChatRoutes(orchestrator: AIOrchestrator): Router {
  const router = Router();

  /**
   * POST /api/assistant/interact
   * Core assistant conversation endpoint.
   */
  router.post('/interact', async (req: Request, res: Response) => {
    try {
      const { message, history, model, maxTokens, temperature } = req.body;

      if (!message || typeof message !== 'string' || message.trim().length === 0) {
        return res.status(400).json({
          success: false,
          error: 'Field "message" is required and cannot be empty.'
        });
      }

      if (message.length > 8000 || (history !== undefined && !Array.isArray(history)) ||
          (Array.isArray(history) && history.length > 30)) {
        return res.status(400).json({ success: false, error: 'Message or conversation history exceeds supported limits.' });
      }

      const messages: ChatMessage[] = [];
      if (Array.isArray(history)) {
        for (const item of history) {
          if (!item || !['user', 'assistant', 'system'].includes(item.role) || typeof item.content !== 'string' || item.content.length > 8000) {
            return res.status(400).json({ success: false, error: 'Invalid conversation history item.' });
          }
          messages.push({ role: item.role, content: item.content });
        }
      }

      const parsedTokens = maxTokens === undefined ? 1024 : Number(maxTokens);
      const parsedTemperature = temperature === undefined ? 0.7 : Number(temperature);
      if (!Number.isInteger(parsedTokens) || parsedTokens < 1 || parsedTokens > 4096 || !Number.isFinite(parsedTemperature) || parsedTemperature < 0 || parsedTemperature > 2) {
        return res.status(400).json({ success: false, error: 'Invalid maxTokens or temperature.' });
      }

      messages.push({ role: 'user', content: message.trim() });

      const aiRequest: AIRequest = {
        messages,
        model,
        maxTokens: parsedTokens,
        temperature: parsedTemperature
      };

      const response = await orchestrator.processInteraction(aiRequest);

      return res.status(200).json({
        success: true,
        response
      });
    } catch (err: any) {
      console.error('[ChatRoutes] Interaction failed:', err.message);
      return res.status(503).json({
        success: false,
        error: err.message,
        fallbackHistory: err.history || []
      });
    }
  });

  return router;
}
