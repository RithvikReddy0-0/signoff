# Acme Order-to-Cash API (for test authors)

Base URL is handled by the test runner. Every step's "path" starts with "/".

Authentication: the runner obtains a bearer token and adds it to every step automatically.
Set "auth": false on a step to send it WITHOUT a token (only for authentication tests).
Token endpoint: POST /auth/token with {"clientId": "uat-client", "clientSecret": "uat-secret"} -> 200 {"access_token", "token_type", "expires_in"}; wrong credentials -> 401.
Requests without a valid token -> 401 {"error": "UNAUTHENTICATED" | "INVALID_TOKEN" | "TOKEN_EXPIRED"}.

Errors always look like {"error": "CODE", "message": "..."}.

Customers
- POST /customers {"name", "email", "creditLimit"} -> 201 {"id", "name", "email", "creditLimit", "currency"}
- GET /customers/{id} -> 200 customer, 404 if unknown
- GET /customers?email=... -> 200 JSON array of matching customers

Orders
- POST /orders {"customerId", "lines": [{"sku", "quantity"}], "discountCode"?}
  optional header Idempotency-Key
  -> 201 {"id", "customerId", "status", "lines", "discountCode", "subtotal", "discount", "tax", "total", "currency", "createdAt"}
- GET /orders/{id} -> 200 order
- GET /orders?page=0&size=20 -> 200 {"items": [...orders], "page", "size", "totalItems"}
- POST /orders/{id}/status {"status": "CONFIRMED" | "SHIPPED" | "DELIVERED" | "CANCELLED"} -> 200 order
- POST /orders/{id}/invoice (no body) -> 201 {"id", "orderId", "subtotal", "discount", "tax", "total", "refundedTotal", "currency", "issuedAt"}

Invoices
- GET /invoices/{id} -> 200 invoice
- POST /invoices/{id}/refunds {"amount"} -> 201 {"id", "invoiceId", "amount", "refundedTotal", "remaining"}

Catalogue: WIDGET-A 25.00, WIDGET-B 12.50, GADGET-X 199.99, CABLE-1 3.75. Discount codes: FLAT10 (10.00 off), FLAT50 (50.00 off).

Test data rules
- The system keeps data between tests. Make every email unique by including ${uniq}, e.g. "buyer-${uniq}@acme.test". ${uniq} is a fresh lowercase hex string per test.
- Each test must be self-contained: create the customers and orders it needs. Do not use "depends_on".
- A state step reads stored records instead of calling the API:
  {"type": "db_state", "entity": "orders", "filter": {"customerId": "${custId}"}, "expect": {"count": 1}}
  entity is one of customers, orders, invoices, refunds; filter values match top-level fields exactly.