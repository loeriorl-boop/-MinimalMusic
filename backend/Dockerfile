FROM node:22-alpine

RUN apk add --no-cache git
RUN corepack enable

WORKDIR /opt/netease-api
RUN git clone --depth 1 https://github.com/MFC-Creations/NeteaseCloudMusicApi.git .
RUN pnpm install --frozen-lockfile

ENV PORT=3000
EXPOSE 3000

CMD ["node", "app.js"]
