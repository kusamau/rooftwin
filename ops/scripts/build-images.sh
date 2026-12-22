#!/usr/bin/env sh
# Builds the local images. Needs only Docker on the host.
#   twin-api: Maven + Jib in a container writes an image tar, then `docker load` imports it.
#   edge:     ordinary Dockerfile (bridge, replay, recorder).
set -eu
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"

"$ROOT/ops/scripts/mvn-docker.sh" -DskipTests -Dspotless.check.skip -Dcheckstyle.skip \
  -Djib.baseImageCache=/workspace/target/jib-cache/base \
  -Djib.applicationCache=/workspace/target/jib-cache/app \
  package jib:buildTar
docker load -i "$ROOT/apps/twin-api/target/jib-image.tar"
docker build -t rooftwin-edge:lesson-03 "$ROOT/docker/edge"
