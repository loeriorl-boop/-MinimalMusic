FROM node:22-alpine

RUN apk add --no-cache git
RUN corepack enable

WORKDIR /opt/netease-api
RUN git clone --depth 1 https://github.com/MFC-Creations/NeteaseCloudMusicApi.git .
RUN pnpm install --frozen-lockfile

# Override the upstream QR checker: its catch block references a block-scoped
# variable and turns upstream failures into a misleading HTTP 404.
COPY minimalmusic_qr_session.js /opt/netease-api/module/minimalmusic_qr_session.js
COPY login_qr_key.js /opt/netease-api/module/login_qr_key.js
COPY login_qr_check.js /opt/netease-api/module/login_qr_check.js
COPY verify_getQr.js /opt/netease-api/module/verify_getQr.js
COPY verify_qrcodestatus.js /opt/netease-api/module/verify_qrcodestatus.js

ENV PORT=3000
EXPOSE 3000

CMD ["node", "app.js"]
