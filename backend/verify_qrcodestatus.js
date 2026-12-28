const createOption = require('../util/option.js')

module.exports = async (query, request) => {
  const data = { qrCode: query.qr }
  const options = createOption(query, 'weapi')
  try {
    const result = await request('/api/frontrisk/verify/qrcodestatus', data, options)
    return result
  } catch (error) {
    const body = error && error.body ? error.body : {}
    const code = Number(body.code || error.status || 502)
    const message = String(body.msg || body.message || error.message || 'Unknown NetEase verification status error').slice(0, 180)
    console.error('[VERIFY_QR_STATUS_UPSTREAM_FAILED]', { code, message, hasCookie: !!query.cookie })
    return { status: 200, body: { code, msg: message } }
  }
}
