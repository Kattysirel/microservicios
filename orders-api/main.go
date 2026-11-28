// Orders API (Go + SQLite)
package main

import (
	"database/sql"
	"encoding/json"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"time"

	_ "modernc.org/sqlite"
)

type Order struct {
	ID        int64   `json:"id"`
	Customer  string  `json:"customer"`
	Product   string  `json:"product"`
	Quantity  int     `json:"quantity"`
	Total     float64 `json:"total"`
	Status    string  `json:"status"`
	CreatedAt string  `json:"created_at"`
}

var db *sql.DB

var validStatus = map[string]bool{"pendiente": true, "enviado": true, "entregado": true, "cancelado": true}

const selectOrder = "SELECT id, customer, product, quantity, total, status, created_at FROM orders"

func reply(w http.ResponseWriter, code int, data any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(data)
}

func fail(w http.ResponseWriter, code int, msg string) {
	reply(w, code, map[string]string{"error": msg})
}

func findOrder(id any) (Order, error) {
	var o Order
	err := db.QueryRow(selectOrder+" WHERE id = ?", id).
		Scan(&o.ID, &o.Customer, &o.Product, &o.Quantity, &o.Total, &o.Status, &o.CreatedAt)
	return o, err
}

func health(w http.ResponseWriter, r *http.Request) {
	reply(w, 200, map[string]string{"status": "ok", "service": "orders-api"})
}

func createOrder(w http.ResponseWriter, r *http.Request) {
	var o Order
	if json.NewDecoder(r.Body).Decode(&o) != nil || o.Customer == "" || o.Product == "" || o.Quantity <= 0 || o.Total < 0 {
		fail(w, 400, "customer, product, quantity (mayor a 0) y total son obligatorios")
		return
	}
	res, err := db.Exec("INSERT INTO orders (customer, product, quantity, total, status, created_at) VALUES (?, ?, ?, ?, 'pendiente', ?)",
		o.Customer, o.Product, o.Quantity, o.Total, time.Now().UTC().Format(time.RFC3339))
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	id, _ := res.LastInsertId()
	created, _ := findOrder(id)
	reply(w, 201, created)
}

func listOrders(w http.ResponseWriter, r *http.Request) {
	rows, err := db.Query(selectOrder)
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	defer rows.Close()
	orders := []Order{}
	for rows.Next() {
		var o Order
		if err := rows.Scan(&o.ID, &o.Customer, &o.Product, &o.Quantity, &o.Total, &o.Status, &o.CreatedAt); err != nil {
			fail(w, 500, err.Error())
			return
		}
		orders = append(orders, o)
	}
	reply(w, 200, orders)
}

func getOrder(w http.ResponseWriter, r *http.Request) {
	o, err := findOrder(r.PathValue("id"))
	if err != nil {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	reply(w, 200, o)
}

func updateStatus(w http.ResponseWriter, r *http.Request) {
	var body struct {
		Status string `json:"status"`
	}
	if json.NewDecoder(r.Body).Decode(&body) != nil || !validStatus[body.Status] {
		fail(w, 400, "status debe ser pendiente, enviado, entregado o cancelado")
		return
	}
	id := r.PathValue("id")
	if _, err := findOrder(id); err != nil {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	if _, err := db.Exec("UPDATE orders SET status = ? WHERE id = ?", body.Status, id); err != nil {
		fail(w, 500, err.Error())
		return
	}
	o, _ := findOrder(id)
	reply(w, 200, o)
}

func deleteOrder(w http.ResponseWriter, r *http.Request) {
	res, err := db.Exec("DELETE FROM orders WHERE id = ?", r.PathValue("id"))
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	if n, _ := res.RowsAffected(); n == 0 {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	reply(w, 200, map[string]string{"message": "Pedido eliminado"})
}

func main() {
	path := os.Getenv("DB_PATH")
	if path == "" {
		path = "data/orders.db"
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		log.Fatal(err)
	}
	var err error
	if db, err = sql.Open("sqlite", path); err != nil {
		log.Fatal(err)
	}
	db.SetMaxOpenConns(1)
	_, err = db.Exec(`CREATE TABLE IF NOT EXISTS orders (
		id INTEGER PRIMARY KEY AUTOINCREMENT,
		customer TEXT NOT NULL,
		product TEXT NOT NULL,
		quantity INTEGER NOT NULL,
		total REAL NOT NULL,
		status TEXT NOT NULL,
		created_at TEXT NOT NULL)`)
	if err != nil {
		log.Fatal(err)
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", health)
	mux.HandleFunc("POST /orders", createOrder)
	mux.HandleFunc("GET /orders", listOrders)
	mux.HandleFunc("GET /orders/{id}", getOrder)
	mux.HandleFunc("PUT /orders/{id}", updateStatus)
	mux.HandleFunc("DELETE /orders/{id}", deleteOrder)

	log.Println("Orders API en el puerto 8002")
	log.Fatal(http.ListenAndServe(":8002", mux))
}
