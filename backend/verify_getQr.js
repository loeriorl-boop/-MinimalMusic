const QRCode = require('qrcode')
const createOption = require('../util/option.js')

module.exports = async (query, request) => {
  // The verification challenge must use the exact cookie session returned by
  // the -462 login response. A newly registered guest session is unrelated and
  // is rejected by NetEase as 301/un login.
  const challengeCookie = typeof query.cookie === 'string' ? query.cookie.trim() : ''
  if (!challengeCookie) {
    return { status: 200, body: { code: 400, msg: 'Missing original NetEase security challenge session cookie; restart login to obtain a fresh challenge.' } }
  }

  const data = {
    verifyConfigId: query.vid,
    verifyType: query.type,
    token: query.token,
    params: JSON.stringify({ event_id: query.evid, sign: query.sign }),
    size: 240,
  }
  const options = createOption({ ...query, cookie: challengeCookie }, 'weapi')
  let result
  try {
    result = await request('/api/frontrisk/verify/getqrcode', data, options)
  } catch (error) {
    const body = error && error.body ? error.body : {}
    const code = Number(body.code || error.status || 502)
    const message = String(body.msg || body.message || error.message || 'Unknown NetEase verification error').slice(0, 180)
    console.error('[VERIFY_GET_QR_UPSTREAM_FAILED]', { code, message, hasChallengeCookie: !!challengeCookie })
    return { status: 200, body: { code, msg: message, requiresVerification: true } }
  }
  const qrCode = result.body && result.body.data && result.body.data.qrCode
  if (!qrCode) throw { status: 502, body: { code: 502, msg: 'NetEase verification response did not include qrCode' } }

  const qrUrl = 'https://st.music.163.com/encrypt-pages?qrCode='
    + encodeURIComponent(qrCode)
    + '&verifyToken=' + encodeURIComponent(query.token)
    + '&verifyId=' + encodeURIComponent(query.vid)
    + '&verifyType=' + encodeURIComponent(query.type)
    + '&params=' + encodeURIComponent(JSON.stringify({ event_id: query.evid, sign: query.sign }))

  return {
    status: 200,
    body: {
      code: 200,
      data: {
        qrCode,
        qr: qrCode,
        qrurl: qrUrl,
        qrimg: await QRCode.toDataURL(qrUrl),
      },
      challengeCookie,
    },
    cookie: [],
  }
}
