import { parseCourseware as parseCore, type CoursewareFile } from '../../packages/web-api/courseware'

// Decode in small chunks so forged ZIP sizes cannot trigger an unbounded allocation.
async function unzipArchive(
  bytes: Uint8Array,
  filter: (entry: { name: string; size?: number; originalSize?: number }) => boolean,
): Promise<Record<string, Uint8Array>> {
  const { Unzip, UnzipInflate } = await import('fflate')
  const limit = 25 * 1024 * 1024
  const entries: Record<string, Uint8Array> = Object.create(null)
  const active = new Set<{ terminate(): void }>()
  let total = 0
  let pending = 0
  let failure: unknown
  let failed = false
  const abort = (error: unknown) => {
    if (failed) return
    failed = true
    failure = error
    for (const file of active) file.terminate()
    active.clear()
  }
  const stream = new Unzip(file => {
    // The core reconciles optional data-descriptor sizes with its validated central directory.
    if (failed || !filter({ name: file.name, size: file.size, originalSize: file.originalSize })) return
    active.add(file)
    pending++
    const chunks: Uint8Array[] = []
    let actualBytes = 0
    file.ondata = (error, chunk, final) => {
      if (failed) return
      if (error) {
        abort(new Error('课件压缩包损坏，无法读取。'))
        return
      }
      actualBytes += chunk.length
      total += chunk.length
      if (actualBytes > limit || total > limit) {
        abort(new Error('课件实际解压大小超过 25 MiB，请拆分课件。'))
        return
      }
      chunks.push(chunk)
      if (final) {
        if (file.originalSize !== undefined && actualBytes !== file.originalSize) {
          abort(new Error('课件压缩包实际大小与声明不一致。'))
          return
        }
        const data = new Uint8Array(actualBytes)
        let offset = 0
        for (const part of chunks) {
          data.set(part, offset)
          offset += part.length
        }
        entries[file.name] = data
        chunks.length = 0
        active.delete(file)
        pending--
      }
    }
    file.start()
  })
  stream.register(UnzipInflate)
  try {
    for (let offset = 0; offset < bytes.length && !failed; offset += 4096) {
      const end = Math.min(bytes.length, offset + 4096)
      stream.push(bytes.subarray(offset, end), end === bytes.length)
    }
    if (failed) throw failure
    if (pending) throw new Error('课件压缩包不完整，无法读取。')
    return entries
  } catch (error) {
    abort(error)
    throw failure
  } finally {
    for (const file of active) file.terminate()
  }
}

function trimLineEnds(text: string): string {
  const lines = text.split('\n')
  for (let i = 0; i < lines.length; i++) {
    let end = lines[i].length
    while (end > 0 && (lines[i][end - 1] === ' ' || lines[i][end - 1] === '\t')) end--
    if (end < lines[i].length) lines[i] = lines[i].slice(0, end)
  }
  return lines.join('\n').trim()
}

// Vite resolves the local worker URL against each app's base.

async function extractPdf(bytes: Uint8Array, maxPages: number) {
  const [pdfjs, worker] = await Promise.all([
    import('pdfjs-dist'),
    import('pdfjs-dist/build/pdf.worker.min.mjs?url'),
  ])
  pdfjs.GlobalWorkerOptions.workerSrc = worker.default
  let task: ReturnType<typeof pdfjs.getDocument> | undefined
  const pageLimit = Math.min(80, Math.max(1, Math.floor(maxPages) || 1))
  const maxPageCharacters = 100_000
  const maxCharacters = 1_000_000
  const maxItems = 100_000
  try {
    const options = {
      data: bytes,
      isEvalSupported: false,
      useSystemFonts: true,
      disableFontFace: true,
      useWorkerFetch: false,
      useWasm: false,
      isOffscreenCanvasSupported: false,
      isImageDecoderSupported: false,
    }
    task = pdfjs.getDocument(options)
    task.promise.catch(() => {})
    const passwordRequested = new Promise<never>((_resolve, reject) => {
      task!.onPassword = () => reject(new Error('PDF 已加密或需要密码，请先移除密码后上传。'))
    })
    const pdf = await Promise.race([task.promise, passwordRequested])
    const pages = Math.min(pageLimit, pdf.numPages)
    const chunks: string[] = []
    let characters = 0
    for (let number = 1; number <= pages; number++) {
      const page = await pdf.getPage(number)
      try {
        const text = await page.getTextContent()
        if (text.items.length > maxItems) throw new Error('PDF 单页文字过多，请拆分课件后上传。')
        const lines: string[] = []
        let previousY: number | undefined
        let pageCharacters = 0
        for (const item of text.items) {
          if (!('str' in item)) continue
          const y = item.transform[5] as number
          if (previousY !== undefined && Math.abs(previousY - y) > Math.max(2, Math.abs(item.height) * 0.5)) lines.push('\n')
          pageCharacters += item.str.length + 1
          if (pageCharacters > maxPageCharacters || characters + pageCharacters > maxCharacters) {
            throw new Error('PDF 文字过多，请拆分课件后上传。')
          }
          lines.push(item.str, item.hasEOL ? '\n' : ' ')
          previousY = item.hasEOL ? undefined : y
        }
        const content = trimLineEnds(lines.join(''))
        characters += pageCharacters
        chunks.push(content)
      } finally {
        page.cleanup()
      }
    }
    const content = chunks.join('\n\n').trim()
    if (!content) throw new Error('PDF 未包含可读取文字，可能是扫描件或字体不受支持，请先转换为可复制文字的 PDF。')
    return { content, pages, totalPages: pdf.numPages }
  } catch (error) {
    if (error instanceof Error && (error.name === 'PasswordException' || /password|encrypted/i.test(error.message))) {
      throw new Error('PDF 已加密或需要密码，请先移除密码后上传。')
    }
    if (error instanceof Error && /InvalidPDFException|MissingPDFException|UnknownErrorException/.test(error.name)) {
      throw new Error('PDF 损坏或格式不受支持，请重新导出后上传。')
    }
    throw error
  } finally {
    // Also runs when password input is requested, parsing fails, or a text limit is reached.
    await task?.destroy()
  }
}

export async function parseCourseware(file: CoursewareFile) {
  return parseCore(file, { unzip: unzipArchive, extractPdf })
}
