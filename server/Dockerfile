# Build context is the repository root (see docker-compose.yml), so the web app can be copied in.
FROM python:3.13-slim

ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 PIP_NO_CACHE_DIR=1
WORKDIR /srv

COPY server/pyproject.toml ./
COPY server/app ./app
RUN pip install --upgrade pip && pip install ".[dev]"
COPY server/tests ./tests
COPY web ./web

RUN useradd -u 1000 -m printify && mkdir -p /data && chown 1000:1000 /data
USER 1000
VOLUME /data
EXPOSE 8810
CMD ["sh", "-c", "exec uvicorn app.main:app --host ${HOST:-0.0.0.0} --port ${PORT:-8810} --no-access-log"]
