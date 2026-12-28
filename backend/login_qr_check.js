const createOption = require('../util/option.js')

const describeUpstreamError = (error) => {
  if (error == null) return 'Unknown upstream QR login error'
  if (typeof error === 'string') return error
  if (typeof error.message === 'string' && error.message) return error.message

  // util/request.js rejects with its response object rather than an Error.
  // The actual upstream reason is therefore stored in error.body.msg.
  const body = error.body
  if (body && typeof body.msg === 'string' && body.msg) {
    const status = error.status ? 'HTTP ' + error.status + ': ' : ''
    return status + body.msg
  }
  if (body && typeof body.message === 'string' && body.message) {
    const status = error.status ? 'HTTP ' + error.status + ': ' : ''
    return status + body.message
  }
  if (body != null) {
    try {
      return 'HTTP ' + (error.status || 'unknown') + ': ' + JSON.stringify(body)
    } catch (_) {}
  }
  try {
    return JSON.stringify(error)
  } catch (_) {
    return String(error)
  }
}

module.exports = async (query, request) => {
  const data = { key: query.key, type: 3 }

  try {
    const result = await request(
      '/api/login/qrcode/client/login',
      data,
      createOption(query),
    )
    const cookies = Array.isArray(result.cookie) ? result.cookie : []
    return {
      status: 200,
      body: {
        ...(result.body || {}),
        cookie: cookies.join(';'),
      },
      cookie: cookies,
    }
  } catch (error) {
    const message = describeUpstreamError(error)
    console.error('[QR_LOGIN_CHECK_UPSTREAM_ERROR]', message)
    return {
      status: 502,
      body: {
        code: 502,
        data: null,
        msg: 'QR check upstream request failed: ' + message,
      },
      cookie: [],
    }
  }
}
