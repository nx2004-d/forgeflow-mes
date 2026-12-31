FROM python:3.12-slim
COPY requirements.txt /tmp/forgeflow-order-import-requirements.txt
RUN pip install --disable-pip-version-check --no-cache-dir --timeout 60 --retries 4 \
    -r /tmp/forgeflow-order-import-requirements.txt
