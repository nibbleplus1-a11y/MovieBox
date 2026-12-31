FROM python:3.12-slim

WORKDIR /app
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY server.py .

ENV PORT=8080 \
    STREAM_PROXY_CHUNK_SIZE=131072 \
    STREAM_PROXY_MAX_CONN=500 \
    STREAM_PROXY_DEFAULT_REFERER=https://sflix.film/

EXPOSE 8080

CMD ["sh", "-c", "uvicorn server:app --host 0.0.0.0 --port ${PORT:-8080} --workers 2 --http httptools --no-access-log"]
