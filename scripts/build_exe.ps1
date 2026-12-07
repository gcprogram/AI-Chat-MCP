param([switch]$Clean)
# Baut dist\AI-Chat-MCP.exe (eine Datei, ohne Konsolenfenster) und legt die mitgelieferten Companions daneben.
# Daten (config.json, mcp_servers.json, companions\, chats\, credentials.bin) liegen neben der Exe (chat_app/config.py: APP_DIR).
# Voraussetzung: .venv mit den Paketen aus requirements.txt. Grosse Pakete der Sprach-Werkzeuge (torch, numpy, ...) werden ausgeschlossen.
$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)
$python = ".venv\Scripts\python.exe"
& $python -m pip install --quiet pyinstaller
if ($Clean) { Remove-Item -Recurse -Force build, dist -ErrorAction SilentlyContinue }
$exclude = @("torch", "torchaudio", "torchvision", "numpy", "pandas", "sympy", "scipy", "matplotlib", "networkx", "mpmath",
             "huggingface_hub", "google", "googleapiclient", "lxml", "bs4", "ebooklib", "fpdf", "IPython", "jinja2")
$piArgs = @("--noconfirm", "--onefile", "--windowed", "--name", "AI-Chat-MCP")
foreach ($m in $exclude) { $piArgs += @("--exclude-module", $m) }
# Die MCP-Server (servers\*.py) laufen in der Exe selbst (main.py: "AI-Chat-MCP.exe servers\x.py"): ihre Standardmodule mitnehmen
foreach ($m in @("argparse", "html", "html.parser", "urllib.request", "urllib.parse")) { $piArgs += @("--hidden-import", $m) }
& $python -m PyInstaller @piArgs main.py
if ($LASTEXITCODE -ne 0) { throw "PyInstaller fehlgeschlagen ($LASTEXITCODE)" }
# Mitgelieferte Companions nur kopieren, wenn dort noch keine liegen (eigene Aenderungen nicht ueberschreiben)
if (-not (Test-Path "dist\companions")) { Copy-Item -Recurse companions "dist\companions" }
# Eigene Werkzeug-Konfiguration und die Python-Server (Wetter, Websuche; brauchen ein installiertes Python) mitnehmen, falls dort noch keine liegt.
# Ohne mcp_servers.json legt die Exe beim Start eine mit den Standard-Werkzeugen an (nur Dateizugriff).
if ((Test-Path "mcp_servers.json") -and -not (Test-Path "dist\mcp_servers.json")) { Copy-Item "mcp_servers.json" "dist\mcp_servers.json" }
if (-not (Test-Path "dist\servers")) {
    New-Item -ItemType Directory "dist\servers" | Out-Null
    Copy-Item "servers\*.py" "dist\servers\"
}
Write-Host "Fertig: dist\AI-Chat-MCP.exe"
