import { createApp, h, ref } from 'vue'
import MaterialExtractPreview from '@zhishi/web-ui/MaterialExtractPreview.vue'

declare global {
  interface Window {
    __mockExtract?: (file: File, mode: string, offset: number, signal: AbortSignal) => Promise<unknown>
  }
}

const content = ref('')
const title = ref('')
const mode = ref('AUTO')
const busy = ref(false)
const source = ref('')
const autoParse = ref(false)

const App = {
  setup() {
    return () => h('div', [
      h(MaterialExtractPreview, {
        content: content.value,
        title: title.value,
        mode: mode.value,
        busy: busy.value,
        disabled: false,
        extract: (file: File, m: any, offset: number, signal: AbortSignal) =>
          (window.__mockExtract ? window.__mockExtract(file, m, offset, signal) : Promise.resolve({ blocks: [], warnings: [], nextOffset: null })),
        'onUpdate:content': (v: string) => { content.value = v },
        'onUpdate:title': (v: string) => { title.value = v },
        'onUpdate:mode': (v: any) => { mode.value = v },
        'onUpdate:busy': (v: boolean) => { busy.value = v },
        'onAuto-parse': () => { autoParse.value = true },
        'onSource': (v: string) => { source.value = v },
      }),
      h('pre', { id: 'probe' }, JSON.stringify({
        content: content.value, busy: busy.value, mode: mode.value,
        title: title.value, source: source.value, autoParse: autoParse.value,
      })),
    ])
  },
}

createApp(App).mount('#app')
