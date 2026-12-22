<script setup lang="ts">
import { BookOpen, CheckCircle2, Eye, Flag, Heart, Image as ImageIcon, MessageCircle, Timer } from 'lucide-vue-next'
import { dateLabel } from '../api/client'
import type { Post } from '../types'
import Media from './Media.vue'

defineProps<{post:Post; disabled?:boolean; pending?:boolean}>()
defineEmits<{open:[]; like:[]; hide:[]; restore:[]}>()
</script>

<template>
  <article class="post-card admin-post-card">
    <div class="section-head admin-post-head">
      <div class="post-author"><span class="avatar">{{ post.author[0] || '?' }}</span>
        <span><strong>{{ post.author }}</strong><small>{{ dateLabel(post.created) }}</small></span>
      </div>
      <div class="card-labels">
        <span class="pill tag-button card-course">{{ post.course || '未分类' }}</span>
        <span class="pill blue"><component :is="post.kind==='STUDY'?Timer:BookOpen" :size="15" /> {{ post.kind==='STUDY'?'自习':'复述' }}</span>
        <span v-if="post.visibility==='PRIVATE'" class="pill amber">仅作者可见</span>
        <span v-if="post.state==='HIDDEN'" class="pill amber">已下架</span>
        <span v-else-if="post.state==='WITHDRAWN'" class="pill amber">已撤回</span>
        <span v-else-if="post.visibility!=='PRIVATE'" class="pill green">公开可见</span>
      </div>
    </div>
    <div v-if="post.resultCard" class="result-card">
      <span><CheckCircle2 :size="15" /> {{ post.kind==='STUDY'?'已核验自习':'已完成复述及自评' }}</span>
      <strong>{{ post.resultCard }}</strong>
    </div>
    <p class="pre admin-post-copy">{{ post.text }}</p>
    <div v-if="post.images.length" class="post-images admin-post-images">
      <Media v-for="id in post.images" :key="id" :id="id" :interactive="true" @open="$emit('open')" />
    </div>
    <div v-if="post.tags.length" class="tags">
      <span v-for="item in post.tags" :key="item" class="pill tag-button"># {{ item }}</span>
    </div>
    <div class="admin-post-meta">
      <span><MessageCircle :size="15" /> {{ post.commentCount }} 条评论</span>
      <span><Heart :size="15" /> {{ post.likeCount ?? 0 }} 次点赞</span>
      <span v-if="post.images.length"><ImageIcon :size="15" /> {{ post.images.length }} 张配图</span>
      <span v-if="post.visibility==='PRIVATE'" class="muted">私密内容不开放互动</span>
    </div>
    <div class="card-actions admin-post-actions">
      <button v-if="post.state==='VISIBLE' && post.visibility==='PUBLIC'" class="link" type="button" :aria-pressed="post.liked" :disabled="disabled||pending" @click="$emit('like')"><Heart :size="16" :fill="post.liked?'currentColor':'none'" /> {{ post.liked?'已点赞':'点赞' }} {{ post.likeCount ?? 0 }}</button>
      <button v-if="post.state==='VISIBLE' && post.visibility==='PUBLIC'" class="link" type="button" @click="$emit('open')"><MessageCircle :size="16" /> 评论 {{ post.commentCount }}</button>
      <button class="link" type="button" @click="$emit('open')"><Eye :size="16" /> 查看详情与讨论</button>
      <button v-if="post.state==='VISIBLE' && post.visibility==='PUBLIC' && !disabled" class="danger-link" type="button" @click="$emit('hide')"><Flag :size="16" /> 下架内容</button>
      <button v-if="post.state==='HIDDEN' && !disabled" class="success-link" type="button" @click="$emit('restore')"><Eye :size="16" /> 恢复公开</button>
      <span v-if="post.state==='WITHDRAWN'" class="pill amber">内容已撤回，保留审核证据</span>
    </div>
  </article>
</template>

<style scoped>
.admin-post-card{background:var(--bg-card);padding:16px;margin:0}
.admin-post-head{align-items:flex-start}
.admin-post-head .post-author{display:flex;align-items:center;gap:9px;min-width:0}
.admin-post-head .post-author>span:last-child{display:grid;gap:3px;min-width:0}
.admin-post-head .post-author strong{overflow-wrap:anywhere}
.admin-post-head .post-author small{color:var(--text-secondary)}
.card-labels{display:flex;gap:6px;align-items:center;justify-content:flex-end;flex-wrap:wrap}
.card-course{max-width:180px;overflow-wrap:anywhere;white-space:normal;text-align:left}
.admin-post-copy{margin:13px 0;max-height:240px;overflow:auto}
.admin-post-images{max-width:720px}
.admin-post-meta{display:flex;gap:12px;align-items:center;flex-wrap:wrap;color:var(--text-secondary);font-size:12px;padding-top:11px}
.admin-post-meta span{display:inline-flex;align-items:center;gap:4px}
.admin-post-actions{margin-top:11px;padding-top:10px}
.admin-post-actions button{display:inline-flex;align-items:center;gap:5px}
.danger-link{color:var(--danger-text);background:none;border:0;padding:0;cursor:pointer;font:inherit}
.success-link{color:var(--success-text);background:none;border:0;padding:0;cursor:pointer;font:inherit}
.danger-link:hover,.success-link:hover{text-decoration:underline}
.admin-post-images :deep(.media-button){width:100%}
.admin-post-images :deep(.media-button img){height:150px;object-fit:cover}
.pill.green{background:var(--success-bg);color:var(--success-text)}
@media(max-width:700px){.admin-post-head{display:grid;gap:10px}.card-labels{justify-content:flex-start}.admin-post-card{padding:13px}}
</style>
