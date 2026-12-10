export type ImportRow = {
  rowNo: number
  account: string
  displayName: string
  classCodes: string[]
  classCodesText: string
  localError: string
}

export function splitClassCodes(raw: string): string[]
export function validateImportRows(
  rows: Array<{ rowNo?: number; account?: string; displayName?: string; classCodes?: string[]; classCodesText?: string }>,
): ImportRow[]
export function buildAccountTemplateXlsx(kind: 'TEACHER' | 'STUDENT', zipSync: (files: Record<string, Uint8Array>, opts?: object) => Uint8Array): Uint8Array
export function parseAccountSpreadsheet(
  fileName: string,
  bytes: Uint8Array,
  unzipSync: (data: Uint8Array, opts?: object) => Record<string, Uint8Array>,
): { rows: ImportRow[]; hasHeader: boolean }
