export type RequestGeneration = {
  next(): number
  isCurrent(generation: number): boolean
  invalidate(): number
}

/**
 * Prevents a response from an older view/filter/session from overwriting newer state.
 * The client remains transport-agnostic; callers can add AbortController where supported.
 */
export function createRequestGeneration(): RequestGeneration {
  let current = 0
  return {
    next() {
      return ++current
    },
    isCurrent(generation) {
      return generation === current
    },
    invalidate() {
      return ++current
    },
  }
}
