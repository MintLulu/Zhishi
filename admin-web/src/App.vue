<script setup lang="ts">
import { ref } from 'vue'

const activeTab = ref('材料管理')
const tabs = ['材料管理', '知识点掌握', '班级成员']
</script>

<template>
  <div class="shell">
    <header class="topbar">
      <div class="identity"><span class="mark">知</span><span>智识有方</span></div>
      <div class="account">管理后台 <span class="role">教师 / 管理员</span></div>
    </header>
    <main>
      <section class="heading">
        <div>
          <p class="eyebrow">课程空间 / 当前班级</p>
          <h1>{{ activeTab }}</h1>
        </div>
        <button v-if="activeTab === '材料管理'" class="primary">＋ 添加学习材料</button>
      </section>
      <nav class="tabs" aria-label="管理模块">
        <button v-for="tab in tabs" :key="tab" :class="{ selected: activeTab === tab }" @click="activeTab = tab">{{ tab }}</button>
      </nav>
      <section class="workspace">
        <div class="empty-mark">{{ activeTab === '材料管理' ? 'M' : activeTab === '知识点掌握' ? 'K' : 'C' }}</div>
        <h2>{{ activeTab }}工作区</h2>
        <p>页面框架已就绪，等待 UI 设计稿和 API 契约接入。</p>
      </section>
    </main>
  </div>
</template>
