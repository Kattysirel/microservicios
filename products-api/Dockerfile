FROM node:22-bookworm-slim
WORKDIR /app
COPY package.json .
RUN npm install --omit=dev
COPY index.js .
ENV DB_PATH=/app/data/products.db
RUN mkdir -p /app/data
EXPOSE 8003
CMD ["node", "index.js"]
