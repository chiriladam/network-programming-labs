# Builds Part 1 (HTTP, only the JDK) into http\out, or with -Grpc Part 2 into grpc\target\broker-grpc.jar
# (Part 2 downloads Maven, gRPC and protoc the first time: needs internet, about a minute).
#   scripts\build.ps1            scripts\build.ps1 -Grpc
param([switch]$Grpc)
. "$PSScriptRoot\common.ps1"
if ($Grpc) {
    Push-Location grpc
    & .\mvnw.cmd -q package
    $code = $LASTEXITCODE
    Pop-Location
    if ($code -ne 0) { throw "The gRPC build failed" }
    Write-Host "Built $GrpcCp"
} else {
    New-Item -ItemType Directory -Force $HttpCp | Out-Null
    javac -encoding UTF-8 -d $HttpCp ((Get-ChildItem core\*.java) + (Get-ChildItem http\src\*.java)).FullName
    if ($LASTEXITCODE -ne 0) { throw "Compilation failed" }
    Write-Host "Built $HttpCp"
}
