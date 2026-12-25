FROM python:3.12-slim
WORKDIR /opt/radar
RUN pip install --no-cache-dir paho-mqtt==2.1.0
COPY collector.py index.html ./
CMD ["python","-u","collector.py"]
