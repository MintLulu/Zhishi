import { fixtureFetch } from './test-fixtures.mjs'
import assert from 'node:assert/strict'
const url=process.env.TEST_URL || 'http://127.0.0.1:8080/api/v1'
async function call(path,token,method='GET',data,status=200) {
  const response=await fixtureFetch(url+path,{method,headers:{...(token?{Authorization:'Bearer '+token}:{}),
    ...(data?{'Content-Type':'application/json'}:{})},body:data?JSON.stringify(data):undefined})
  assert.equal(response.status,status,path+' '+await response.clone().text())
  return response.json()
}
async function account(prefix) {
  return (await call('/auth/register',null,'POST',{username:prefix+'_'+Date.now(),name:'V3验收',password:'Learning-v3-2026'})).token
}
const owner=await account('owner'), other=await account('peer')
const course=await call('/library/courses',owner,'POST',{title:'算法课',description:'课堂资料'})
assert.equal(course.title,'算法课')
assert.equal((await call('/library/courses',other)).length,0)
await call('/library/courses/'+course.id,other,'GET',null,404)
const chapter=await call('/library/courses/'+course.id+'/chapters',owner,'POST',{title:'数据结构'})
const imported={title:'栈',content:'### 栈的特点\n仅在一端插入或移除元素。',points:['栈的特点'],requestId:crypto.randomUUID()}
const material=await call('/library/chapters/'+chapter.id+'/import',owner,'POST',imported)
assert.equal((await call('/library/chapters/'+chapter.id+'/import',owner,'POST',imported)).id,material.id)
await call('/library/chapters/'+chapter.id+'/notes',owner,'POST',{title:'课堂笔记',body:'在栈顶操作'})
await call('/library/chapters/'+chapter.id+'/cards',owner,'POST',{question:'最先出来的是什么？',answer:'最后入栈的元素'})
const library=await call('/library/courses/'+course.id,owner)
assert.equal(library.chapters[0].materials[0].id,material.id)
assert.equal(library.chapters[0].notes.length,1)
assert.equal(library.chapters[0].cards.length,1)
await call('/materials/'+material.id,other,'GET',null,404)
await call('/library/chapters/'+chapter.id+'/notes',other,'POST',{title:'侵入',body:'不应写入'},404)
const recitation=await call('/recitations/draft',owner,'PUT',{
  id:crypto.randomUUID(),materialId:material.id,versionId:material.versionId,mode:'CHALLENGE',text:'栈总在栈顶操作。',
})
await call('/recitations/'+recitation.id+'/follow-up',owner,'GET',null,409)
await call('/recitations/'+recitation.id+'/evaluate',owner,'POST',{revision:recitation.revision})
const questions=await call('/recitations/'+recitation.id+'/follow-up',owner)
assert.ok(questions.length>=2)
await call('/recitations/'+recitation.id+'/follow-up',other,'GET',null,404)
await call('/recitations/'+recitation.id+'/follow-up/'+questions[0].key,owner,'PUT',{answer:'最后进入的最先离开'})
assert.equal((await call('/recitations/'+recitation.id+'/follow-up',owner))[0].answer,'最后进入的最先离开')
await call('/recitations/'+recitation.id+'/complete',owner,'POST',{ratings:['UNSURE']})
const review=(await call('/reviews',owner)).find(row=>row.materialId===material.id)
await call('/reviews/'+review.id+'/preferences',owner,'PUT',{priority:'HIGH',intervals:[2,4,10]})
await call('/reviews/'+review.id+'/preferences',other,'PUT',{priority:'HIGH',intervals:[2,4,10]},404)
assert.deepEqual((await call('/reviews',owner))[0].intervals,[2,4,10])
await call('/reviews/batch',other,'PUT',{ids:[review.id],due:'2027-01-15'},404)
await call('/reviews/batch',owner,'PUT',{ids:[review.id,'ffffffff-ffff-ffff-ffff-ffffffffffff'],due:'2027-01-15'},404)
assert.equal((await call('/reviews',owner))[0].due,review.due)
await call('/reviews/batch',owner,'PUT',{ids:[review.id],due:'2027-01-15',priority:'HIGH'})
assert.equal((await call('/reviews',owner))[0].due,'2027-01-15')
const retried=await call('/recitations/draft',owner,'PUT',{id:crypto.randomUUID(),materialId:material.id,
  versionId:material.versionId,mode:'CHALLENGE',text:'栈顶是唯一的操作端。',reviewId:review.id})
await call('/recitations/'+retried.id+'/evaluate',owner,'POST',{revision:retried.revision})
await call('/recitations/'+retried.id+'/complete',owner,'POST',{ratings:['MASTERED'],keepReview:true})
const current=(await call('/reviews',owner))[0]
const date=new Date((await call('/overview',owner)).today+'T00:00:00Z')
date.setUTCDate(date.getUTCDate()+4)
assert.equal(current.due,date.toISOString().slice(0,10))
assert.equal(current.state,'PENDING')
assert.equal((await call('/library/courses',owner))[0].practicedMaterials,1)
console.log('V3 course isolation, materials, notes, cards, follow-up and review customization passed')
