<script setup lang="ts">
import { computed } from 'vue'
import { parseMarkdown } from '../../../packages/web-api/markdown'

const props = defineProps<{ content: string; compact?: boolean }>()
const blocks = computed(() => parseMarkdown(props.content))
</script>

<template>
  <div class="md-view" :class="{ compact }">
    <template v-for="(block, index) in blocks" :key="index">
      <h1 v-if="block.kind === 'heading' && block.level === 1">
        <template v-for="(token, i) in block.tokens" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
      </h1>
      <h2 v-else-if="block.kind === 'heading' && block.level === 2">
        <template v-for="(token, i) in block.tokens" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
      </h2>
      <h3 v-else-if="block.kind === 'heading' && block.level === 3">
        <template v-for="(token, i) in block.tokens" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
      </h3>
      <h4 v-else-if="block.kind === 'heading'">
        <template v-for="(token, i) in block.tokens" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
      </h4>
      <p v-else-if="block.kind === 'paragraph'" class="md-p">
        <template v-for="(token, i) in block.tokens" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
      </p>
      <ol v-else-if="block.kind === 'list' && block.ordered" class="md-list">
        <li v-for="(item, li) in block.items" :key="li">
          <template v-for="(token, i) in item" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
        </li>
      </ol>
      <ul v-else-if="block.kind === 'list'" class="md-list">
        <li v-for="(item, li) in block.items" :key="li">
          <template v-for="(token, i) in item" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
        </li>
      </ul>
      <blockquote v-else-if="block.kind === 'quote'" class="md-quote">
        <p v-for="(line, qi) in block.lines" :key="qi">
          <template v-for="(token, i) in line" :key="i"><strong v-if="token.kind === 'strong'">{{ token.text }}</strong><em v-else-if="token.kind === 'em'">{{ token.text }}</em><code v-else-if="token.kind === 'code'">{{ token.text }}</code><template v-else>{{ token.text }}</template></template>
        </p>
      </blockquote>
      <pre v-else-if="block.kind === 'code'" class="md-code"><small v-if="block.lang" class="md-lang">{{ block.lang }}</small><code>{{ block.text }}</code></pre>
      <hr v-else-if="block.kind === 'hr'" class="md-hr" />
    </template>
  </div>
</template>

<style scoped>
.md-view { color: var(--text-primary); line-height: 1.72; font-size: 14px; overflow-wrap: anywhere; word-break: break-word; }
.md-view.compact { font-size: 13.5px; line-height: 1.65; }
.md-view > :first-child { margin-top: 0; }
.md-view > :last-child { margin-bottom: 0; }
.md-view h1 { font-size: 1.25em; font-weight: 750; color: var(--text-primary); margin: .9rem 0 .45rem; padding-bottom: .3rem; border-bottom: 1px solid var(--separator); }
.md-view h2 { font-size: 1.12em; font-weight: 700; color: var(--text-primary); margin: .85rem 0 .4rem; }
.md-view h3, .md-view h4 { font-size: 1.02em; font-weight: 700; color: var(--brand-deep-2); margin: .7rem 0 .35rem; }
.md-p { margin: .5rem 0; white-space: pre-wrap; }
.md-list { margin: .5rem 0; padding-left: 1.35rem; }
.md-list li { margin: .25rem 0; }
.md-view code { font-family: "Cascadia Code", "JetBrains Mono", Consolas, monospace; font-size: .88em; background: var(--brand-soft); color: var(--brand-deep); padding: .12rem .35rem; border-radius: 5px; }
.md-quote { margin: .6rem 0; padding: .5rem .85rem; border-left: 3px solid var(--brand); background: var(--brand-soft); border-radius: 0 8px 8px 0; color: var(--text-secondary); }
.md-quote p { margin: .2rem 0; }
.md-code { position: relative; margin: .65rem 0; padding: .75rem .9rem; border-radius: 10px; background: #1c1c1e; color: #f2f2f7; overflow-x: auto; font-size: 12.5px; line-height: 1.55; }
.md-code code { background: transparent; color: inherit; padding: 0; font-size: inherit; }
.md-lang { display: block; margin-bottom: .35rem; font-size: 11px; text-transform: uppercase; letter-spacing: .04em; color: #aadfcc; }
.md-hr { border: 0; border-top: 1px solid var(--separator); margin: .85rem 0; }
</style>
