# Shared by the scripts: go to the lab folder, find the JDK, make the console UTF-8.
$ErrorActionPreference = "Stop"
Set-Location (Split-Path -Parent $PSScriptRoot)
. "$PSScriptRoot\jdk.ps1" | Out-Null
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
[Console]::InputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8
$HttpCp = "http\out"
$GrpcCp = "grpc\target\broker-grpc.jar"
