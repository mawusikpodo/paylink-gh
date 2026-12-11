-- Links a customer to its login in auth-service: the "sub" of the customer's tokens (#22).
-- Nullable because Phase 1 customers have no login; only an ADMIN can read their accounts.
ALTER TABLE customer ADD COLUMN auth_user_id uuid;
ALTER TABLE customer ADD CONSTRAINT uk_customer_auth_user_id UNIQUE (auth_user_id);
