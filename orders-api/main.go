package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	"github.com/aws/aws-sdk-go-v2/aws"
	"github.com/aws/aws-sdk-go-v2/config"
	"github.com/aws/aws-sdk-go-v2/feature/dynamodb/attributevalue"
	"github.com/aws/aws-sdk-go-v2/service/dynamodb"
	"github.com/aws/aws-sdk-go-v2/service/dynamodb/types"
	_ "modernc.org/sqlite"
)

type Order struct {
	ID        int64   `json:"id" dynamodbav:"id"`
	Customer  string  `json:"customer" dynamodbav:"customer"`
	Product   string  `json:"product" dynamodbav:"product"`
	Quantity  int     `json:"quantity" dynamodbav:"quantity"`
	Total     float64 `json:"total" dynamodbav:"total"`
	Status    string  `json:"status" dynamodbav:"status"`
	CreatedAt string  `json:"created_at" dynamodbav:"created_at"`
}

var errNotFound = errors.New("not found")

// Store abstrae el almacenamiento: SQLite (local) o DynamoDB (AWS).
type Store interface {
	Create(o Order) (Order, error)
	List() ([]Order, error)
	Get(id int64) (Order, error)
	UpdateStatus(id int64, status string) (Order, error)
	Delete(id int64) error
}

var store Store

var validStatus = map[string]bool{"pendiente": true, "enviado": true, "entregado": true, "cancelado": true}

func reply(w http.ResponseWriter, code int, data any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	json.NewEncoder(w).Encode(data)
}

func fail(w http.ResponseWriter, code int, msg string) {
	reply(w, code, map[string]string{"error": msg})
}

func parseID(r *http.Request) (int64, bool) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	return id, err == nil && id > 0
}

// ---------- SQLite ----------

type sqliteStore struct{ db *sql.DB }

const selectOrder = "SELECT id, customer, product, quantity, total, status, created_at FROM orders"

func newSqliteStore() Store {
	path := os.Getenv("DB_PATH")
	if path == "" {
		path = "data/orders.db"
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		log.Fatal(err)
	}
	db, err := sql.Open("sqlite", path)
	if err != nil {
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
	return &sqliteStore{db}
}

func (s *sqliteStore) Get(id int64) (Order, error) {
	var o Order
	err := s.db.QueryRow(selectOrder+" WHERE id = ?", id).
		Scan(&o.ID, &o.Customer, &o.Product, &o.Quantity, &o.Total, &o.Status, &o.CreatedAt)
	if errors.Is(err, sql.ErrNoRows) {
		return o, errNotFound
	}
	return o, err
}

func (s *sqliteStore) Create(o Order) (Order, error) {
	res, err := s.db.Exec("INSERT INTO orders (customer, product, quantity, total, status, created_at) VALUES (?, ?, ?, ?, 'pendiente', ?)",
		o.Customer, o.Product, o.Quantity, o.Total, time.Now().UTC().Format(time.RFC3339))
	if err != nil {
		return Order{}, err
	}
	id, _ := res.LastInsertId()
	return s.Get(id)
}

func (s *sqliteStore) List() ([]Order, error) {
	rows, err := s.db.Query(selectOrder)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	orders := []Order{}
	for rows.Next() {
		var o Order
		if err := rows.Scan(&o.ID, &o.Customer, &o.Product, &o.Quantity, &o.Total, &o.Status, &o.CreatedAt); err != nil {
			return nil, err
		}
		orders = append(orders, o)
	}
	return orders, nil
}

func (s *sqliteStore) UpdateStatus(id int64, status string) (Order, error) {
	if _, err := s.Get(id); err != nil {
		return Order{}, err
	}
	if _, err := s.db.Exec("UPDATE orders SET status = ? WHERE id = ?", status, id); err != nil {
		return Order{}, err
	}
	return s.Get(id)
}

func (s *sqliteStore) Delete(id int64) error {
	res, err := s.db.Exec("DELETE FROM orders WHERE id = ?", id)
	if err != nil {
		return err
	}
	if n, _ := res.RowsAffected(); n == 0 {
		return errNotFound
	}
	return nil
}

// ---------- DynamoDB ----------
// Tabla orders_table: clave de particion "id" (Number). El item id=0 guarda el contador.

type dynamoStore struct {
	client *dynamodb.Client
	table  string
}

func newDynamoStore() Store {
	region := os.Getenv("AWS_REGION")
	if region == "" {
		region = os.Getenv("AWS_DEFAULT_REGION")
	}
	if region == "" {
		region = "us-east-1"
	}
	cfg, err := config.LoadDefaultConfig(context.Background(), config.WithRegion(region))
	if err != nil {
		log.Fatal(err)
	}
	table := os.Getenv("DYNAMODB_TABLE")
	if table == "" {
		table = "orders_table"
	}
	return &dynamoStore{client: dynamodb.NewFromConfig(cfg), table: table}
}

func idKey(id int64) map[string]types.AttributeValue {
	return map[string]types.AttributeValue{"id": &types.AttributeValueMemberN{Value: strconv.FormatInt(id, 10)}}
}

func (s *dynamoStore) nextID(ctx context.Context) (int64, error) {
	out, err := s.client.UpdateItem(ctx, &dynamodb.UpdateItemInput{
		TableName:                 aws.String(s.table),
		Key:                       idKey(0),
		UpdateExpression:          aws.String("ADD seq :one"),
		ExpressionAttributeValues: map[string]types.AttributeValue{":one": &types.AttributeValueMemberN{Value: "1"}},
		ReturnValues:              types.ReturnValueUpdatedNew,
	})
	if err != nil {
		return 0, err
	}
	var seq struct {
		Seq int64 `dynamodbav:"seq"`
	}
	if err := attributevalue.UnmarshalMap(out.Attributes, &seq); err != nil {
		return 0, err
	}
	return seq.Seq, nil
}

func (s *dynamoStore) Get(id int64) (Order, error) {
	var o Order
	out, err := s.client.GetItem(context.Background(), &dynamodb.GetItemInput{TableName: aws.String(s.table), Key: idKey(id)})
	if err != nil {
		return o, err
	}
	if out.Item == nil {
		return o, errNotFound
	}
	return o, attributevalue.UnmarshalMap(out.Item, &o)
}

func (s *dynamoStore) Create(o Order) (Order, error) {
	ctx := context.Background()
	id, err := s.nextID(ctx)
	if err != nil {
		return Order{}, err
	}
	o.ID = id
	o.Status = "pendiente"
	o.CreatedAt = time.Now().UTC().Format(time.RFC3339)
	item, err := attributevalue.MarshalMap(o)
	if err != nil {
		return Order{}, err
	}
	if _, err := s.client.PutItem(ctx, &dynamodb.PutItemInput{TableName: aws.String(s.table), Item: item}); err != nil {
		return Order{}, err
	}
	return o, nil
}

func (s *dynamoStore) List() ([]Order, error) {
	orders := []Order{}
	var start map[string]types.AttributeValue
	for {
		out, err := s.client.Scan(context.Background(), &dynamodb.ScanInput{TableName: aws.String(s.table), ExclusiveStartKey: start})
		if err != nil {
			return nil, err
		}
		for _, item := range out.Items {
			var o Order
			if err := attributevalue.UnmarshalMap(item, &o); err != nil {
				return nil, err
			}
			if o.ID > 0 {
				orders = append(orders, o)
			}
		}
		if out.LastEvaluatedKey == nil {
			break
		}
		start = out.LastEvaluatedKey
	}
	sort.Slice(orders, func(i, j int) bool { return orders[i].ID < orders[j].ID })
	return orders, nil
}

func (s *dynamoStore) UpdateStatus(id int64, status string) (Order, error) {
	if _, err := s.Get(id); err != nil {
		return Order{}, err
	}
	_, err := s.client.UpdateItem(context.Background(), &dynamodb.UpdateItemInput{
		TableName:                 aws.String(s.table),
		Key:                       idKey(id),
		UpdateExpression:          aws.String("SET #s = :s"),
		ExpressionAttributeNames:  map[string]string{"#s": "status"},
		ExpressionAttributeValues: map[string]types.AttributeValue{":s": &types.AttributeValueMemberS{Value: status}},
	})
	if err != nil {
		return Order{}, err
	}
	return s.Get(id)
}

func (s *dynamoStore) Delete(id int64) error {
	if _, err := s.Get(id); err != nil {
		return err
	}
	_, err := s.client.DeleteItem(context.Background(), &dynamodb.DeleteItemInput{TableName: aws.String(s.table), Key: idKey(id)})
	return err
}

// ---------- HTTP ----------

func health(w http.ResponseWriter, r *http.Request) {
	reply(w, 200, map[string]string{"status": "ok", "service": "orders-api", "db": dbType()})
}

func dbType() string {
	return strings.ToLower(strings.TrimSpace(os.Getenv("DB_TYPE")))
}

func createOrder(w http.ResponseWriter, r *http.Request) {
	var o Order
	if json.NewDecoder(r.Body).Decode(&o) != nil || o.Customer == "" || o.Product == "" || o.Quantity <= 0 || o.Total < 0 {
		fail(w, 400, "customer, product, quantity (mayor a 0) y total son obligatorios")
		return
	}
	created, err := store.Create(o)
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	reply(w, 201, created)
}

func listOrders(w http.ResponseWriter, r *http.Request) {
	orders, err := store.List()
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	reply(w, 200, orders)
}

func getOrder(w http.ResponseWriter, r *http.Request) {
	id, ok := parseID(r)
	if !ok {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	o, err := store.Get(id)
	if errors.Is(err, errNotFound) {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	if err != nil {
		fail(w, 500, err.Error())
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
	id, ok := parseID(r)
	if !ok {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	o, err := store.UpdateStatus(id, body.Status)
	if errors.Is(err, errNotFound) {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	reply(w, 200, o)
}

func deleteOrder(w http.ResponseWriter, r *http.Request) {
	id, ok := parseID(r)
	if !ok {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	err := store.Delete(id)
	if errors.Is(err, errNotFound) {
		fail(w, 404, "Pedido no encontrado")
		return
	}
	if err != nil {
		fail(w, 500, err.Error())
		return
	}
	reply(w, 200, map[string]string{"message": "Pedido eliminado"})
}

func main() {
	if dbType() == "dynamodb" {
		store = newDynamoStore()
	} else {
		store = newSqliteStore()
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", health)
	mux.HandleFunc("POST /orders", createOrder)
	mux.HandleFunc("GET /orders", listOrders)
	mux.HandleFunc("GET /orders/{id}", getOrder)
	mux.HandleFunc("PUT /orders/{id}", updateStatus)
	mux.HandleFunc("DELETE /orders/{id}", deleteOrder)

	log.Println("Orders API en el puerto 8002 (db: " + dbType() + ")")
	log.Fatal(http.ListenAndServe(":8002", mux))
}
