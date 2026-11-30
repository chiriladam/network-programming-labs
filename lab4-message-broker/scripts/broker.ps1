# Starts the broker. Data in .\data, tokens in .\tokens.txt, log in .\broker.log.
#   scripts\broker.ps1                  HTTP broker on port 8080 (Part 1)
#   scripts\broker.ps1 -Grpc            gRPC broker on port 9090 (Part 2)
#   scripts\broker.ps1 -Port 8081
param([switch]$Grpc, [int]$Port = 0)
. "$PSScriptRoot\common.ps1"
if ($Grpc) {
    if (-not (Test-Path $GrpcCp)) { & "$PSScriptRoot\build.ps1" -Grpc }
    java -cp $GrpcCp GrpcBroker $(if ($Port) { $Port } else { 9090 })
} else {
    if (-not (Test-Path "$HttpCp\HttpBroker.class")) { & "$PSScriptRoot\build.ps1" }
    java -cp $HttpCp HttpBroker $(if ($Port) { $Port } else { 8080 })
}
