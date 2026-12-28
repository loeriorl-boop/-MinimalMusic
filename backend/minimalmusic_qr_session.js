// Short-lived server-side cookie jar for the NetEase QR login flow.
const sessions = new Map()
const TTL_MS = 10 * 60 * 1000
const clean = (items) => (Array.isArray(items) ? items : []).map((item) => String(item).split(';', 1)[0].trim()).filter((item) => item.includes('='))
const merge = (...groups) => {
  const values = new Map()
  for (const item of groups.flatMap(clean)) {
    const index = item.indexOf('=')
    values.set(item.slice(0, index), item.slice(index + 1))
  }
  return [...values.entries()].map(([key, value]) => key + '=' + value).join('; ')
}
module.exports = {
  save(key, cookie) { if (key) sessions.set(String(key), { cookie: merge(cookie), expiresAt: Date.now() + TTL_MS }) },
  get(key) {
    const id = String(key || '')
    const entry = sessions.get(id)
    if (!entry || entry.expiresAt < Date.now()) { sessions.delete(id); return '' }
    return entry.cookie
  },
  update(key, ...groups) {
    const value = merge(this.get(key), ...groups)
    if (key && value) sessions.set(String(key), { cookie: value, expiresAt: Date.now() + TTL_MS })
    return value
  },
}
