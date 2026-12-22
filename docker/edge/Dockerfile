# One image for the three Python edge roles; Compose picks the module to run.
#   bridge:   python -m rooftwin_edge.bridge
#   replay:   python -m rooftwin_edge.replay
#   recorder: python -m rooftwin_edge.recorder
FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_NO_CACHE_DIR=1
WORKDIR /app
COPY requirements.txt .
RUN pip install -r requirements.txt
COPY rooftwin_edge/ rooftwin_edge/

# Non-root by default. The bridge overrides this in Compose (BlueZ's D-Bus policy).
USER 10001:10001
CMD ["python", "-m", "rooftwin_edge.bridge"]
