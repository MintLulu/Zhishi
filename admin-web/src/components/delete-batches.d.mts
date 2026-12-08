export type BatchDeleteItemResult = { id: string; success: boolean; message: string }
export type BatchDeleteItem = { id: string }
export function runDeleteBatches<T extends BatchDeleteItem>(
  items: T[],
  request: (ids: string[]) => Promise<{ items?: BatchDeleteItemResult[] }>,
  describeError?: (error: unknown) => string,
): Promise<BatchDeleteItemResult[]>
