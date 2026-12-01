import test from 'node:test';
import assert from 'node:assert/strict';
import { GeminiProvider } from '../src/providers/GeminiProvider';
import { env } from '../src/config/env';

test('GeminiProvider sends API key in x-goog-api-key header and routes system messages to systemInstruction', async () => {
  const originalKey = env.GEMINI_API_KEY;
  const originalFetch = globalThis.fetch;

  let capturedUrl = '';
  let capturedHeaders: Record<string, string> = {};
  let capturedBody: any = null;

  env.GEMINI_API_KEY = 'AIzaTestFakeKey123456';
  globalThis.fetch = (async (input: any, init?: RequestInit) => {
    capturedUrl = String(input);
    capturedHeaders = (init?.headers as Record<string, string>) || {};
    capturedBody = init?.body ? JSON.parse(String(init.body)) : null;

    return {
      ok: true,
      status: 200,
      headers: new Headers(),
      json: async () => ({
        candidates: [{ content: { parts: [{ text: 'Hello from Gemini' }] } }],
        usageMetadata: { promptTokenCount: 10, candidatesTokenCount: 5, totalTokenCount: 15 }
      })
    } as any;
  }) as typeof fetch;

  try {
    const provider = new GeminiProvider();
    const res = await provider.generateResponse({
      systemPrompt: 'Base EVE prompt',
      messages: [
        { role: 'system', content: 'User prefers concise replies' },
        { role: 'user', content: 'Hi EVE' }
      ],
      model: 'gemini-2.5-flash'
    });

    assert.equal(res.text, 'Hello from Gemini');
    assert.ok(!capturedUrl.includes('key='), 'API key must NEVER be in URL query string');
    assert.equal(capturedHeaders['x-goog-api-key'], 'AIzaTestFakeKey123456');
    assert.deepEqual(capturedBody.systemInstruction.parts, [
      { text: 'Base EVE prompt' },
      { text: 'User prefers concise replies' }
    ]);
    assert.equal(capturedBody.contents.length, 1);
    assert.equal(capturedBody.contents[0].role, 'user');
  } finally {
    env.GEMINI_API_KEY = originalKey;
    globalThis.fetch = originalFetch;
  }
});

test('GeminiProvider health check also uses x-goog-api-key header without URL query parameter', async () => {
  const originalKey = env.GEMINI_API_KEY;
  const originalFetch = globalThis.fetch;

  let capturedUrl = '';
  let capturedHeaders: Record<string, string> = {};

  env.GEMINI_API_KEY = 'AIzaHealthCheckKey';
  globalThis.fetch = (async (input: any, init?: RequestInit) => {
    capturedUrl = String(input);
    capturedHeaders = (init?.headers as Record<string, string>) || {};
    return { ok: true, status: 200, statusText: 'OK' } as any;
  }) as typeof fetch;

  try {
    const provider = new GeminiProvider();
    const health = await provider.checkHealth();
    assert.equal(health.status, 'healthy');
    assert.ok(!capturedUrl.includes('key='));
    assert.equal(capturedHeaders['x-goog-api-key'], 'AIzaHealthCheckKey');
  } finally {
    env.GEMINI_API_KEY = originalKey;
    globalThis.fetch = originalFetch;
  }
});
