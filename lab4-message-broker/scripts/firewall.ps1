# Run ONCE in an ADMINISTRATOR PowerShell: lets the other computer connect to the broker
# (TCP 8080 for HTTP, 9090 for gRPC) through the Windows firewall.
netsh advfirewall firewall add rule name="Message broker (TCP 8080, 9090)" dir=in action=allow protocol=TCP localport=8080,9090 profile=any
Write-Host "Allowed incoming TCP 8080 and 9090"
