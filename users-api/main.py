# Users API (Python + FastAPI + SQLite)
import hashlib
import os
import sqlite3
from contextlib import closing

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

DB_PATH = os.getenv("DB_PATH", "data/users.db")
os.makedirs(os.path.dirname(DB_PATH) or ".", exist_ok=True)


def query(sql, params=()):
    """Ejecuta SQL y devuelve (filas, ultimo_id, filas_afectadas)."""
    with closing(sqlite3.connect(DB_PATH)) as con:
        con.row_factory = sqlite3.Row
        with con:
            cur = con.execute(sql, params)
            return [dict(r) for r in cur.fetchall()], cur.lastrowid, cur.rowcount


query("""CREATE TABLE IF NOT EXISTS users (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    email TEXT NOT NULL UNIQUE,
    password_hash TEXT NOT NULL)""")


def hash_password(password):
    salt = os.urandom(16)
    digest = hashlib.pbkdf2_hmac("sha256", password.encode(), salt, 100_000)
    return salt.hex() + ":" + digest.hex()


class User(BaseModel):
    name: str = Field(min_length=1)
    email: str = Field(min_length=3)
    password: str = Field(min_length=4)


app = FastAPI(title="Users API")


def find_user(user_id):
    rows, _, _ = query("SELECT id, name, email FROM users WHERE id = ?", (user_id,))
    if not rows:
        raise HTTPException(404, "Usuario no encontrado")
    return rows[0]


@app.get("/health")
def health():
    return {"status": "ok", "service": "users-api"}


@app.post("/users", status_code=201)
def create_user(user: User):
    try:
        _, new_id, _ = query("INSERT INTO users (name, email, password_hash) VALUES (?, ?, ?)",
                             (user.name, user.email, hash_password(user.password)))
    except sqlite3.IntegrityError:
        raise HTTPException(409, "El correo ya existe")
    return find_user(new_id)


@app.get("/users")
def list_users():
    return query("SELECT id, name, email FROM users")[0]


@app.get("/users/{user_id}")
def get_user(user_id: int):
    return find_user(user_id)


@app.put("/users/{user_id}")
def update_user(user_id: int, user: User):
    find_user(user_id)
    try:
        query("UPDATE users SET name = ?, email = ?, password_hash = ? WHERE id = ?",
              (user.name, user.email, hash_password(user.password), user_id))
    except sqlite3.IntegrityError:
        raise HTTPException(409, "El correo ya existe")
    return find_user(user_id)


@app.delete("/users/{user_id}")
def delete_user(user_id: int):
    find_user(user_id)
    query("DELETE FROM users WHERE id = ?", (user_id,))
    return {"message": "Usuario eliminado"}
