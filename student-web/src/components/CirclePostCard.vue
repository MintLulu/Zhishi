<script setup lang="ts">
import { Bookmark, BookOpen, CheckCircle2, Heart, MessageCircle, Timer } from 'lucide-vue-next'
import { dateLabel } from '../api'
import type { CirclePost } from '../circle-types'
import Media from './Media.vue'

defineProps<{post:CirclePost; likesEnabled:boolean; bookmarksEnabled?:boolean; pending:boolean}>()
defineEmits<{ open:[]; tag:[string]; course:[string]; like:[]; bookmark:[] }>()
</script>

<template>
  <article class="post-card">
    <div class="section-head">
      <div class="post-author"><span class="avatar">{{ post.author[0] }}</span>
        <span><strong>{{ post.author }}</strong><small>{{ dateLabel(post.created) }}</small></span>
      </div>
      <div class="card-labels">
        <button class="pill tag-button card-course" @click="$emit('course',post.course)">{{ post.course }}</button>
        <span class="pill blue"><component :is="post.kind==='STUDY'?Timer:BookOpen" :size="15" /> {{ post.kind==='STUDY'?'自习':'复述' }}</span>
        <span v-if="post.visibility==='PRIVATE' && post.state==='VISIBLE'" class="pill amber">仅自己可见</span>
      </div>
    </div>
    <div v-if="post.resultCard" class="result-card">
      <span><CheckCircle2 :size="15" /> {{ post.kind==='STUDY'?'已核验自习':'已完成复述及自评' }}</span>
      <strong>{{ post.resultCard }}</strong>
    </div>
    <p class="pre">{{ post.text }}</p>
    <div v-if="post.images.length && post.state==='VISIBLE'" class="post-images"><Media v-for="id in post.images" :key="id" :id="id" :interactive="true" @open="$emit('open')" /></div>
    <div v-if="post.tags.length" class="tags"><button v-for="item in post.tags" :key="item" class="pill tag-button" @click="$emit('tag',item)"># {{ item }}</button></div>
    <div class="card-actions">
      <template v-if="post.state==='VISIBLE'">
        <button v-if="post.visibility!=='PRIVATE'" class="link" @click="$emit('open')"><MessageCircle :size="17" /> {{ post.commentCount }} 条评论</button>
        <button v-if="post.visibility!=='PRIVATE' && (likesEnabled||post.liked)" class="link" :aria-pressed="post.liked" :disabled="pending" @click="$emit('like')"><Heart :size="16" :fill="post.liked?'currentColor':'none'" /> {{ post.liked?'已点赞':'点赞' }} {{ post.likeCount }}</button>
        <span v-if="post.visibility==='PRIVATE'" class="pill">仅自己可见，不开放互动</span><button v-else-if="bookmarksEnabled!==false || post.saved" class="link" :aria-pressed="post.saved" :disabled="pending" @click="$emit('bookmark')"><Bookmark :size="16" :fill="post.saved?'currentColor':'none'" /> {{ post.saved?'已收藏':'收藏' }}</button>
      </template>
      <span v-else class="pill amber">{{ post.state==='HIDDEN'?'已下架':'已撤回' }}</span>
    </div>
  </article>
</template>

<style scoped>
.card-labels,.card-actions{display:flex;gap:6px 10px;align-items:center;flex-wrap:wrap}
.card-labels{justify-content:flex-end;min-width:0}
.card-course{max-width:180px;overflow-wrap:anywhere;white-space:normal;text-align:left}
.card-actions{margin-top:12px;padding-top:9px;border-top:1px solid var(--line)}
.card-actions .link[aria-pressed=true]{color:#087f82}
.result-card{
  display:grid;gap:6px;padding:12px 15px;margin-top:13px;
  border:1px solid #c3e4e6;border-left:4px solid #0e8b85;border-radius:12px;
  background:linear-gradient(135deg,#ecf8f8,#f7fcfd 75%);
  box-shadow:inset 0 1px 0 #ffffffc0;overflow-wrap:anywhere;
}
.result-card span{display:flex;gap:5px;align-items:center;color:#0e6c70;font-size:12px;font-weight:650}
.result-card strong{font-size:14.5px;color:#123341}
</style>
