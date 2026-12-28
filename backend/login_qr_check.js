const createOption = require('../util/option.js')
const sessions = require('./minimalmusic_qr_session')

const describeUpstreamError = (error) => {
  if (error == null) return 'Unknown upstream QR login error'
  if (typeof error === 'string') return error
  if (typeof error.message === 'string' && error.message) return error.message

  const body = error.body
  if (body && typeof body.msg === 'string' && body.msg) return body.msg
  if (body && typeof body.message === 'string' && body.message) return body.message
  if (body != null) {
    try { return JSON.stringify(body) } catch (_) {}
  }
  try { return JSON.stringify(error) } catch (_) { return String(error) }
}

module.exports = async (query, request) => {
  const data = { key: query.key, type: 3 }
  const originalCookie = sessions.get(query.key)
  const requestQuery = originalCookie ? { ...query, cookie: originalCookie } : query
  try {
    const result = await request('/api/login/qrcode/client/login', data, createOption(requestQuery))
    const cookies = Array.isArray(result.cookie) ? result.cookie : []
    sessions.update(query.key, cookies)
    return {
      status: 200,
      body: { ...(result.body || {}), cookie: cookies.join(';') },
      cookie: cookies,
    }
  } catch (error) {
    const upstream = error && error.body ? error.body : {}
    const upstreamData = upstream.data && typeof upstream.data === 'object' ? upstream.data : {}
    const challengeCookies = Array.isArray(error && error.cookie) ? error.cookie : []
    const challengeCookie = sessions.update(query.key, challengeCookies) || originalCookie
    const upstreamCode = Number(upstream.code)
    const verifyUrl = typeof upstreamData.verifyUrl === 'string' ? upstreamData.verifyUrl : (typeof upstreamData.url === 'string' ? upstreamData.url : '')
    const message = describeUpstreamError(error)
    console.error('[QR_LOGIN_CHECK_UPSTREAM_ERROR]', {
      status: error && error.status,
      code: Number.isFinite(upstreamCode) ? upstreamCode : null,
      message,
      requiresVerification: upstreamCode === -462 && !!verifyUrl,
    })
    // Preserve NetEase's verification response so the Android TV client can
    // open the official challenge instead of masking it as a generic 502.
    if (upstreamCode === -462 && verifyUrl) {
      return {
        status: 200,
        body: {
          code: -462,
          message: message || '请完成网易云安全验证',
          requiresVerification: true,
          verifyUrl,
          challengeCookie,
          verification: {
            vid: upstreamData.verifyId || upstreamData.vid || '',
            type: upstreamData.verifyType || '',
            token: upstreamData.verifyToken || '',
            evid: upstreamData.params && upstreamData.params.event_id ? upstreamData.params.event_id : '',
            sign: upstreamData.params && upstreamData.params.sign ? upstreamData.params.sign : '',
          },
        },
        cookie: challengeCookies,
      }
    }
    return {
      status: 502,
      body: { code: 502, data: null, msg: 'QR check upstream request failed: ' + message },
      cookie: [],
    }
  }
}
