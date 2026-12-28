const createOption = require('../util/option.js')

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
    // The previous upstream handler referenced "result" inside catch,
    // although it was block-scoped to try. That threw a ReferenceError,
    // which the API server disguised as HTTP 404 Not Found.
    const message =
      error && typeof error.message === 'string'
        ? error.message
        : 'Unknown upstream QR login error'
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
