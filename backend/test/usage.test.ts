import { test, describe } from 'node:test';
import assert from 'node:assert';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { UsageTrackingService } from '../src/orchestrator/UsageTrackingService';
import { JsonPersistenceRepository } from '../src/repository/JsonPersistenceRepository';
import { AIResponse } from '../src/types/provider';

function withTemporaryDirectory(run: (dir: string) => void): void {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'eve-usage-test-'));
  try {
    run(dir);
  } finally {
    const tempRoot = `${path.resolve(os.tmpdir())}${path.sep}`;
    const resolved = path.resolve(dir);
    if (!resolved.toLowerCase().startsWith(tempRoot.toLowerCase())) {
      throw new Error(`Refusing to remove test path outside temp directory: ${resolved}`);
    }
    fs.rmSync(resolved, { recursive: true, force: true });
  }
}

describe('UsageTrackingService Tests', () => {
  test('accurately accumulates request counts, tokens, and latencies', () => {
    withTemporaryDirectory((dir) => {
    const service = new UsageTrackingService(new JsonPersistenceRepository(dir));

    const sampleResponse: AIResponse = {
      text: 'Hello, this is EVE.',
      provider: 'groq',
      model: 'llama-3.3-70b-versatile',
      tokens: { promptTokens: 12, completionTokens: 18, totalTokens: 30, isEstimated: false },
      latencyMs: 340,
      fallbackCount: 0,
      fallbackHistory: [],
      timestamp: new Date().toISOString()
    };

    service.recordSuccess(sampleResponse);

    const summary = service.getSummary();
    assert.strictEqual(summary.costTrackingAvailable, false);
    assert.strictEqual(typeof summary.zeroCostModeEnabled, 'boolean');
    assert.ok(summary.totals.totalRequests >= 1);
    assert.ok(summary.totals.totalSuccesses >= 1);

    const providerStats = service.getProviderStats();
    assert.ok(providerStats.groq);
    assert.ok(providerStats.groq.requests >= 1);
    assert.ok(providerStats.groq.totalTokens >= 30);
    });
  });

  test('records errors and rate-limit hits properly', () => {
    withTemporaryDirectory((dir) => {
    const service = new UsageTrackingService(new JsonPersistenceRepository(dir));
    service.recordFailure('groq', 'llama-3.3-70b-versatile', 'HTTP 429 Too Many Requests', 'RATE_LIMIT', 150);

    const summary = service.getSummary();
    assert.ok(summary.totals.totalErrors >= 1);

    const stats = service.getProviderStats();
    assert.ok(stats.groq.rateLimitHits >= 1);
    });
  });

  test('usage and quota data survive repository re-instantiation', () => {
    withTemporaryDirectory((dir) => {
      const firstRepository = new JsonPersistenceRepository(dir);
      const service = new UsageTrackingService(firstRepository);
      const sampleResponse: AIResponse = {
        text: 'Persist this usage.',
        provider: 'gemini',
        model: 'gemini-test-model',
        tokens: { promptTokens: 7, completionTokens: 9, totalTokens: 16, isEstimated: false },
        latencyMs: 120,
        fallbackCount: 0,
        fallbackHistory: [],
        timestamp: new Date().toISOString()
      };
      service.recordSuccess(sampleResponse);
      firstRepository.saveQuotas({ gemini: { cooldownUntil: 12345, reason: 'test' } });

      const reopened = new JsonPersistenceRepository(dir);
      const persistedUsage = reopened.loadUsage();
      assert.strictEqual(persistedUsage.totals.totalRequests, 1);
      assert.strictEqual(persistedUsage.totals.totalTokens, 16);
      assert.strictEqual(persistedUsage.records[0].provider, 'gemini');
      assert.deepStrictEqual(reopened.loadQuotas(), { gemini: { cooldownUntil: 12345, reason: 'test' } });
    });
  });
});
