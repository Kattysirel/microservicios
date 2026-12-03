import hashlib
import os
import sqlite3
from contextlib import closing

from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field

# DB_TYPE=sqlite (local, por defecto) o dynamodb (AWS)
DB_TYPE = os.getenv("DB_TYPE", "sqlite").lower()
DB_PATH = os.getenv("DB_PATH", "data/users.db")
TABLE_NAME = os.getenv("DYNAMODB_TABLE", "users_table")


class DuplicateEmail(Exception):
    pass


class SqliteRepo:
    def __init__(self):
        os.makedirs(os.path.dirname(DB_PATH) or ".", exist_ok=True)
        self._q("""CREATE TABLE IF NOT EXISTS users (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL,
            email TEXT NOT NULL UNIQUE,
            password_hash TEXT NOT NULL)""")

    def _q(self, sql, params=()):
        with closing(sqlite3.connect(DB_PATH)) as con:
            con.row_factory = sqlite3.Row
            with con:
                cur = con.execute(sql, params)
                return [dict(r) for r in cur.fetchall()], cur.lastrowid

    def create(self, name, email, password_hash):
        try:
            _, new_id = self._q("INSERT INTO users (name, email, password_hash) VALUES (?, ?, ?)",
                                (name, email, password_hash))
        except sqlite3.IntegrityError:
            raise DuplicateEmail()
        return self.get(new_id)

    def list(self):
        return self._q("SELECT id, name, email FROM users")[0]

    def get(self, user_id):
        rows, _ = self._q("SELECT id, name, email FROM users WHERE id = ?", (user_id,))
        return rows[0] if rows else None

    def update(self, user_id, name, email, password_hash):
        try:
            self._q("UPDATE users SET name = ?, email = ?, password_hash = ? WHERE id = ?",
                    (name, email, password_hash, user_id))
        except sqlite3.IntegrityError:
            raise DuplicateEmail()
        return self.get(user_id)

    def delete(self, user_id):
        self._q("DELETE FROM users WHERE id = ?", (user_id,))


class DynamoRepo:
    """Tabla users_table: clave de particion 'id' (Number). El item id=0 guarda el contador."""

    def __init__(self):
        import boto3
        region = os.getenv("AWS_REGION") or os.getenv("AWS_DEFAULT_REGION") or "us-east-1"
        self.table = boto3.resource("dynamodb", region_name=region).Table(TABLE_NAME)

    @staticmethod
    def _clean(item):
        return {"id": int(item["id"]), "name": item["name"], "email": item["email"]}

    def _scan(self):
        items, kwargs = [], {}
        while True:
            resp = self.table.scan(**kwargs)
            items += [i for i in resp.get("Items", []) if int(i["id"]) > 0]
            if "LastEvaluatedKey" not in resp:
                return items
            kwargs["ExclusiveStartKey"] = resp["LastEvaluatedKey"]

    def _next_id(self):
        resp = self.table.update_item(Key={"id": 0}, UpdateExpression="ADD seq :one",
                                      ExpressionAttributeValues={":one": 1}, ReturnValues="UPDATED_NEW")
        return int(resp["Attributes"]["seq"])

    def _email_taken(self, email, except_id=None):
        return any(i["email"] == email and int(i["id"]) != except_id for i in self._scan())

    def create(self, name, email, password_hash):
        if self._email_taken(email):
            raise DuplicateEmail()
        new_id = self._next_id()
        self.table.put_item(Item={"id": new_id, "name": name, "email": email, "password_hash": password_hash})
        return self.get(new_id)

    def list(self):
        return sorted((self._clean(i) for i in self._scan()), key=lambda u: u["id"])

    def get(self, user_id):
        if user_id <= 0:
            return None
        item = self.table.get_item(Key={"id": user_id}).get("Item")
        return self._clean(item) if item else None

    def update(self, user_id, name, email, password_hash):
        if self._email_taken(email, except_id=user_id):
            raise DuplicateEmail()
        self.table.put_item(Item={"id": user_id, "name": name, "email": email, "password_hash": password_hash})
        return self.get(user_id)

    def delete(self, user_id):
        self.table.delete_item(Key={"id": user_id})


repo = DynamoRepo() if DB_TYPE == "dynamodb" else SqliteRepo()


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
    user = repo.get(user_id)
    if not user:
        raise HTTPException(404, "Usuario no encontrado")
    return user


@app.get("/health")
def health():
    return {"status": "ok", "service": "users-api", "db": DB_TYPE}


@app.post("/users", status_code=201)
def create_user(user: User):
    try:
        return repo.create(user.name, user.email, hash_password(user.password))
    except DuplicateEmail:
        raise HTTPException(409, "El correo ya existe")


@app.get("/users")
def list_users():
    return repo.list()


@app.get("/users/{user_id}")
def get_user(user_id: int):
    return find_user(user_id)


@app.put("/users/{user_id}")
def update_user(user_id: int, user: User):
    find_user(user_id)
    try:
        return repo.update(user_id, user.name, user.email, hash_password(user.password))
    except DuplicateEmail:
        raise HTTPException(409, "El correo ya existe")


@app.delete("/users/{user_id}")
def delete_user(user_id: int):
    find_user(user_id)
    repo.delete(user_id)
    return {"message": "Usuario eliminado"}
