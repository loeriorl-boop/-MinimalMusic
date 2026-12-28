const createOption = require('../util/option.js')
const sessions = require('./minimalmusic_qr_session')
module.exports = async (query, request) => {
  const result = await request('/api/login/qrcode/unikey', { type: 3 }, createOption(query))
  const key = result.body && (result.body.unikey || (result.body.data && result.body.data.unikey))
  if (key) sessions.save(key, result.cookie)
  return { status: 200, body: { data: result.body, code: 200 }, cookie: result.cookie || [] }
}
