# Runs the prompt-version eval: starts the SUT, runs EvalHarness, stops the SUT.
# Needs ANTHROPIC_API_KEY (or a complete eval/cache) and a built project (./mvnw package -DskipTests).
# Usage (from the repo root):  ./eval/run_eval.ps1 [-Prompts v1,v2,v3]
param([string]$Prompts = "v1,v2,v3")
$ErrorActionPreference = "Stop"

$sut = Start-Process java -ArgumentList "-jar", "sut/target/sut-exec.jar", "--server.port=8081" -PassThru -WindowStyle Hidden
try {
    for ($i = 0; $i -lt 60; $i++) {
        try { Invoke-RestMethod http://localhost:8081/actuator/health | Out-Null; break } catch { Start-Sleep -Seconds 1 }
    }
    java "-Dloader.main=com.signoff.engine.eval.EvalHarness" -jar engine/target/engine.jar --prompts $Prompts --sut http://localhost:8081 --out eval
} finally {
    Stop-Process -Id $sut.Id -Force
}
