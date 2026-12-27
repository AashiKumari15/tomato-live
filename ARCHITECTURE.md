# Architecture

One deployable Spring Boot app with separate modules.

```mermaid
flowchart LR
  C[Customer / Restaurant / Rider] -->|REST| API[Order and rider API]
  API --> DB[(MySQL)]
  API -->|location pings| R[(Redis)]
  API -->|order READY| Q[Redis delayed queue]
  Q --> W[Dispatch worker]
  W --> DB
  W -->|nearest riders| R
  API -->|SSE| C
  P[Mock payment provider] -->|signed webhook| API
  API -->|tool calling| L[LLM, optional]
```

## Data model
`users` (all roles, rider capacity and load), `orders`, `offers`, `order_events`, `idempotency_keys`, `payment_events`.
Redis: `riders:geo`, `riders:seen`, `dispatch:queue`.

## Correctness
- **Double assignment:** the order row is locked; a unique key allows one PENDING offer per order; assignment requires `rider_id IS NULL`.
- **Capacity:** reserved when the offer is made, with a single conditional UPDATE; a CHECK constraint backs it up.
- **Late accept:** the update requires `status = 'PENDING' AND expires_at > NOW(3)`, so it returns 409.
- **Recovery:** a periodic sweep re-queues READY orders that have no rider and no open offer.

## Trade-offs
- Capacity reserved at offer time: never overloads, but a slow rider blocks a slot for up to 30 s.
- Locations only in Redis: fast, but lost on restart until the next ping (5 s).
- At 50,000 orders/day (under 1/s on average) one worker is enough; 100 riders pinging every 5 s is 20 writes/s. To grow: partition by city zone, batch Redis writes, run several workers.
- SSE subscribers are held in memory, so more than one instance would need Redis pub/sub.
- ETA uses straight-line distance at 20 km/h, not road routing.
