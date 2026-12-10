param(
    [Parameter(Mandatory)][string]$ServerDir,
    [Parameter(Mandatory)][string]$KitDir,
    [string]$Java = 'java',
    [switch]$CheckOnly
)
$ErrorActionPreference = 'Stop'
$server = (Resolve-Path -LiteralPath $ServerDir).Path
$kit = (Resolve-Path -LiteralPath $KitDir).Path
$node = (Get-Command node.exe -CommandType Application | Select-Object -First 1).Source
$javaPath = (Get-Command $Java -CommandType Application | Select-Object -First 1).Source
$javaInfo = (& $javaPath --version | Out-String)
if ($LASTEXITCODE -ne 0 -or $javaInfo -notmatch '(?m)^(openjdk|java) 21(?:[. +]|$)') { throw "Expected Java 21. Found: $javaInfo" }
foreach ($file in @("$server/server.jar", "$kit/manifest.json", "$kit/work/pvp-dual-brain/package-lock.json", "$kit/work/pvp-dual-brain/node_modules/@tensorflow/tfjs/package.json", "$server/plugins/WaveDogNativeControl.jar")) {
    if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { throw "Missing: $file" }
}
Write-Output "Java: $javaPath"
Write-Output "Node: $node"
Write-Output "Server: $server"
Write-Output "Kit: $kit"
if ($CheckOnly) { return }
Push-Location -LiteralPath $server
try {
    & $javaPath "-Dwavedog.workspace=$kit" "-Dwavedog.node=$node" -jar server.jar --nogui
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
