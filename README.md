# Microservicios con SQLite y Docker

Repositorio: https://github.com/Kattysirel/microservicios

| API | Lenguaje | Puerto | Base de datos | Volumen |
|---|---|---|---|---|
| Usuarios | Python | 8000 | users.db | users_data |
| Autenticación | Java | 8001 | auth.db | auth_data |
| Pedidos | Go | 8002 | orders.db | orders_data |
| Productos | JavaScript | 8003 | products.db | products_data |

## Ejecutar

Con Docker Desktop abierto, en esta carpeta:

```
docker compose up -d --build
docker compose ps
docker compose logs
docker compose down
```

Los datos se conservan después de `docker compose down`. La opción `-v` los borra.

## Probar (PowerShell)

Usuarios

```powershell
irm http://localhost:8000/users -Method Post -ContentType application/json -Body '{"name":"Ana","email":"ana@mail.com","password":"1234"}'
irm http://localhost:8000/users
irm http://localhost:8000/users/1
irm http://localhost:8000/users/1 -Method Put -ContentType application/json -Body '{"name":"Ana Maria","email":"ana@mail.com","password":"1234"}'
irm http://localhost:8000/users/1 -Method Delete
```

Autenticación (una contraseña incorrecta responde 401; usuario inicial: admin / admin123)

```powershell
irm http://localhost:8001/health
irm http://localhost:8001/register -Method Post -ContentType application/json -Body '{"username":"ana","password":"1234"}'
irm http://localhost:8001/credentials
irm http://localhost:8001/credentials/ana -Method Put -ContentType application/json -Body '{"password":"5678"}'
irm http://localhost:8001/login -Method Post -ContentType application/json -Body '{"username":"ana","password":"5678"}'
irm http://localhost:8001/credentials/ana -Method Delete
irm http://localhost:8001/logs
```

Pedidos (estados: pendiente, enviado, entregado, cancelado)

```powershell
irm http://localhost:8002/orders -Method Post -ContentType application/json -Body '{"customer":"Ana","product":"Laptop","quantity":1,"total":850}'
irm http://localhost:8002/orders
irm http://localhost:8002/orders/1
irm http://localhost:8002/orders/1 -Method Put -ContentType application/json -Body '{"status":"enviado"}'
irm http://localhost:8002/orders/1 -Method Delete
```

Productos

```powershell
irm http://localhost:8003/products -Method Post -ContentType application/json -Body '{"name":"Laptop","price":850,"description":"14 pulgadas","stock":5}'
irm http://localhost:8003/products
irm http://localhost:8003/products/1
irm http://localhost:8003/products/1 -Method Put -ContentType application/json -Body '{"name":"Laptop","price":800,"description":"14 pulgadas","stock":5}'
irm http://localhost:8003/products/1 -Method Delete
```

## Persistencia

Crear un registro, ejecutar `docker compose down` y `docker compose up -d`, y consultarlo de nuevo.
