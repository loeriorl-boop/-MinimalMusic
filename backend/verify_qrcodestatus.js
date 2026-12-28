const createOption = require('../util/option.js')

module.exports = async (query, request) => {
  const data = { qrCode: query.qr }
  const options = createOption(query, 'weapi')
  const result = await request('/api/frontrisk/verify/qrcodestatus', data, options)
  return result
}
