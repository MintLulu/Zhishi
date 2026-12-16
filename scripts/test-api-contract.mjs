import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('..', import.meta.url))
const source = async (...parts) => readFile(resolve(root, ...parts), 'utf8')
const [authService, authController, preferences, adminApp, integration, openapi] = await Promise.all([
  source('server', 'src', 'main', 'java', 'cn', 'zhishi', 'account', 'AuthService.java'),
  source('server', 'src', 'main', 'java', 'cn', 'zhishi', 'account', 'AuthController.java'),
  source('server', 'src', 'main', 'java', 'cn', 'zhishi', 'workspace', 'Preferences.java'),
  source('admin-web', 'src', 'App.vue'),
  source('scripts', 'test-integration.mjs'),
  source('docs', '架构设计', 'openapi.yaml'),
])

assert.match(authController, /@PostMapping\("\/auth\/register"\)/)
assert.match(authService, /Map\.of\("accepted", true\)/)
assert.match(openapi, /\/auth\/register:/)
assert.match(openapi, /RegistrationAccepted:/)
assert.match(integration, /await api\('\/auth\/login'/)
assert.match(preferences, /@DeleteMapping\("\/sessions"\)/)
assert.match(adminApp, /api<\{ revoked: number \}>\('\/settings\/sessions', 'DELETE'\)/)
assert.doesNotMatch(adminApp, /api<\{ revoked: number \}>\('\/sessions', 'DELETE'\)/)
assert.match(openapi, /\/settings\/sessions:/)
assert.match(openapi, /\/ready:/)
for (const path of ['/posts/{id}/visibility:', '/comments/{id}/visibility:', '/comments/{id}:']) {
  assert.match(openapi, new RegExp(path.replaceAll('{', '\\{').replaceAll('}', '\\}')))
}
const circle = await source('server', 'src', 'main', 'java', 'cn', 'zhishi', 'social', 'Circle.java')
for (const mapping of ['@PutMapping("/posts/{id}/visibility")', '@PutMapping("/comments/{id}/visibility")', '@DeleteMapping("/comments/{id}")']) {
  assert.ok(circle.includes(mapping), `Circle.java is missing ${mapping}`)
}
const admin = await source('server', 'src', 'main', 'java', 'cn', 'zhishi', 'admin', 'Admin.java')
for (const path of ['/admin/admins:', '/admin/admins/{id}:', '/admin/admins/{id}/classes:', '/admin/classes/{classId}:', '/admin/global/materials:', '/admin/global/materials/batch-delete:']) {
  assert.match(openapi, new RegExp(path.replaceAll('{', '\\{').replaceAll('}', '\\}')))
}
for (const mapping of ['@GetMapping("/admins")', '@PutMapping("/admins/{id}")', '@PutMapping("/admins/{id}/classes")', '@PutMapping("/classes/{classId}")', '@DeleteMapping("/classes/{classId}")']) {
  assert.ok(admin.includes(mapping), `Admin.java is missing ${mapping}`)
}

console.log('API contract sanity checks passed')
