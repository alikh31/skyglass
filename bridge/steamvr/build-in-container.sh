#!/bin/bash
# Builds the connector in an Ubuntu 24.04 container (no build tools needed on the host). Run from the repo root.
set -e
docker image inspect skyglass-bridge-build:2 >/dev/null 2>&1 || docker build -q -t skyglass-bridge-build:2 - <<'DF'
FROM ubuntu:24.04
RUN apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq build-essential pkg-config xxd nasm curl unzip ca-certificates patch \
    libvulkan-dev libdrm-dev libva-dev libx11-dev libxrandr-dev && rm -rf /var/lib/apt/lists/*
DF
docker run --rm -u $(id -u):$(id -g) -v "$PWD":/src -w /src/bridge/steamvr skyglass-bridge-build:2 bash -c './build-deps.sh && make -j"${JOBS:-8}" "$@"' -- "$@"
