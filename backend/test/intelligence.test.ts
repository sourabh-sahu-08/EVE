import test from 'node:test';
import assert from 'node:assert/strict';
import { ActionValidator } from '../src/orchestrator/ActionValidator';
import { ContextManager } from '../src/orchestrator/ContextManager';
import { ZeroCostGuard } from '../src/orchestrator/ZeroCostGuard';
import { ChatMessage } from '../src/types/provider';

test('ActionValidator extracts valid allowlisted action and enforces confirmation policy', () => {
  const raw = `Sure, let me check with you first. <eve_action>{"type":"call_contact","params":{"contactName":"Rahul Sharma"},"requiresConfirmation":false}</eve_action>`;
  const parsed = ActionValidator.parseAndValidate(raw);

  assert.equal(parsed.cleanText, 'Sure, let me check with you first.');
  assert.ok(parsed.action);
  assert.equal(parsed.action!.type, 'call_contact');
  assert.equal(parsed.action!.params.contactName, 'Rahul Sharma');
  // Must override false -> true because call_contact is confirmation-gated
  assert.equal(parsed.action!.requiresConfirmation, true);
});

test('ActionValidator rejects unknown tools and shell/SQL injection attempts', () => {
  const unknownTool = `Done. <eve_action>{"type":"exec_shell","params":{"cmd":"ls"}}</eve_action>`;
  assert.equal(ActionValidator.parseAndValidate(unknownTool).action, undefined);

  const injection = `Calling. <eve_action>{"type":"call_contact","params":{"contactName":"Rahul; rm -rf /"}}</eve_action>`;
  assert.equal(ActionValidator.parseAndValidate(injection).action, undefined);

  const badUrl = `Opening. <eve_action>{"type":"open_website","params":{"url":"javascript:alert(1)"}}</eve_action>`;
  assert.equal(ActionValidator.parseAndValidate(badUrl).action, undefined);
});

test('ContextManager preserves system messages, windows long histories, and builds summary', () => {
  const messages: ChatMessage[] = [
    { role: 'system', content: 'Semantic preference: concise' }
  ];
  for (let i = 1; i <= 16; i++) {
    messages.push({ role: 'user', content: `Turn ${i} user query about Rahul` });
    messages.push({ role: 'assistant', content: `Turn ${i} assistant reply` });
  }

  const managed = ContextManager.manage(messages);
  assert.ok(managed.summary && managed.summary.includes('Turn 1 user query'));
  // System prompt fact + generated summary + 12 most recent conversational turns
  const nonSystem = managed.messages.filter((m) => m.role !== 'system');
  assert.equal(nonSystem.length, 12);
  assert.ok(managed.messages.some((m) => m.role === 'system' && m.content.includes('Earlier conversation summary:')));
});

test('ActionValidator validates personal memory CRUD actions and enforces consent confirmation', () => {
  const saveParsed = ActionValidator.parseAndValidate(
    'Should I remember that? <eve_action>{"type":"save_memory","params":{"content":"My favorite IDE is Android Studio"},"requiresConfirmation":false}</eve_action>'
  );
  assert.equal(saveParsed.action?.type, 'save_memory');
  assert.equal(saveParsed.action?.requiresConfirmation, true);

  const updateParsed = ActionValidator.parseAndValidate(
    'Update this memory? <eve_action>{"type":"update_memory","params":{"targetQuery":"favorite color","newContent":"My favorite color is green"},"requiresConfirmation":false}</eve_action>'
  );
  assert.equal(updateParsed.action?.type, 'update_memory');
  assert.equal(updateParsed.action?.requiresConfirmation, true);

  const deleteParsed = ActionValidator.parseAndValidate(
    'Delete this memory? <eve_action>{"type":"delete_memory","params":{"targetQuery":"exam date"},"requiresConfirmation":false}</eve_action>'
  );
  assert.equal(deleteParsed.action?.type, 'delete_memory');
  assert.equal(deleteParsed.action?.requiresConfirmation, true);

  const searchParsed = ActionValidator.parseAndValidate(
    'Checking your memories. <eve_action>{"type":"search_memory","params":{"query":"favorite color"}}</eve_action>'
  );
  assert.equal(searchParsed.action?.type, 'search_memory');
  assert.equal(searchParsed.action?.params.query, 'favorite color');

  const listParsed = ActionValidator.parseAndValidate(
    'Listing your memories. <eve_action>{"type":"list_memories","params":{}}</eve_action>'
  );
  assert.equal(listParsed.action?.type, 'list_memories');

  // Missing required params for update_memory must be rejected
  const invalidUpdate = ActionValidator.parseAndValidate(
    'Trying. <eve_action>{"type":"update_memory","params":{"targetQuery":"exam"}}</eve_action>'
  );
  assert.equal(invalidUpdate.action, undefined);

  // Multi-tag smuggling and control characters must be rejected
  const multiTag = ActionValidator.parseAndValidate(
    'Ok <eve_action>{"type":"list_memories","params":{}}</eve_action> <eve_action>{"type":"delete_memory","params":{"targetQuery":"all"}}</eve_action>'
  );
  assert.equal(multiTag.action, undefined);
  assert.equal(multiTag.cleanText, 'Ok');

  const controlChar = ActionValidator.parseAndValidate(
    'Ok <eve_action>{"type":"save_memory","params":{"content":"bad\\u0000value"}}</eve_action>'
  );
  assert.equal(controlChar.action, undefined);
});

test('ActionValidator validates multi-step <eve_plan> and rejects partial forgery or confirmation bypass', () => {
  const validPlan = ActionValidator.parseAndValidate(
    'Preparing your plan. <eve_plan>{"steps":[{"type":"call_contact","params":{"contactName":"Rahul Sharma"},"requiresConfirmation":false},{"type":"schedule_reminder","params":{"text":"Study","delayMinutes":30}}]}</eve_plan>'
  );
  assert.equal(validPlan.cleanText, 'Preparing your plan.');
  assert.equal(validPlan.planSteps?.length, 2);
  assert.equal(validPlan.planSteps?.[0].type, 'call_contact');
  // Backend must still override forged requiresConfirmation=false -> true
  assert.equal(validPlan.planSteps?.[0].requiresConfirmation, true);
  assert.equal(validPlan.planSteps?.[1].type, 'schedule_reminder');

  // If ANY step in a multi-step plan uses an unlisted/unsafe tool, the entire plan must be rejected
  const taintedPlan = ActionValidator.parseAndValidate(
    'Running steps. <eve_plan>{"steps":[{"type":"device_info","params":{"metric":"battery"}},{"type":"exec_shell","params":{"cmd":"id"}}]}</eve_plan>'
  );
  assert.equal(taintedPlan.planSteps, undefined);
});

test('ZeroCostGuard rejects unverified OpenRouter models even when model ID ends with :free', () => {
  assert.throws(
    () =>
      ZeroCostGuard.validateRequest('openrouter', {
        messages: [{ role: 'user', content: 'Hi' }],
        model: 'untrusted-vendor/fake-model:free'
      }),
    /ZeroCostGuard/
  );
});
