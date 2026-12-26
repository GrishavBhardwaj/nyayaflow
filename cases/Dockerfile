# Generates the synthetic papers, loads them into a running app, and runs the browser test.
FROM mcr.microsoft.com/playwright:v1.66.1-noble
WORKDIR /tools
COPY cases/package.json .
RUN npm install --no-audit --no-fund
