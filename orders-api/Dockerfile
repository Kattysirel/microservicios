FROM golang:1.24 AS build
WORKDIR /src
COPY go.mod main.go ./
RUN go mod tidy
RUN CGO_ENABLED=0 go build -o /orders-api .

FROM debian:bookworm-slim
WORKDIR /app
COPY --from=build /orders-api .
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/ca-certificates.crt
ENV DB_PATH=/app/data/orders.db
RUN mkdir -p /app/data
EXPOSE 8002
CMD ["./orders-api"]
