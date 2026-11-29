# Microservicios multilenguaje con SQLite y Docker

| Servicio | Lenguaje | Puerto | Base de datos | Volumen |
|---|---|---|---|---|
| users-api | Python (FastAPI) | 8000 | users.db | users_data |
| auth-api | Java 17 | 8001 | auth.db | auth_data |
| orders-api | Go | 8002 | orders.db | orders_data |
| products-api | JavaScript (Express) | 8003 | products.db | products_data |

Cada base de datos se crea sola al iniciar su API. Los servicios no se comunican entre sí.

## Ejecutar
Requisito: Docker Desktop abierto.

    docker compose up -d --build     # construir y levantar
    docker compose ps                # estado
    docker compose logs              # logs
    docker compose down              # detener y eliminar contenedores (los datos se conservan)

No usar `docker compose down -v`, porque borra los volúmenes y los datos.

## Endpoints
Todas las APIs tienen `GET /health`.

| API | Endpoints | Cuerpo JSON |
|---|---|---|
| Users | POST, GET `/users`; GET, PUT, DELETE `/users/{id}` | `{"name","email","password"}` |
| Auth | POST `/login`, POST `/register`, GET `/logs` | `{"username","password"}` |
| Orders | POST, GET `/orders`; GET, PUT, DELETE `/orders/{id}` | crear: `{"customer","product","quantity","total"}`; actualizar: `{"status"}` |
| Products | POST, GET `/products`; GET, PUT, DELETE `/products/{id}` | `{"name","price","description","stock"}` |

Estados de pedido: pendiente, enviado, entregado, cancelado.
Usuario de prueba de Auth: `admin` / `admin123` (solo para la demostración).
Documentación interactiva de Users: http://localhost:8000/docs

## Probar (PowerShell)
    powershell -ExecutionPolicy Bypass -File .\probar.ps1        # crea, consulta, actualiza y elimina
    powershell -ExecutionPolicy Bypass -File .\probar.ps1 -Ver   # solo consulta (para mostrar persistencia)
