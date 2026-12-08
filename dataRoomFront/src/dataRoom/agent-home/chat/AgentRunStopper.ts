/** One precise server run is stopped before its browser transport is closed. Failed stops remain retryable. */
export class AgentRunStopper {
  private readonly requestStop: () => Promise<boolean>
  private readonly abortTransport: () => void
  private pending?: Promise<void>
  private confirmed = false

  constructor(requestStop: () => Promise<boolean>, abortTransport: () => void) {
    this.requestStop = requestStop
    this.abortTransport = abortTransport
  }

  stop(): Promise<void> {
    if (this.confirmed) return Promise.resolve()
    if (this.pending) return this.pending
    const operation = this.requestStop().then(accepted => {
      if (accepted !== true) throw new Error('服务端未确认停止请求')
      this.confirmed = true
      this.abortTransport()
    })
    this.pending = operation
    void operation.then(() => { this.pending = undefined }, () => { this.pending = undefined })
    return operation
  }
}