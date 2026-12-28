const QRCode = require('qrcode')
const createOption = require('../util/option.js')
const registerAnonymous = require('./register_anonimous')

module.exports = async (query, request) => {
  // The verification endpoint rejects requests without a NetEase session.
  // Create a guest session first and reuse its cookie for the challenge.
  const guest = await registerAnonymous(query, request)
  // Axios Set-Cookie values include attributes (Path, Expires, SameSite).
  // Only send cookie name/value pairs back as a Cookie request header.
  if (!guest || !guest.body || Number(guest.body.code) !== 200) {
    const upstreamCode = guest && guest.body ? guest.body.code : 'unknown'
    const upstreamMessage = guest && guest.body ? (guest.body.msg || guest.body.message || '') : ''
    console.error('[VERIFY_GUEST_SESSION_FAILED]', { code: upstreamCode, message: String(upstreamMessage).slice(0, 180) })
    return { status: 200, body: { code: Number(upstreamCode) || 502, msg: 'NetEase guest session registration failed: ' + String(upstreamMessage).slice(0, 120) } }
  }
  const guestCookie = Array.isArray(guest.cookie)
    ? guest.cookie.map((item) => String(item).split(';', 1)[0].trim()).filter((item) => item.includes('=')).join('; ')
    : ''
  if (!guestCookie) {
    throw { status: 502, body: { code: 502, msg: 'Unable to create NetEase guest session for verification' } }
  }

  const data = {
    verifyConfigId: query.vid,
    verifyType: query.type,
    token: query.token,
    params: JSON.stringify({ event_id: query.evid, sign: query.sign }),
    size: 240,
  }
  const options = createOption({ ...query, cookie: guestCookie }, 'weapi')
  let result
  try {
    result = await request('/api/frontrisk/verify/getqrcode', data, options)
  } catch (error) {
    const body = error && error.body ? error.body : {}
    const code = Number(body.code || error.status || 502)
    const message = String(body.msg || body.message || error.message || 'Unknown NetEase verification error').slice(0, 180)
    console.error('[VERIFY_GET_QR_UPSTREAM_FAILED]', { code, message, hasGuestCookie: !!guestCookie })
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
      guestCookie,
    },
    cookie: guest.cookie || [],
  }
}
