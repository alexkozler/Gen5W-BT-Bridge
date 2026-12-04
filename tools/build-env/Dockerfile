# Linux build environment for the bridge (Ubuntu 24.04, OpenJDK 21, Python 3, zip), the same as
# Shortcut Drawer's and EQ Engine's. Build it once:
#   docker build -t bridge-build tools/build-env
# The builds so far ran in EQ Engine's image, eqengine-build, which has these same packages
# (Ubuntu 24.04.5, OpenJDK 21.0.13, Python 3.12, zip, unzip).
FROM ubuntu:24.04
ENV DEBIAN_FRONTEND=noninteractive
RUN apt-get update \
 && apt-get install -y --no-install-recommends \
        openjdk-21-jdk-headless python3 zip unzip ca-certificates \
 && rm -rf /var/lib/apt/lists/*
WORKDIR /src
