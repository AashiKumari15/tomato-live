CREATE TABLE IF NOT EXISTS users (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    role          VARCHAR(20) NOT NULL CHECK (role IN ('customer','restaurant','rider','admin')),
    email         VARCHAR(200) UNIQUE,
    password_hash VARCHAR(100),
    lat           DOUBLE,
    lng           DOUBLE,
    capacity      INT NOT NULL DEFAULT 0 CHECK (capacity >= 0),
    active_orders INT NOT NULL DEFAULT 0 CHECK (active_orders >= 0),
    CHECK (role <> 'rider' OR active_orders <= capacity)
);

CREATE TABLE IF NOT EXISTS orders (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    customer_id   BIGINT NOT NULL,
    restaurant_id BIGINT NOT NULL,
    rider_id      BIGINT,
    status        VARCHAR(20) NOT NULL DEFAULT 'PLACED' CHECK (status IN ('PLACED','ACCEPTED','READY','PICKED_UP','DELIVERED','CANCELLED')),
    items         JSON NOT NULL,
    total         DECIMAL(10,2) NOT NULL CHECK (total >= 0),
    paid          BOOLEAN NOT NULL DEFAULT FALSE,
    drop_lat      DOUBLE NOT NULL,
    drop_lng      DOUBLE NOT NULL,
    created_at    TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (customer_id) REFERENCES users(id),
    FOREIGN KEY (restaurant_id) REFERENCES users(id),
    FOREIGN KEY (rider_id) REFERENCES users(id)
);

CREATE TABLE IF NOT EXISTS idempotency_keys (
    customer_id  BIGINT NOT NULL,
    idem_key     VARCHAR(100) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    order_id     BIGINT,
    PRIMARY KEY (customer_id, idem_key),
    FOREIGN KEY (order_id) REFERENCES orders(id)
);

CREATE TABLE IF NOT EXISTS offers (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id   BIGINT NOT NULL,
    rider_id   BIGINT NOT NULL,
    status     VARCHAR(10) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','ACCEPTED','EXPIRED')),
    expires_at TIMESTAMP(3) NOT NULL,
    pending_order_id BIGINT AS (CASE WHEN status = 'PENDING' THEN order_id END),
    UNIQUE KEY one_pending_offer (pending_order_id),
    FOREIGN KEY (order_id) REFERENCES orders(id),
    FOREIGN KEY (rider_id) REFERENCES users(id)
);

CREATE TABLE IF NOT EXISTS payment_events (
    id         VARCHAR(100) PRIMARY KEY,
    order_id   BIGINT NOT NULL,
    created_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (order_id) REFERENCES orders(id)
);

-- History of status changes: used to explain delays
CREATE TABLE IF NOT EXISTS order_events (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    order_id BIGINT NOT NULL,
    status   VARCHAR(20) NOT NULL,
    at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    FOREIGN KEY (order_id) REFERENCES orders(id)
);
