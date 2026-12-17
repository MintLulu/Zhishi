import { reactive } from 'vue'
import { androidNight, observeAndroidTheme, tellAndroid } from './android'
import { api,session } from './api'

export type Preferences = {
  theme:'SYSTEM'|'LIGHT'|'DARK'; fontSize:'NORMAL'|'LARGE'; avatar:'INITIAL'|'BOOK'|'STAR'|'LEAF';
  focusGoal:number; reviewGoal:number; reminders:boolean
}
export type CourseItem={id:string;title:string;archived?:boolean;totalMaterials?:number;practicedMaterials?:number}
export type Task = {
  assignmentState?:string;classDue?:string;personalDue?:string;className?:string;materialId?:string;classId?:string
  id:string; title:string; notes:string; kind:'TASK'|'EXAM'; priority:'HIGH'|'NORMAL'|'LOW';
  due:string|null; done:boolean|number; completedAt:string|null; parentId:string|null; courseId:string|null; course:string|null;
  sourceKind:'REVIEW'|'FEEDBACK'|'CLASS'|null; sourceId:string|null; sourcePost:string|null; revision:number
  recitationId:string|null; studyId:string|null
}
export type Plan={today:string;tasks:Task[]}
const defaults:Preferences={theme:'SYSTEM',fontSize:'NORMAL',avatar:'INITIAL',focusGoal:25,reviewGoal:3,reminders:true}
export const preferences=reactive<Preferences>({...defaults})
export const avatarLabel:Record<Preferences['avatar'],string>={INITIAL:'',BOOK:'书',STAR:'星',LEAF:'叶'}
const matchDark=matchMedia('(prefers-color-scheme: dark)')
export function applyPreferences(value:Preferences=preferences) {
  Object.assign(preferences,value)
  const dark = value.theme === 'DARK' || (value.theme === 'SYSTEM' && (androidNight() ?? matchDark.matches))
  document.documentElement.dataset.theme = dark ? 'dark' : 'light'
  tellAndroid(dark ? 'dark' : 'light')
  document.documentElement.dataset.typeSize=value.fontSize==='LARGE'?'large':'normal'
}
export async function loadPreferences() {
  const owner=session.user?.id
  const value=await api<Preferences>('/settings')
  if(owner===session.user?.id)applyPreferences(value)
}
export function resetPreferences(){applyPreferences(defaults)}
observeAndroidTheme(() => applyPreferences())
matchDark.addEventListener('change',()=>applyPreferences())
// 普通自习在站内其他页面继续计时时，由 App 渲染的悬浮时钟读取这份状态。
export const studyFloater = reactive({ running:false, visible:false, clock:'00:00' })
export function downloadJson(data:unknown,filename:string) {
  const url=URL.createObjectURL(new Blob([JSON.stringify(data,null,2)],{type:'application/json'}))
  const link=document.createElement('a')
  link.href=url;link.download=filename;link.click()
  setTimeout(()=>URL.revokeObjectURL(url),1000)
}
