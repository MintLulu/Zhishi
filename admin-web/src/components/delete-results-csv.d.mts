export type DeleteResultExport = { id: string; title: string; className: string; classCode: string; success: boolean; message: string }
export function buildDeleteResultsCsv(items: DeleteResultExport[]): string
