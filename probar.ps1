# Pruebas de las 4 APIs. Uso:  .\probar.ps1   (crear datos y probar)   .\probar.ps1 -Ver   (solo consultar)
param([switch]$Ver, [string]$Servidor = "localhost")

function Llamar($metodo, $url, $cuerpo) {
    Write-Host "`n$metodo $url" -ForegroundColor Magenta
    $p = @{ Method = $metodo; Uri = $url; UseBasicParsing = $true }
    if ($cuerpo) { $p.Body = ($cuerpo | ConvertTo-Json -Compress); $p.ContentType = "application/json" }
    try { $r = Invoke-WebRequest @p; Write-Host "$([int]$r.StatusCode)  $($r.Content)"; return ($r.Content | ConvertFrom-Json) }
    catch { Write-Host "Respuesta de error: $($_.Exception.Message) $($_.ErrorDetails.Message)" -ForegroundColor Yellow }
}

$h = "http://$Servidor"
foreach ($puerto in 8000..8003) { $null = Llamar GET "${h}:$puerto/health" }

if (-not $Ver) {
    $correo = "ana$(Get-Random)@mail.com"

    # Usuarios
    $u = Llamar POST "${h}:8000/users" @{ name = "Ana"; email = $correo; password = "1234" }
    $null = Llamar GET "${h}:8000/users/$($u.id)"
    $null = Llamar PUT "${h}:8000/users/$($u.id)" @{ name = "Ana Maria"; email = $correo; password = "1234" }
    $t = Llamar POST "${h}:8000/users" @{ name = "Temporal"; email = "t$correo"; password = "1234" }
    $null = Llamar DELETE "${h}:8000/users/$($t.id)"

    # Autenticacion (la segunda debe fallar con 401)
    $null = Llamar POST "${h}:8001/login" @{ username = "admin"; password = "admin123" }
    $null = Llamar POST "${h}:8001/login" @{ username = "admin"; password = "mala" }

    # Pedidos
    $nuevo = @{ customer = "Ana"; product = "Laptop"; quantity = 1; total = 850 }
    $o = Llamar POST "${h}:8002/orders" $nuevo
    $null = Llamar GET "${h}:8002/orders/$($o.id)"
    $null = Llamar PUT "${h}:8002/orders/$($o.id)" @{ status = "enviado" }
    $t = Llamar POST "${h}:8002/orders" $nuevo
    $null = Llamar DELETE "${h}:8002/orders/$($t.id)"

    # Productos
    $prod = @{ name = "Laptop"; price = 850; description = "14 pulgadas"; stock = 5 }
    $p = Llamar POST "${h}:8003/products" $prod
    $null = Llamar GET "${h}:8003/products/$($p.id)"
    $prod.price = 800
    $null = Llamar PUT "${h}:8003/products/$($p.id)" $prod
    $t = Llamar POST "${h}:8003/products" $prod
    $null = Llamar DELETE "${h}:8003/products/$($t.id)"
}

Write-Host "`n===== DATOS GUARDADOS =====" -ForegroundColor Green
$null = Llamar GET "${h}:8000/users"
$null = Llamar GET "${h}:8001/logs"
$null = Llamar GET "${h}:8002/orders"
$null = Llamar GET "${h}:8003/products"
