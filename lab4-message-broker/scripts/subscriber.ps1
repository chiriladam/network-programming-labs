# Starts a subscriber.
#   scripts\subscriber.ps1 -Topic grades                          (broker on this computer)
#   scripts\subscriber.ps1 -Broker 192.168.1.5:8080 -Topic grades
#   add -Grpc for Part 2 (default broker localhost:9090)
param([string]$Broker = "", [Parameter(Mandatory = $true)][string]$Topic, [switch]$Grpc)
. "$PSScriptRoot\common.ps1"
if (-not $Broker) { $Broker = if ($Grpc) { "localhost:9090" } else { "localhost:8080" } }
if ($Grpc) {
    if (-not (Test-Path $GrpcCp)) { & "$PSScriptRoot\build.ps1" -Grpc }
    java -cp $GrpcCp GrpcSubscriber $Broker $Topic
} else {
    if (-not (Test-Path "$HttpCp\Subscriber.class")) { & "$PSScriptRoot\build.ps1" }
    java -cp $HttpCp Subscriber $Broker $Topic
}
