import assert from 'node:assert/strict'
import test from 'node:test'
import { createAguiSseSanitizer, sanitizeAguiSseFrame } from './agui-sse-sanitizer.ts'

const encoder = new TextEncoder()
const decoder = new TextDecoder()
const interruptEvent = (interrupt: Record<string, unknown>) => ({
  type: 'RUN_FINISHED', threadId: 'thread-a', runId: 'run-a',
  outcome: { type: 'interrupt', interrupts: [interrupt] },
})
const frame = (event: unknown, ending = '\n') => `data: ${JSON.stringify(event)}${ending}${ending}`
const parseData = (value: string) => JSON.parse(value.split(/\r\n|\r|\n/)
  .filter(line => line.startsWith('data:')).map(line => line.slice(5).replace(/^ /, '')).join('\n'))
async function transformChunks(chunks: Uint8Array[]) {
  const stream = createAguiSseSanitizer()
  const output = new Response(stream.readable).text()
  const writer = stream.writable.getWriter()
  for (const chunk of chunks) await writer.write(chunk)
  await writer.close()
  return output
}

test('one complete text event is emitted while the response remains open, without waiting for another event', { timeout: 1000 }, async () => {
  for (const ending of ['\n', '\r\n', '\r']) {
    const stream = createAguiSseSanitizer()
    const writer = stream.writable.getWriter()
    const reader = stream.readable.getReader()
    const expected = frame({ type: 'TEXT_MESSAGE_CONTENT', messageId: 'm', delta: 'MOCK_BEGIN' }, ending)
    const pending = reader.read()
    await writer.write(encoder.encode(expected))
    const result = await pending
    assert.equal(result.done, false)
    assert.equal(decoder.decode(result.value), expected)
    await writer.close()
    assert.equal((await reader.read()).done, true)
  }
})

test('nullable interrupt expiry at first, middle, last or only property is removed as JSON without trailing commas', () => {
  for (const interrupt of [
    { expiresAt: null, id: 'i', reason: 'approval' },
    { id: 'i', expiresAt: null, reason: 'approval' },
    { id: 'i', reason: 'approval', expiresAt: null },
    { expiresAt: null },
  ]) {
    const actual = parseData(sanitizeAguiSseFrame(frame(interruptEvent(interrupt))))
    const expected: Record<string, unknown> = { ...interrupt }
    delete expected.expiresAt
    assert.deepEqual(actual.outcome.interrupts, [expected])
    assert.equal(actual.type, 'RUN_FINISHED')
  }
})

test('UTF-8 characters, JSON tokens and CRLF delimiters may each be split across individual byte chunks', async () => {
  const event = interruptEvent({ id: '中文🙂', reason: '确认', expiresAt: null,
    metadata: { description: '保持文本 "expiresAt":null', expiresAt: null } })
  const raw = frame(event, '\r\n')
  const bytes = encoder.encode(raw)
  const output = await transformChunks(Array.from(bytes, byte => Uint8Array.of(byte)))
  const actual = parseData(output)
  assert.equal(actual.outcome.interrupts[0].id, '中文🙂')
  assert.equal('expiresAt' in actual.outcome.interrupts[0], false)
  assert.deepEqual(actual.outcome.interrupts[0].metadata, event.outcome.interrupts[0]!.metadata)
  assert.equal(output.endsWith('\r\n\r\n'), true)
})

test('multi-line data JSON is rewritten once while SSE id, event, retry, comments and delimiter are retained', () => {
  const event = interruptEvent({ id: 'i', reason: 'confirm', expiresAt: null })
  const raw = ': heartbeat\r\nid: id-1\r\nevent: message\r\nretry: 1000\r\n'
    + JSON.stringify(event, null, 2).split('\n').map(line => `data: ${line}\r\n`).join('') + '\r\n'
  const output = sanitizeAguiSseFrame(raw)
  assert.equal(output.startsWith(': heartbeat\r\nid: id-1\r\nevent: message\r\nretry: 1000\r\n'), true)
  assert.equal(output.endsWith('\r\n\r\n'), true)
  assert.equal(output.split(/\r\n/).filter(line => line.startsWith('data:')).length, 1)
  assert.deepEqual(parseData(output).outcome.interrupts, [{ id: 'i', reason: 'confirm' }])
})

test('model text, reasoning, tool results, custom payloads and non-interrupt run results remain byte-for-byte unchanged', async () => {
  const text = '中文🙂 原始代码 {"expiresAt":null}, {"expiresAt":null} 不改'
  for (const event of [
    { type: 'TEXT_MESSAGE_CONTENT', messageId: 'm', delta: text },
    { type: 'REASONING_MESSAGE_CONTENT', messageId: 'm', delta: text },
    { type: 'TOOL_CALL_RESULT', toolCallId: 't', content: text },
    { type: 'CUSTOM', name: 'data', value: { expiresAt: null, interrupts: [{ expiresAt: null }] } },
    { type: 'RUN_FINISHED', result: { expiresAt: null, text }, outcome: { type: 'success' } },
  ]) {
    const raw = frame(event, '\r\n')
    assert.equal(sanitizeAguiSseFrame(raw), raw)
    const bytes = encoder.encode(raw)
    assert.equal(await transformChunks([bytes.slice(0, 19), bytes.slice(19, 37), bytes.slice(37)]), raw)
  }
})

test('only protocol interrupt expiresAt:null is removed; adjacent metadata, results and non-null dates remain', () => {
  const event = {
    ...interruptEvent({ id: 'i1', reason: 'approval', expiresAt: null, metadata: { expiresAt: null } }),
    result: { expiresAt: null, text: '"expiresAt":null' },
    metadata: { expiresAt: null },
  }
  event.outcome.interrupts.push({ id: 'i2', reason: 'wait', expiresAt: '2026-12-09T00:00:00Z' })
  const expected = structuredClone(event)
  delete expected.outcome.interrupts[0]!.expiresAt
  assert.deepEqual(parseData(sanitizeAguiSseFrame(frame(event))), expected)
  const nonNull = frame(interruptEvent({ id: 'i', reason: 'approval', expiresAt: '2026-12-09T00:00:00Z' }))
  assert.equal(sanitizeAguiSseFrame(nonNull), nonNull)
})

test('malformed JSON, non-JSON data, empty data, comments and unknown SSE fields pass through unchanged', async () => {
  const cases = [
    'data: {"type":"RUN_FINISHED","outcome":{"type":"interrupt","interrupts":[{"expiresAt":null,}]}}\n\n',
    'event: message\ndata: [DONE]\n\n',
    ': keepalive\n\n',
    'data\n\n',
    'data:\n\n',
    'unknown: {"expiresAt":null}\n\n',
    '\r\n',
  ]
  for (const raw of cases) {
    assert.equal(sanitizeAguiSseFrame(raw), raw)
    assert.equal(await transformChunks([encoder.encode(raw)]), raw)
  }
})

test('an incomplete trailing frame is passed through at EOF without repairing or dispatching its JSON', async () => {
  const raw = `data: ${JSON.stringify(interruptEvent({ id: 'i', reason: 'confirm', expiresAt: null }))}`
  assert.equal(await transformChunks([encoder.encode(raw.slice(0, 17)), encoder.encode(raw.slice(17))]), raw)
})

test('multiple complete frames and split CRLF boundaries retain order without merging events or streams', async () => {
  const first = frame({ type: 'TEXT_MESSAGE_CONTENT', messageId: 'a', delta: 'A开始🙂' }, '\r\n')
  const second = frame(interruptEvent({ id: 'i', reason: 'confirm', expiresAt: null }), '\r\n')
  const third = frame({ type: 'TEXT_MESSAGE_CONTENT', messageId: 'b', delta: 'B结束' })
  const raw = encoder.encode(first + second + third)
  const [left, right] = await Promise.all([
    transformChunks(Array.from(raw, byte => Uint8Array.of(byte))),
    transformChunks([encoder.encode(third)]),
  ])
  assert.equal(left, first + sanitizeAguiSseFrame(second) + third)
  assert.equal(right, third)
})
