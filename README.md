# Tomato Live

Order dispatch and live tracking backend. Java 17+, Spring Boot, MySQL 8, Redis.

## Setup
1. Start MySQL 8 and Redis.
2. Copy `.env.example` to `.env` and fill it in (environment variables also work and take priority). `JWT_SECRET` needs 32+ characters.
3. `mvn spring-boot:run`, then open http://localhost:8080/docs
4. Tests (MySQL and Redis running, same DB variables): `mvn test`
5. Simulator (server with `EVAL_MODE=true`): `java tools/Simulator.java http://localhost:8080 <webhook-secret>`

## Test logins
With `DEMO_PASSWORD` set: `customer@demo.tomato`, `restaurant@demo.tomato`, `rider@demo.tomato`, `admin@demo.tomato`.

## API
| Method and path | Who |
|---|---|
| POST /api/auth/register, /api/auth/login | anyone |
| POST /api/orders (Idempotency-Key) `{restaurant_id, items, total, drop:{lat,lng}}` | customer |
| GET /api/orders/{id} | involved users |
| POST /api/orders/{id}/status `{status}` | restaurant, rider, customer (cancel), admin |
| POST /api/riders/{id}/location `{lat,lng}` | that rider |
| GET /api/riders/{id}/offers, POST .../offers/{offerId}/accept | that rider |
| GET /api/orders/{id}/track (SSE, header or ?token=) | involved users |
| POST /api/payments/webhook | signed provider |
| POST /api/support/ask `{order_id, question}` | involved users |
| GET /api/ops/delays | admin |
| POST /api/eval/actors | only when EVAL_MODE=true |

## Feature status
Implemented: M1 to M7, race test (G1), simulator (G2). The app builds and starts locally on MySQL 8. End-to-end verification: pending.
Not built: order batching, surge-aware assignment, rate limiting.

## AI usage log
- 24 Dec: Claude (AI assistant) wrote the code, tests, simulator and documents for this project.
- 24 Dec: Claude helped diagnose local setup (MySQL, settings file).
- 27 Dec: Claude prepared the deployment configuration.

## Deployment (Railway)
Services: this repo (built from the Dockerfile), MySQL, Redis. App variables:

```
DB_URL=jdbc:mysql://${{MySQL.MYSQLHOST}}:${{MySQL.MYSQLPORT}}/${{MySQL.MYSQLDATABASE}}
DB_USER=${{MySQL.MYSQLUSER}}
DB_PASSWORD=${{MySQL.MYSQLPASSWORD}}
REDIS_URL=${{Redis.REDIS_URL}}
JWT_SECRET=<32+ random characters>
WEBHOOK_SECRET=whsec_aiopen_r2_test
EVAL_MODE=true
PORT=8080
```
