/** Only protocol interrupt objects may omit a nullable expiresAt; model text and tool results are data. */
const isRecord = (value: unknown): value is Record<string, unknown> =>
  !!value && typeof value === 'object' && !Array.isArray(value)

export function sanitizeAguiSseFrame(frame: string): string {
  const parts = frame.split(/(\r\n|\r|\n)/)
  const indexes: number[] = []
  const data: string[] = []
  for (let index = 0; index < parts.length; index += 2) {
    const line = parts[index]!
    const colon = line.indexOf(':')
    const field = colon < 0 ? line : line.slice(0, colon)
    if (field !== 'data') continue
    indexes.push(index)
    const value = colon < 0 ? '' : line.slice(colon + 1)
    data.push(value.startsWith(' ') ? value.slice(1) : value)
  }
  if (!indexes.length) return frame
  let event: unknown
  try { event = JSON.parse(data.join('\n')) }
  catch { return frame }
  if (!isRecord(event) || event.type !== 'RUN_FINISHED' || !isRecord(event.outcome)
    || event.outcome.type !== 'interrupt' || !Array.isArray(event.outcome.interrupts)) return frame
  let changed = false
  for (const interrupt of event.outcome.interrupts) {
    if (isRecord(interrupt) && interrupt.expiresAt === null) {
      delete interrupt.expiresAt
      changed = true
    }
  }
  if (!changed) return frame
  parts[indexes[0]!] = `data: ${JSON.stringify(event)}`
  // SSE joins consecutive data fields with newlines. Replace that whole JSON payload once,
  // retaining event/id/retry fields, comments and the original frame delimiter.
  for (const index of indexes.slice(1)) {
    parts[index] = ''
    if (index + 1 < parts.length) parts[index + 1] = ''
  }
  return parts.join('')
}

/** Emits each complete SSE frame immediately, retaining only the currently incomplete frame. */
export function createAguiSseSanitizer(): TransformStream<Uint8Array, Uint8Array> {
  const decoder = new TextDecoder()
  const encoder = new TextEncoder()
  let frameParts: string[] = []
  let lineLength = 0
  let previousCR = false
  const process = (text: string, controller: TransformStreamDefaultController<Uint8Array>) => {
    if (!text) return
    let offset = 0
    // CRLF may straddle chunks. A CR already ended the line; its LF must not create a second line.
    if (previousCR && text.startsWith('\n')) {
      if (frameParts.length) frameParts.push('\n')
      else controller.enqueue(encoder.encode('\n'))
      offset = 1
    }
    const endings = /\r\n|\r|\n/g
    endings.lastIndex = offset
    let match: RegExpExecArray | null
    while ((match = endings.exec(text))) {
      const segment = text.slice(offset, match.index)
      frameParts.push(segment, match[0])
      lineLength += segment.length
      offset = match.index + match[0].length
      if (!lineLength) {
        controller.enqueue(encoder.encode(sanitizeAguiSseFrame(frameParts.join(''))))
        frameParts = []
      }
      lineLength = 0
    }
    const tail = text.slice(offset)
    if (tail) frameParts.push(tail)
    lineLength += tail.length
    previousCR = text.endsWith('\r')
  }
  return new TransformStream<Uint8Array, Uint8Array>({
    transform(chunk, controller) { process(decoder.decode(chunk, { stream: true }), controller) },
    flush(controller) {
      process(decoder.decode(), controller)
      // Leave incomplete/malformed trailing frames to the client's original parser and validation.
      if (frameParts.length) controller.enqueue(encoder.encode(frameParts.join('')))
    },
  })
}