FROM python:3.12-slim
WORKDIR /srv
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt && useradd -r -u 10001 panel && mkdir /data && chown panel /data
COPY app app
COPY agent agent
COPY VERSION VERSION
USER panel
ENV PANEL_DB=/data/panel.db
EXPOSE 8081
CMD ["uvicorn", "app.web:get_app", "--factory", "--host", "0.0.0.0", "--port", "8081", "--proxy-headers"]
