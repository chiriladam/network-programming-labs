# Starts a publisher. The token of -Name is taken from tokens.txt, unless -Token or -NoToken is given.
#   scripts\publisher.ps1 -Topic grades -Name teacher                       (broker on this computer)
#   scripts\publisher.ps1 -Broker 192.168.1.5:8080 -Topic news -Name Ana
#   scripts\publisher.ps1 -Topic grades -Name teacher -NoToken              (shows 401)
#   scripts\publisher.ps1 -Topic grades -Name teacher -Token wrong          (shows 401)
#   add -Grpc for Part 2 (default broker localhost:9090)
param([string]$Broker = "", [Parameter(Mandatory = $true)][string]$Topic,
      [Parameter(Mandatory = $true)][string]$Name, [string]$Token = "", [switch]$NoToken, [switch]$Grpc)
. "$PSScriptRoot\common.ps1"
if (-not $Broker) { $Broker = if ($Grpc) { "localhost:9090" } else { "localhost:8080" } }
if (-not $Token -and -not $NoToken) {
    $line = Get-Content tokens.txt | Where-Object { $_ -notmatch '^\s*#' -and ($_ -split '\s+')[1] -eq $Name } | Select-Object -First 1
    if ($line) { $Token = ($line -split '\s+')[0] }
}
$tok = @(); if ($Token) { $tok = @($Token) }
if ($Grpc) {
    if (-not (Test-Path $GrpcCp)) { & "$PSScriptRoot\build.ps1" -Grpc }
    java -cp $GrpcCp GrpcPublisher $Broker $Topic $Name @tok
} else {
    if (-not (Test-Path "$HttpCp\Publisher.class")) { & "$PSScriptRoot\build.ps1" }
    java -cp $HttpCp Publisher $Broker $Topic $Name @tok
}
