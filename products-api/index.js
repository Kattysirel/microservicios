const fs = require('fs');
const path = require('path');
const express = require('express');

// DB_TYPE=sqlite (local, por defecto) o dynamodb (AWS)
const DB_TYPE = (process.env.DB_TYPE || 'sqlite').toLowerCase();
const DB_PATH = process.env.DB_PATH || 'data/products.db';
const TABLE_NAME = process.env.DYNAMODB_TABLE || 'products_table';

function sqliteRepo() {
  const Database = require('better-sqlite3');
  fs.mkdirSync(path.dirname(DB_PATH), { recursive: true });
  const db = new Database(DB_PATH);
  db.exec(`CREATE TABLE IF NOT EXISTS products (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL,
    price REAL NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    stock INTEGER NOT NULL DEFAULT 0)`);
  const find = (id) => db.prepare('SELECT * FROM products WHERE id = ?').get(id);
  return {
    async create(p) {
      const info = db.prepare('INSERT INTO products (name, price, description, stock) VALUES (?, ?, ?, ?)')
        .run(p.name, p.price, p.description, p.stock);
      return find(info.lastInsertRowid);
    },
    async list() { return db.prepare('SELECT * FROM products').all(); },
    async get(id) { return find(id); },
    async update(id, p) {
      if (!find(id)) return null;
      db.prepare('UPDATE products SET name = ?, price = ?, description = ?, stock = ? WHERE id = ?')
        .run(p.name, p.price, p.description, p.stock, id);
      return find(id);
    },
    async remove(id) { return db.prepare('DELETE FROM products WHERE id = ?').run(id).changes > 0; },
  };
}

// Tabla products_table: clave de particion 'id' (Number). El item id=0 guarda el contador.
function dynamoRepo() {
  const { DynamoDBClient } = require('@aws-sdk/client-dynamodb');
  const { DynamoDBDocumentClient, GetCommand, PutCommand, DeleteCommand, ScanCommand, UpdateCommand } =
    require('@aws-sdk/lib-dynamodb');
  const region = process.env.AWS_REGION || process.env.AWS_DEFAULT_REGION || 'us-east-1';
  const client = DynamoDBDocumentClient.from(new DynamoDBClient({ region }));
  const T = TABLE_NAME;

  async function nextId() {
    const r = await client.send(new UpdateCommand({
      TableName: T, Key: { id: 0 }, UpdateExpression: 'ADD seq :one',
      ExpressionAttributeValues: { ':one': 1 }, ReturnValues: 'UPDATED_NEW',
    }));
    return Number(r.Attributes.seq);
  }
  async function get(id) {
    if (!Number.isInteger(id) || id <= 0) return null;
    const r = await client.send(new GetCommand({ TableName: T, Key: { id } }));
    return r.Item || null;
  }
  return {
    async create(p) {
      const id = await nextId();
      const item = { id, name: p.name, price: p.price, description: p.description, stock: p.stock };
      await client.send(new PutCommand({ TableName: T, Item: item }));
      return item;
    },
    async list() {
      const items = [];
      let key;
      do {
        const r = await client.send(new ScanCommand({ TableName: T, ExclusiveStartKey: key }));
        items.push(...r.Items.filter((i) => i.id > 0));
        key = r.LastEvaluatedKey;
      } while (key);
      return items.sort((a, b) => a.id - b.id);
    },
    get,
    async update(id, p) {
      if (!(await get(id))) return null;
      const item = { id, name: p.name, price: p.price, description: p.description, stock: p.stock };
      await client.send(new PutCommand({ TableName: T, Item: item }));
      return item;
    },
    async remove(id) {
      if (!(await get(id))) return false;
      await client.send(new DeleteCommand({ TableName: T, Key: { id } }));
      return true;
    },
  };
}

const repo = DB_TYPE === 'dynamodb' ? dynamoRepo() : sqliteRepo();

const app = express();
app.use(express.json());

const toId = (value) => (/^\d+$/.test(value) ? Number(value) : NaN);
const wrap = (fn) => (req, res) => fn(req, res).catch((err) => {
  console.error(err);
  res.status(500).json({ error: 'Error interno' });
});

function validate({ name, price, stock }) {
  if (typeof name !== 'string' || !name.trim()) return 'name es obligatorio';
  if (typeof price !== 'number' || price < 0) return 'price debe ser un numero mayor o igual a 0';
  if (!Number.isInteger(stock) || stock < 0) return 'stock debe ser un entero mayor o igual a 0';
  return null;
}

const clean = (b) => ({ name: b.name, price: b.price, description: String(b.description || ''), stock: b.stock });

app.get('/health', (req, res) => res.json({ status: 'ok', service: 'products-api', db: DB_TYPE }));

app.post('/products', wrap(async (req, res) => {
  const body = req.body || {};
  const error = validate(body);
  if (error) return res.status(400).json({ error });
  res.status(201).json(await repo.create(clean(body)));
}));

app.get('/products', wrap(async (req, res) => res.json(await repo.list())));

app.get('/products/:id', wrap(async (req, res) => {
  const product = await repo.get(toId(req.params.id));
  if (!product) return res.status(404).json({ error: 'Producto no encontrado' });
  res.json(product);
}));

app.put('/products/:id', wrap(async (req, res) => {
  const id = toId(req.params.id);
  if (!(await repo.get(id))) return res.status(404).json({ error: 'Producto no encontrado' });
  const body = req.body || {};
  const error = validate(body);
  if (error) return res.status(400).json({ error });
  res.json(await repo.update(id, clean(body)));
}));

app.delete('/products/:id', wrap(async (req, res) => {
  if (!(await repo.remove(toId(req.params.id)))) return res.status(404).json({ error: 'Producto no encontrado' });
  res.json({ message: 'Producto eliminado' });
}));

app.listen(8003, '0.0.0.0', () => console.log(`Products API en el puerto 8003 (db: ${DB_TYPE})`));
