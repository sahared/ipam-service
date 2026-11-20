#!/usr/bin/env bash
# Synthesize CloudFormation without deploying. Does not require AWS credentials.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ ! -d node_modules ]]; then
  echo "Installing infra npm dependencies…"
  npm ci
fi

echo "Running cdk synth…"
npx cdk synth "$@"
echo "OK — template written under cdk.out/"
