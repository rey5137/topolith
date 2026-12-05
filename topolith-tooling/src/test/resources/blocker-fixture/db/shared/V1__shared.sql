CREATE TABLE IF NOT EXISTS "shared_orders" (id bigint);
ALTER TABLE named_orders ADD COLUMN state varchar(20);
-- CREATE TABLE private_orders (id bigint);
/* ALTER TABLE private_orders ADD COLUMN ignored integer; */
INSERT INTO audit_log (message) VALUES ('CREATE TABLE private_orders (id bigint)');
CREATE TABLE SHARED_ORDERS (id bigint);
CREATE TABLE other_orders (id bigint);
