#!/usr/bin/env bash
# Runs the prompt-version eval: starts the SUT, runs EvalHarness, stops the SUT.
# Needs ANTHROPIC_API_KEY (or a complete eval/cache) and a built project (./mvnw package -DskipTests).
# Usage (from the repo root):  ./eval/run_eval.sh [v1,v2,v3]
set -euo pipefail
PROMPTS="${1:-v1,v2,v3}"

java -jar sut/target/sut-exec.jar --server.port=8081 >/dev/null 2>&1 &
SUT_PID=$!
trap 'kill $SUT_PID' EXIT

for _ in $(seq 1 60); do
  curl -fs http://localhost:8081/actuator/health >/dev/null && break
  sleep 1
done

java -Dloader.main=com.signoff.engine.eval.EvalHarness -jar engine/target/engine.jar \
  --prompts "$PROMPTS" --sut http://localhost:8081 --out eval
