/** 材料导入解析预览：对接服务端 POST /api/v1/materials/extract 的分批、去重、取消与错误处理。 */
export type ExtractMode = 'AUTO' | 'HANDWRITING' | 'BOARD'
export type ExtractBlockKind = 'TEXT' | 'OCR' | 'VISION'
export type ExtractBlock = {
  source: string
  kind: ExtractBlockKind
  text: string
  reviewLines: number[]
  confidence: number | null
}
export type ExtractBatch = { blocks: ExtractBlock[]; warnings: string[]; nextOffset: number | null }
export type ExtractBatchFn = (file: File, mode: ExtractMode, offset: number, signal: AbortSignal) => Promise<ExtractBatch>

/** 服务端接受的扩展名（与 MaterialOcr.java 的 DOCUMENTS/IMAGES 保持一致）。 */
export const EXTRACT_ACCEPT =
  '.pdf,.docx,.pptx,.xls,.xlsx,.html,.htm,.epub,.zip,.csv,.json,.xml,.md,.markdown,.txt,.text,.png,.jpg,.jpeg,.webp,.bmp,.gif'

export function isAbort(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError'
}

export class ExtractCancelled extends Error {
  constructor() {
    super('已取消解析')
    this.name = 'ExtractCancelled'
  }
}

/**
 * 按来源顺序拼接块文本，用于校对输入框的初值。
 * 服务端规则（ocr/courseware.py）：同一来源的相邻块是长文本跨批续段，必须直接拼接、保留切分处的空格与换行；
 * 不同来源（页码/工作表/章节/ZIP 路径）是独立内容单元，用单个换行分隔。
 * 这里不做任何 strip/trim，避免改变正文。
 */
export function joinBlocks(blocks: ExtractBlock[]): string {
  let result = ''
  let previousSource: string | undefined
  for (const block of blocks) {
    if (!result) {
      result = block.text
    } else if (block.source && block.source === previousSource) {
      result += block.text
    } else {
      result += '\n' + block.text
    }
    previousSource = block.source
  }
  return result
}

function blockLabel(block: ExtractBlock): string {
  if (!block.source) return block.kind
  return `${block.source} · ${block.kind}`
}

/** 生成块列表的可读来源标签；空来源时回退为类型。 */
export function blockLabels(blocks: ExtractBlock[]): string[] {
  return blocks.map(blockLabel)
}

/**
 * 分批续读状态机：按 offset 覆盖结果（重试不重复追加）、空块仍继续下一批、
 * 失败保留已取得的块与警告并支持从失败 offset 重试、取消时抛出 ExtractCancelled。
 */
export class ExtractRunner {
  private batches = new Map<number, ExtractBatch>()
  private nextOffset = 0
  private running = false
  private failed = ''
  private finished = false

  constructor(
    private readonly file: File,
    private readonly mode: ExtractMode,
    private readonly batch: ExtractBatchFn,
  ) {}

  get blocks(): ExtractBlock[] {
    return [...this.batches.values()].flatMap(item => item.blocks)
  }

  get warnings(): string[] {
    return [...this.batches.values()].flatMap(item => item.warnings)
  }

  get busy(): boolean {
    return this.running
  }

  get error(): string {
    return this.failed
  }

  get done(): boolean {
    return this.finished
  }

  get offset(): number {
    return this.nextOffset
  }

  /** 运行直至完成；抛出错误时保留已成功批次的块与警告，重试会从失败 offset 续读。 */
  async run(
    signal?: AbortSignal,
    onBatch?: (state: { offset: number; blocks: ExtractBlock[]; warnings: string[]; nextOffset: number | null }) => void,
  ): Promise<void> {
    if (this.finished) return
    this.running = true
    this.failed = ''
    try {
      for (;;) {
        if (signal?.aborted) throw new ExtractCancelled()
        const result = await this.batch(this.file, this.mode, this.nextOffset, signal as AbortSignal)
        if (signal?.aborted) throw new ExtractCancelled()
        // 按 offset 覆盖：同一 offset 重试时替换旧结果，避免重复追加。
        this.batches.set(this.nextOffset, result)
        onBatch?.({ offset: this.nextOffset, blocks: this.blocks, warnings: this.warnings, nextOffset: result.nextOffset })
        if (result.nextOffset == null) {
          this.finished = true
          return
        }
        if (result.nextOffset <= this.nextOffset) {
          throw new Error('续读位置异常，请更换文件后重试。')
        }
        this.nextOffset = result.nextOffset
      }
    } catch (error) {
      if (error instanceof ExtractCancelled || isAbort(error)) {
        this.running = false
        throw error
      }
      this.failed = error instanceof Error ? error.message : '解析失败，请稍后重试。'
      this.running = false
      throw error
    } finally {
      this.running = false
    }
  }
}
