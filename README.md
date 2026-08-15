# PgBouncer Connection Pool Exhaustion Demo

A reproducible production-style demo showing how PostgreSQL connection exhaustion can occur when application connection pools and application replicas grow, and how **PgBouncer** can be introduced as a connection pooling/multiplexing layer.

The demo uses:

- Java 21
- Spring Boot 3.5
- HikariCP
- PostgreSQL 17
- PgBouncer
- Docker Compose
- curl for load generation

No local PostgreSQL, Java, Maven, or PgBouncer installation is required.

---

## 1. What This Demo Demonstrates

The demo reproduces this production scenario:

```text
Application
    |
    | HikariCP
    |
    v
PostgreSQL
    |
    | max_connections = 30
    |
    v
Connection exhaustion
```

The application intentionally holds a database connection for approximately 5 seconds using:

```sql
SELECT pg_sleep(5);
```

When enough concurrent requests are generated, PostgreSQL eventually reaches its connection limit and starts rejecting connections.

The second part introduces PgBouncer:

```text
Application
    |
    | HikariCP
    v
PgBouncer
    |
    | Controlled backend connections
    v
PostgreSQL
```

The same workload can then be observed through PgBouncer's client and server pools.

---

# 2. Architecture

## Without PgBouncer

```text
                 Load
                  |
                  v
          Spring Boot Application
                  |
               HikariCP
                  |
                  | many DB connections
                  v
             PostgreSQL
          max_connections=30
                  |
                  v
          Too many clients
```

## With PgBouncer

```text
                 Load
                  |
                  v
          Spring Boot Application
                  |
               HikariCP
                  |
                  v
              PgBouncer
                  |
                  | controlled DB connections
                  v
             PostgreSQL
          max_connections=30
```

---

# 3. Project Structure

```text
pgbouncer-connection-pool-demo/
│
├── docker-compose.yml
│
├── README.md
│
├── app/
│   ├── Dockerfile
│   ├── pom.xml
│   │
│   └── src/
│       └── main/
│           ├── java/
│           │   └── com/
│           │       └── demo/
│           │           └── connectionpool/
│           │               ├── ConnectionPoolDemoApplication.java
│           │               └── DatabaseController.java
│           │
│           └── resources/
│               └── application.yml
│
├── pgbouncer/
│   ├── pgbouncer.ini
│   └── userlist.txt
│
└── load-test/
    └── load-test.js
```

---

# 4. Prerequisites

Install Docker and Docker Compose.

Check:

```bash
docker --version
```

Check:

```bash
docker compose version
```

You do NOT need:

```text
PostgreSQL
Java
Maven
PgBouncer
```

installed locally.

Everything runs inside Docker.

---

# 5. Clone the Repository

```bash
git clone <YOUR_REPOSITORY_URL>
```

Go into the project:

```bash
cd pgbouncer-connection-pool-demo
```

---

# 6. Start PostgreSQL

Start only PostgreSQL first:

```bash
docker compose up -d postgres
```

Check:

```bash
docker compose ps
```

Expected:

```text
postgres    Up (healthy)
```

PostgreSQL is intentionally configured with:

```text
max_connections = 30
```

This low limit is intentional so that the incident can be reproduced on a laptop.

Verify:

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "SHOW max_connections;"
```

Expected:

```text
 max_connections
-----------------
 30
```

---

# 7. Start the Application Without PgBouncer

The direct application connects to PostgreSQL using:

```text
jdbc:postgresql://postgres:5432/demo
```

Start it:

```bash
docker compose --profile direct up -d --build app-direct
```

Check:

```bash
docker compose ps
```

Test:

```bash
curl http://localhost:8080/api/health
```

Expected:

```json
{
  "status": "UP",
  "database": "UP"
}
```

---

# 8. Understand the Application Connection Pool

The application uses HikariCP.

The important configuration is:

```yaml
hikari:
  maximum-pool-size: 10
  minimum-idle: 0
```

This means one application instance can use up to:

```text
10 PostgreSQL connections
```

The production-style scaling scenario is:

```text
4 application instances
×
10 connections
=
40 potential database connections
```

while PostgreSQL has:

```text
max_connections = 30
```

This is the fundamental capacity mismatch demonstrated by this project.

---

# 9. The Slow Database Endpoint

The application provides:

```text
GET /api/db-test
```

Example:

```bash
curl http://localhost:8080/api/db-test
```

The endpoint executes:

```sql
SELECT pg_sleep(5);
```

This intentionally holds the database connection for approximately five seconds.

Example response:

```json
{
  "status": "success",
  "durationMs": 5000,
  "message": "Database connection was held for approximately 5 seconds"
}
```

This endpoint exists only to make connection exhaustion easy to reproduce.

---

# 10. Observe PostgreSQL Connections

Before generating load:

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "SELECT count(*) AS total_connections FROM pg_stat_activity;"
```

You can also inspect connections by state:

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "
SELECT
    state,
    count(*) AS connections
FROM pg_stat_activity
GROUP BY state
ORDER BY state;
"
```

---

# 11. Generate Load

Generate 100 concurrent requests:

```bash
for i in $(seq 1 100); do
  curl -s http://localhost:8080/api/db-test &
done
wait
```

Each request holds its database connection for approximately five seconds.

As concurrency increases, the application consumes more PostgreSQL connections.

Eventually PostgreSQL may return:

```text
FATAL: sorry, too many clients already
```

or the application may report a HikariCP connection timeout.

This is the simulated production incident.

---

# 12. Monitor PostgreSQL During the Incident

Open another terminal:

```bash
watch -n 1 \
'docker compose exec -T postgres psql -U demo -d demo -c "SELECT count(*) AS total_connections FROM pg_stat_activity;"'
```

You can also inspect the connection distribution:

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "
SELECT
    usename,
    application_name,
    state,
    count(*) AS connections
FROM pg_stat_activity
GROUP BY usename, application_name, state
ORDER BY connections DESC;
"
```

---

# 13. Stop the Direct Application

After reproducing the incident:

```bash
docker compose --profile direct down
```

This stops the direct application and releases its database connections.

Start PostgreSQL again if necessary:

```bash
docker compose up -d postgres
```

Verify:

```bash
docker compose ps
```

---

# 14. Start PgBouncer

PgBouncer is configured with:

```ini
pool_mode = transaction

max_client_conn = 100

default_pool_size = 10
```

Start PgBouncer:

```bash
docker compose --profile pgbouncer up -d pgbouncer
```

Check:

```bash
docker compose ps
```

Expected:

```text
postgres
pgbouncer
```

---

# 15. Start the Application Through PgBouncer

The PgBouncer application uses:

```text
jdbc:postgresql://pgbouncer:5432/demo
```

Start:

```bash
docker compose --profile pgbouncer up -d --build app-pgb
```

Check:

```bash
docker compose ps
```

Expected:

```text
postgres
pgbouncer
app-pgb
```

Test:

```bash
curl http://localhost:8080/api/health
```

Expected:

```json
{
  "status": "UP",
  "database": "UP"
}
```

---

# 16. Verify the Application Is Using PgBouncer

Check the datasource configuration:

```bash
docker compose exec app-pgb \
  env | grep SPRING_DATASOURCE
```

Expected:

```text
SPRING_DATASOURCE_URL=jdbc:postgresql://pgbouncer:5432/demo
SPRING_DATASOURCE_USERNAME=demo
SPRING_DATASOURCE_PASSWORD=demo
```

The connection path is now:

```text
Spring Boot
     |
     | JDBC
     v
PgBouncer
     |
     | PostgreSQL connection
     v
PostgreSQL
```

---

# 17. Inspect PgBouncer

PgBouncer exposes an administrative database.

Connect:

```bash
docker compose exec pgbouncer \
  psql \
  -h 127.0.0.1 \
  -p 5432 \
  -U pgbouncer_admin \
  pgbouncer
```

Password:

```text
admin
```

Run:

```sql
SHOW POOLS;
```

Then:

```sql
SHOW CLIENTS;
```

Then:

```sql
SHOW SERVERS;
```

And:

```sql
SHOW STATS;
```

These commands allow you to observe:

- Client connections
- Server connections
- Waiting clients
- Pool size
- Transaction counts
- Query statistics

---

# 18. Run the Same Load Through PgBouncer

Use exactly the same workload:

```bash
for i in $(seq 1 100); do
  curl -s http://localhost:8080/api/db-test &
done
wait
```

At the same time, monitor PostgreSQL:

```bash
watch -n 1 \
'docker compose exec -T postgres psql -U demo -d demo -c "SELECT count(*) AS postgres_connections FROM pg_stat_activity;"'
```

And monitor PgBouncer:

```bash
watch -n 1 \
'docker compose exec -T pgbouncer psql -h 127.0.0.1 -p 5432 -U pgbouncer_admin pgbouncer -c "SHOW POOLS;"'
```

---

# 19. What We Are Comparing

## Direct Connection

```text
Application
     |
     | HikariCP
     |
     v
PostgreSQL

Many application connections
        |
        v
PostgreSQL connection limit
        |
        v
FATAL: too many clients
```

## PgBouncer

```text
Application
     |
     | HikariCP
     |
     v
PgBouncer
     |
     | bounded backend pool
     |
     v
PostgreSQL
```

The important observation is that PgBouncer separates:

```text
Client connections
```

from:

```text
PostgreSQL server connections
```

It can accept many client connections and reuse a smaller number of PostgreSQL backend connections.

---

# 20. Why Transaction Pooling?

This demo uses:

```ini
pool_mode = transaction
```

In transaction pooling, a PostgreSQL server connection is assigned to a client for the duration of a transaction and can then be reused by another client.

Conceptually:

```text
Client A
   |
Transaction
   |
DB Connection #1
   |
COMMIT
   |
Connection returned to pool


Client B
   |
Transaction
   |
DB Connection #1
```

The same PostgreSQL connection can therefore serve different clients over time.

### Important

Transaction pooling is not appropriate for every application.

Applications that depend on session-level PostgreSQL state or session-specific behavior may require session pooling or additional configuration.

Always validate your application's PostgreSQL usage before selecting the PgBouncer pool mode.

---

# 21. Important Production Lesson

PgBouncer is not a magic solution for unlimited database concurrency.

It does NOT mean:

```text
1000 requests
       ↓
1000 DB operations
       ↓
PostgreSQL magically becomes faster
```

Instead:

```text
Many clients
     ↓
PgBouncer
     ↓
Controlled number of PostgreSQL connections
```

This protects PostgreSQL from uncontrolled connection creation and allows connection reuse.

However, if the database itself cannot process the workload, requests may still wait.

Connection pooling solves a **connection management/scalability problem**, not every database performance problem.

---

# 22. Capacity Planning

A simple first calculation for application-side pools is:

```text
Potential DB connections
=
Number of application replicas
×
Maximum pool size
```

For example:

```text
4 replicas
×
10 connections
=
40 connections
```

If PostgreSQL supports:

```text
30 connections
```

you already have a potential capacity mismatch.

For a real production system, also account for:

- Other services
- Administrative connections
- Background workers
- Monitoring
- Migrations
- Replication
- PostgreSQL reserved connections
- Actual database workload
- CPU and memory capacity

Do not simply increase:

```text
max_connections = 1000
```

without understanding the consequences.

---

# 23. Useful Commands

### See all containers

```bash
docker compose ps
```

### Application logs

```bash
docker compose logs app-direct --tail=100
```

or:

```bash
docker compose logs app-pgb --tail=100
```

### PgBouncer logs

```bash
docker compose logs pgbouncer --tail=100
```

### PostgreSQL logs

```bash
docker compose logs postgres --tail=100
```

### PostgreSQL connections

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "SELECT count(*) FROM pg_stat_activity;"
```

### PostgreSQL connection limit

```bash
docker compose exec postgres \
  psql -U demo -d demo \
  -c "SHOW max_connections;"
```

### PgBouncer pools

```bash
docker compose exec pgbouncer \
  psql -h 127.0.0.1 -p 5432 \
  -U pgbouncer_admin pgbouncer \
  -c "SHOW POOLS;"
```

### PgBouncer servers

```bash
docker compose exec pgbouncer \
  psql -h 127.0.0.1 -p 5432 \
  -U pgbouncer_admin pgbouncer \
  -c "SHOW SERVERS;"
```

### PgBouncer clients

```bash
docker compose exec pgbouncer \
  psql -h 127.0.0.1 -p 5432 \
  -U pgbouncer_admin pgbouncer \
  -c "SHOW CLIENTS;"
```

---

# 24. Cleanup

Stop the demo:

```bash
docker compose down
```

To also remove the PostgreSQL data volume:

```bash
docker compose down -v
```

**Warning:** `docker compose down -v` permanently removes the PostgreSQL data created by this demo.

---

# 25. Troubleshooting

## Port 8080 already allocated

Check:

```bash
sudo ss -ltnp | grep :8080
```

or:

```bash
docker ps --format "table {{.Names}}\t{{.Ports}}"
```

Stop the process/container using the port, or change the host port in `docker-compose.yml`.

---

## Application says DataSource URL is missing

Check:

```bash
docker compose exec app-direct \
  env | grep SPRING_DATASOURCE
```

For direct mode:

```text
SPRING_DATASOURCE_URL=jdbc:postgresql://postgres:5432/demo
```

For PgBouncer mode:

```text
SPRING_DATASOURCE_URL=jdbc:postgresql://pgbouncer:5432/demo
```

---

## PostgreSQL says "too many clients already"

This is an expected failure during the direct-mode experiment.

Stop the application:

```bash
docker compose --profile direct down
```

Then restart PostgreSQL if necessary:

```bash
docker compose up -d postgres
```

---

## PgBouncer authentication failure

Check:

```bash
docker compose logs pgbouncer
```

Verify:

```text
demo / demo
pgbouncer_admin / admin
```

in the demo authentication configuration.

Do not use these demo credentials in production.

---

# 26. Production Improvements

This repository intentionally keeps the infrastructure small so the incident can be reproduced on a laptop.

A production implementation should additionally consider:

- Kubernetes
- Multiple application replicas
- Kubernetes Service
- Load balancer/Ingress
- PostgreSQL HA
- PgBouncer HA
- Secrets management
- TLS
- Prometheus
- Grafana
- HikariCP metrics
- PgBouncer metrics
- PostgreSQL metrics
- Connection timeout policies
- Pool sizing
- Health checks
- Read replicas
- Database migrations
- Backup and restore
- Disaster recovery

A production architecture could look like:

```text
                         Load Balancer
                              |
                              v
                     Kubernetes Service
                              |
              ┌───────────────┼───────────────┐
              v               v               v
           App Pod          App Pod          App Pod
           HikariCP         HikariCP         HikariCP
              |               |               |
              └───────────────┼───────────────┘
                              |
                              v
                         PgBouncer
                              |
                              v
                     PostgreSQL Cluster
```

---

# 27. Key Takeaways

This demo demonstrates several important backend engineering concepts:

### 1. Application pools are per instance

If you have:

```text
10 connections
```

per application instance and:

```text
10 replicas
```

you potentially have:

```text
100 database connections
```

### 2. PostgreSQL connections are expensive

More connections are not automatically better.

### 3. Scaling applications can unexpectedly scale database connections

Horizontal application scaling can increase database connection demand.

### 4. PgBouncer separates client and database connections

```text
Application clients
        ↓
    PgBouncer
        ↓
PostgreSQL backend connections
```

### 5. Monitoring is essential

You should monitor:

```text
HikariCP
PgBouncer
PostgreSQL
Application replicas
Database latency
Connection utilization
```

### 6. Connection pooling is a capacity-management problem

The correct solution isn't always:

```text
Increase max_connections
```

Instead, understand:

```text
Application concurrency
        +
Connection pool sizing
        +
Number of replicas
        +
Database capacity
        +
Pooling architecture
```

---

# 28. Demo Scenario Summary

The complete experiment is:

```text
                    PHASE 1

              Spring Boot
                   |
                HikariCP
                   |
                   v
              PostgreSQL
            max_connections=30
                   |
                   v
          💥 Too many clients


                    PHASE 2

              Spring Boot
                   |
                HikariCP
                   |
                   v
               PgBouncer
                   |
             bounded pool
                   |
                   v
              PostgreSQL
            max_connections=30
                   |
                   v
             Controlled load
```

The goal isn't to claim that PgBouncer eliminates database bottlenecks.

The goal is to demonstrate how **connection multiplexing can prevent uncontrolled client connection growth from directly translating into PostgreSQL backend connections**.

---

## License

Use this project freely for learning, demonstrations, interviews, technical articles, and portfolio projects.