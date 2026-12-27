// Restrict retries to failures while establishing the HTTPS connection.
// No response, stream, model or workspace retries.
export function connectRetry(fetchOnce, log) {
  return async (input, init) => {
    const url = typeof input === 'string' ? input : input?.url ?? input?.href
    if (url !== 'https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions'
        || typeof init?.body !== 'string') return fetchOnce(input,init)
    for (let attempt=1; ; attempt++) {
      try {
        return await fetchOnce(input,init)
      } catch (error) {
        const cause = error.cause
        const code = cause?.code
        const beforeSend = ['UND_ERR_CONNECT_TIMEOUT','EAI_AGAIN','ECONNREFUSED'].includes(code)
          || (code==='ETIMEDOUT' && cause.syscall==='connect')
        if (!beforeSend || attempt >= 3 || init.signal?.aborted) throw error
        log({connectRetry:attempt,code})
      }
    }
  }
}

export function errorCategory(message) {
  if (!message) return undefined
  const status = message.match(/^(?:HTTP\s+)?([45]\d\d)\b/i)?.[1]
  if (status) return 'provider HTTP '+status
  if (/timeout|timed out/i.test(message)) return 'provider timeout'
  if (/connection|fetch failed/i.test(message)) return 'provider connection failure'
  return 'provider request failed'
}
