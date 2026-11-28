// Products API (JavaScript + Express + SQLite)
const fs = require('fs');
const path = require('path');
const express = require('express');
const Database = require('better-sqlite3');

const DB_PATH = process.env.DB_PATH || 'data/products.db';
fs.mkdirSync(path.dirname(DB_PATH), { recursive: true });
const db = new Database(DB_PATH);
db.exec(`CREATE TABLE IF NOT EXISTS products (
  id INTEGER PRIMARY KEY AUTOINCREMENT,
  name TEXT NOT NULL,
  price REAL NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  stock INTEGER NOT NULL DEFAULT 0)`);

const app = express();
app.use(express.json());

const find = (id) => db.prepare('SELECT * FROM products WHERE id = ?').get(id);

function validate({ name, price, stock }) {
  if (typeof name !== 'string' || !name.trim()) return 'name es obligatorio';
  if (typeof price !== 'number' || price < 0) return 'price debe ser un numero mayor o igual a 0';
  if (!Number.isInteger(stock) || stock < 0) return 'stock debe ser un entero mayor o igual a 0';
  return null;
}

app.get('/health', (req, res) => res.json({ status: 'ok', service: 'products-api' }));

app.post('/products', (req, res) => {
  const body = req.body || {};
  const error = validate(body);
  if (error) return res.status(400).json({ error });
  const info = db.prepare('INSERT INTO products (name, price, description, stock) VALUES (?, ?, ?, ?)')
    .run(body.name, body.price, String(body.description || ''), body.stock);
  res.status(201).json(find(info.lastInsertRowid));
});

app.get('/products', (req, res) => res.json(db.prepare('SELECT * FROM products').all()));

app.get('/products/:id', (req, res) => {
  const product = find(req.params.id);
  if (!product) return res.status(404).json({ error: 'Producto no encontrado' });
  res.json(product);
});

app.put('/products/:id', (req, res) => {
  if (!find(req.params.id)) return res.status(404).json({ error: 'Producto no encontrado' });
  const body = req.body || {};
  const error = validate(body);
  if (error) return res.status(400).json({ error });
  db.prepare('UPDATE products SET name = ?, price = ?, description = ?, stock = ? WHERE id = ?')
    .run(body.name, body.price, String(body.description || ''), body.stock, req.params.id);
  res.json(find(req.params.id));
});

app.delete('/products/:id', (req, res) => {
  const info = db.prepare('DELETE FROM products WHERE id = ?').run(req.params.id);
  if (!info.changes) return res.status(404).json({ error: 'Producto no encontrado' });
  res.json({ message: 'Producto eliminado' });
});

app.listen(8003, '0.0.0.0', () => console.log('Products API en el puerto 8003'));
