const keys = ['owner', 'resourceType', 'resourceId', 'revision', 'accessScope'];
const refKey = ref => JSON.stringify(keys.map(k => ref?.[k]));
const validRef = ref => ref && typeof ref === 'object' && !Array.isArray(ref) && Object.keys(ref).length === keys.length && keys.every(k => typeof ref[k] === 'string' && ref[k].length > 0);
function createContentAccess({ baseUrl = require('../config/environment').aiInternalUrl, token = require('../integration/serviceTokenClient').getServiceToken, fetchImpl = fetch, timeoutMs = 1800 } = {}) {
  return async function check(refs, subjectId) {
    if (!Array.isArray(refs) || refs.length < 1 || refs.length > 100 || !refs.every(validRef)) throw new Error('Invalid refs');
    const controller = new AbortController();
    let timer;
    try {
      const timeout = new Promise((_, reject) => { timer = setTimeout(() => { controller.abort(); reject(new Error('timeout')); }, timeoutMs); });
      return await Promise.race([(async () => {
        const jwt = await token('ai-service', 'ai:content-access:check');
        if (controller.signal.aborted) throw new Error('timeout');
        const response = await fetchImpl(new URL('/internal/v1/content-access-checks', baseUrl), { method: 'POST', headers: { Authorization: `Bearer ${jwt}`, 'Content-Type': 'application/json' }, body: JSON.stringify({ refs, subjectId }), signal: controller.signal });
        if (!response.ok) throw new Error('unavailable');
        const data = await response.json();
        if (!data || Object.keys(data).sort().join(',') !== 'checkedAt,results' || typeof data.checkedAt !== 'string' || !Number.isFinite(Date.parse(data.checkedAt)) || !Array.isArray(data.results) || data.results.length !== refs.length) throw new Error('invalid');
        const remaining = refs.map(refKey);
        for (const item of data.results) {
          if (!item || Object.keys(item).sort().join(',') !== 'available,reasonCode,ref' || !validRef(item.ref) || typeof item.available !== 'boolean' || (item.available ? item.reasonCode !== null : !['WITHDRAWN', 'DELETED', 'FORBIDDEN', 'UNKNOWN'].includes(item.reasonCode))) throw new Error('invalid');
          const i = remaining.indexOf(refKey(item.ref));
          if (i < 0) throw new Error('invalid');
          remaining.splice(i, 1);
        }
        return data.results;
      })(), timeout]);
    } finally { clearTimeout(timer); controller.abort(); }
  };
}
async function checkMessages(rows, check, subjectId) {
  const refs = [...new Map(rows.flatMap(row => Array.isArray(row.content_access_refs) ? row.content_access_refs : []).map(ref => [refKey(ref), ref])).values()];
  const decisions = new Map();
  if (refs.length && !check) check = createContentAccess();
  for (let i = 0; i < refs.length; i += 100) {
    const batch = refs.slice(i, i + 100);
    try { for (const result of await check(batch, subjectId)) decisions.set(refKey(result.ref), result.available ? 'AVAILABLE' : result.reasonCode === 'UNKNOWN' ? 'UNVERIFIED' : 'REDACTED'); }
    catch { for (const ref of batch) decisions.set(refKey(ref), 'UNVERIFIED'); }
  }
  return new Map(rows.map(row => {
    const values = Array.isArray(row.content_access_refs) ? row.content_access_refs.map(ref => decisions.get(refKey(ref)) || 'UNVERIFIED') : row.content_access_refs == null ? [] : ['UNVERIFIED'];
    return [row.id, values.includes('REDACTED') ? 'REDACTED' : values.includes('UNVERIFIED') ? 'UNVERIFIED' : 'AVAILABLE'];
  }));
}
module.exports = { createContentAccess, checkMessages };
