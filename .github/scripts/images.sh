#!/usr/bin/env bash
# Servislerin ve Debezium eklentisinin imajlarını iki mimari için derler; kayıt adresi verilirse gönderir.
# Kullanım: images.sh '["account"]'
#           images.sh '["account"]' ghcr.io/sahip/depo ETİKET...
set -euo pipefail

services=$(jq -r '.[]' <<<"$1")
bake=(docker buildx bake -f compose.yaml -f gitops/debezium-plugin/docker-bake.hcl --set '*.platform=linux/amd64,linux/arm64')

# Önce hepsi derlenir: biri derlenmezse hiçbiri gönderilmez.
# shellcheck disable=SC2086 # servis adları ayrı argümanlardır
"${bake[@]}" $services

if [ $# -gt 1 ]; then
  registry=$2
  for service in $services; do
    for tag in "${@:3}"; do
      bake+=(--set "$service.tags=$registry/$service:$tag")
    done
  done
  # shellcheck disable=SC2086
  "${bake[@]}" --push $services
fi
