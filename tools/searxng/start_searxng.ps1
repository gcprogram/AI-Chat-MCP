# Startet SearXNG (Docker) fuer die Websuche. Voraussetzung: Docker Desktop laeuft.
# Beim ersten Start entsteht .env mit einem zufaelligen Schluessel (gitignored). Danach startet Docker den Dienst mit dem PC neu (restart: unless-stopped).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot
if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw "Docker fehlt: Docker Desktop installieren und starten (https://www.docker.com/products/docker-desktop/)." }
if (-not (Test-Path ".env")) {
    $bytes = New-Object byte[] 32
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    "SEARXNG_SECRET=" + (($bytes | ForEach-Object { $_.ToString("x2") }) -join "") | Set-Content -Encoding ascii ".env"
}
docker compose up -d
if ($LASTEXITCODE -ne 0) { throw "docker compose fehlgeschlagen ($LASTEXITCODE)" }
Start-Sleep 5
try {
    $r = Invoke-RestMethod "http://127.0.0.1:8888/search?q=test&format=json" -TimeoutSec 20
    Write-Host ("SearXNG laeuft: {0} Treffer fuer 'test'. Adresse fuer die App: http://<IP dieses PCs>:8888" -f $r.results.Count)
} catch {
    Write-Host "SearXNG antwortet noch nicht (erster Start laedt das Abbild). In einer Minute erneut pruefen: http://127.0.0.1:8888"
}
