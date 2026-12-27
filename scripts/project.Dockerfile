FROM python:3.12-alpine
RUN python -m pip install --disable-pip-version-check --no-cache-dir --only-binary=:all: pytest==8.3.5 pluggy==1.5.0 packaging==24.2 iniconfig==2.1.0
ENV PYTEST_DISABLE_PLUGIN_AUTOLOAD=1 PYTHONDONTWRITEBYTECODE=1
