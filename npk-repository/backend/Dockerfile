FROM python:3.12-slim
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 HOST=0.0.0.0 PORT=8080
WORKDIR /app
COPY v1/index.json /app/v1/index.json
COPY backend/server.py /app/server.py
EXPOSE 8080
USER 10001
CMD ["python", "/app/server.py"]
