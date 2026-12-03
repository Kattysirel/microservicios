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

## Arquitectura en AWS

- Imágenes Docker en **Amazon ECR** (un repositorio por servicio).
- Cuatro servicios en **Amazon ECS con AWS Fargate** (clúster `microservicios`), uno por API (puertos 8000-8003).
- Cada API guarda su base SQLite en `/app/data`, montado desde **Amazon EFS** con un punto de acceso propio (`/users`, `/auth`, `/orders`, `/products`).
- Acceso externo por IP pública de cada tarea, controlado por el grupo de seguridad `microservicios-sg`.
- Logs en **CloudWatch** (`/ecs/<servicio>`).
- Definiciones de tarea en la carpeta `aws/`.

## Arquitectura en AWS

- **Imágenes**: 4 repositorios privados en Amazon ECR (`users-api`, `auth-api`, `orders-api`, `products-api`).
- **Cómputo**: clúster de Amazon ECS con AWS Fargate, 1 servicio por microservicio (puertos 8000, 8001, 8002, 8003).
- **Base de datos**: Amazon DynamoDB, una tabla independiente por servicio:
  `users_table` (id), `auth_table` (username), `orders_table` (id), `products_table` (id).
- **Selección de BD**: el mismo código elige la base con variables de entorno:
  - `DB_TYPE=sqlite` (por defecto, local con Docker Compose) o `DB_TYPE=dynamodb` (AWS)
  - `DYNAMODB_TABLE=<nombre de la tabla>`
  - `AWS_REGION=us-east-1`
- **Permisos (IAM)**: `ecsTaskExecutionRole` (descargar imágenes y escribir logs) y `ecsTaskRoleDynamo`
  (rol de la tarea con acceso a DynamoDB). No hay credenciales en el código ni en el repositorio.
- **Logs**: Amazon CloudWatch, grupos `/ecs/<servicio>`.
- **Persistencia**: los datos viven en DynamoDB, por lo que se conservan al reemplazar las tareas de Fargate.

## Ejecución local

```bash
docker compose up --build
```
Usa SQLite con un volumen por servicio. Puertos: users 8000, auth 8001, orders 8002, products 8003.

## Despliegue en AWS

1. Crear las 4 tablas en DynamoDB.
2. Crear el rol de tarea `ecsTaskRoleDynamo` (política AmazonDynamoDBFullAccess_v2).
3. Construir y subir las 4 imágenes a ECR.
4. Registrar las definiciones de tarea de la carpeta `aws/` (variables `DB_TYPE`, `DYNAMODB_TABLE`, `AWS_REGION`).
5. Crear/actualizar los 4 servicios de ECS en Fargate.
