// Transport for the inherited V3 scenario scripts. These scenarios assert the
// original business results while test-integration.mjs exercises the native V1 contract.
const tokenClasses = new Map();
const scopeKey = (base, token) => base + '\n' + token;

export async function fixtureClassId(base, token) {
  const code = base === process.env.TEST_OTHER_COHORT_URL
    ? process.env.TEST_OTHER_CLASS_JOIN_CODE : process.env.TEST_CLASS_JOIN_CODE;
  if (!code) throw new Error('Set the isolated test class join code before resolving its scope.');
  const response = await fetch(base + '/admin/classes', {headers:{Authorization:'Bearer ' + token}});
  if (!response.ok) throw new Error('Cannot resolve regression class: HTTP ' + response.status);
  const result = await response.json();
  const target = result.data.find(row => row.joinCode === code && (!row.status || row.status === 'ACTIVE'));
  if (!target) throw new Error('Configured regression class is missing or disabled.');
  return target.id;
}

export async function fixtureFetch(url, init = {}) {
  const path = new URL(url).pathname.replace(/^\/api\/v1/, '');
  const base = url.slice(0, url.indexOf('/api/v1') + '/api/v1'.length);
  const headers = new Headers(init.headers);
  const priorToken = headers.get('Authorization')?.replace(/^Bearer\s+/i, '');
  const priorClass = priorToken && tokenClasses.get(scopeKey(base, priorToken));
  if (priorClass && !headers.has('X-Class-Id')) headers.set('X-Class-Id', priorClass);
  const method = init.method ?? 'GET';
  let body = init.body;
  let credentials;
  if (typeof body === 'string' && ['/auth/register','/auth/login'].includes(path)) {
    credentials = JSON.parse(body);
    body = JSON.stringify({
      account: credentials.username, password: credentials.password,
      ...(path === '/auth/register' ? { displayName: credentials.name } : {})
    });
  }
  const response = await fetch(url,{...init,headers,body});
  if (!response.headers.get('content-type')?.includes('application/json')) return response;
  const result = await response.json();
  let payload = result.code === 'OK' ? result.data : result;
  let status = response.status;

  const registered = path === '/auth/register' && payload?.accepted === true;
  const signedIn = ['/auth/login','/auth/password'].includes(path) && payload?.accessToken;
  if (response.ok && (registered || signedIn)) {
    let classId = headers.get('X-Class-Id') || priorClass;
    if (registered) {
      // Native registration intentionally returns {accepted:true}; inherited V3
      // scenarios still need a session, so authenticate explicitly before joining.
      const login = await fetch(base+'/auth/login',{
        method:'POST',headers:{'Content-Type':'application/json'},
        body:JSON.stringify({account:credentials.username,password:credentials.password})
      });
      if (!login.ok) throw new Error('Fixture login after registration rejected: '+await login.text());
      payload=(await login.json()).data;
      const joinCode = base === process.env.TEST_OTHER_COHORT_URL
        ? process.env.TEST_OTHER_CLASS_JOIN_CODE : process.env.TEST_CLASS_JOIN_CODE;
      if (!joinCode) throw new Error('Set TEST_CLASS_JOIN_CODE and TEST_OTHER_CLASS_JOIN_CODE for test fixtures.');
      const join = await fetch(base+'/classes/join',{
        method:'POST',headers:{Authorization:'Bearer '+payload.accessToken,'Content-Type':'application/json'},
        body:JSON.stringify({joinCode})
      });
      if (!join.ok) throw new Error('Fixture join rejected: '+await join.text());
      classId=(await join.json()).data.class.id;
      status=200;
    }
    if (!classId && payload.user?.role === 'ADMIN') classId = await fixtureClassId(base, payload.accessToken);
    if (classId) tokenClasses.set(scopeKey(base, payload.accessToken), classId);
    payload = {
      ...payload,token:payload.accessToken,
      user:payload.user ? {...payload.user,username:payload.user.account,name:payload.user.displayName,cohort:classId} : payload.user
    };
  }
  if (response.ok && path === '/materials' && method === 'GET') payload = payload.items;
  if (response.ok && ['/materials','/admin/materials'].includes(path) && method === 'POST') status=200;
  if (response.ok && /^\/recitations\/(draft|[^/]+(?:\/(evaluate|complete))?)$/.test(path)
      && typeof payload?.stage === 'string') payload = {...payload,state:payload.stage};
  return new Response(JSON.stringify(payload),{status,headers:response.headers});
}
