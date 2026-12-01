# Acme Order-to-Cash — Business Requirements for UAT

Owner: Finance & Order Management
Scope: customer onboarding, order capture, fulfilment status, invoicing and refunds.

Priorities:
- **P1** — business-critical. A failure means money, credit exposure or customer trust is at risk. Go-live is blocked.
- **P2** — important. A failure needs a workaround and a fix date before go-live.
- **P3** — desirable. Can be fixed after go-live.

Reference data used in the examples: product WIDGET-A costs 25.00, WIDGET-B 12.50, CABLE-1 3.75. Discount code FLAT10 takes 10.00 off. Sales tax is 18%. All amounts are in USD.

---

## REQ-001 — Register a new customer
Priority: P2
Description: Sales operations must be able to register a business customer with a name, an email address and a credit limit, so that orders can be taken for them.
Acceptance criteria:
- AC1: Registering a customer with a name, a valid email and a credit limit succeeds; the system confirms the registration (HTTP 201) and returns a customer number.
- AC2: A registration without a valid email address is refused (HTTP 400).
- AC3: A second customer cannot be registered with an email address that is already in use, whatever its capitalisation (HTTP 409).

## REQ-002 — Find a customer by email
Priority: P3
Description: Customer service agents look customers up by the email address the customer quotes on the phone. Customers do not always type or say their address with the same capitalisation it was registered with.
Acceptance criteria:
- AC1: Searching by an email address returns the matching customer.
- AC2: The search ignores capitalisation: "jane.doe@acme.test" finds a customer registered as "Jane.Doe@Acme.test".

## REQ-003 — Only authorised systems can use the order API
Priority: P1
Description: The order API exposes customer and financial data. Every call must come from an authorised client holding a valid access token.
Acceptance criteria:
- AC1: An authorised client that presents its client ID and secret receives an access token.
- AC2: Wrong client credentials do not receive a token (HTTP 401).
- AC3: Any business request without a valid access token is refused (HTTP 401) and returns no data.

## REQ-004 — Respect the customer's credit limit
Priority: P1
Description: Finance sets a credit limit per customer. The total value of a customer's open orders (including tax) must never go above that limit, but customers must be able to use their limit in full.
Acceptance criteria:
- AC1: An order that would take the customer above their credit limit is refused (HTTP 422) with the reason CREDIT_LIMIT_EXCEEDED.
- AC2: An order that brings the customer exactly to their credit limit is accepted. Example: a customer with a limit of 29.50 can order one WIDGET-A (25.00 + 4.50 tax = 29.50).
- AC3: Cancelled orders no longer count against the credit limit.

## REQ-005 — Capture a sales order
Priority: P2
Description: Order desk staff capture orders as one or more lines (product and quantity) for a registered customer.
Acceptance criteria:
- AC1: A valid order is created (HTTP 201) in status CREATED and the response shows its order number.
- AC2: Each line quantity must be a positive whole number. A zero or negative quantity is refused (HTTP 400).
- AC3: An order for a product that is not in the catalogue is refused (HTTP 422).
- AC4: An unknown discount code is refused (HTTP 422) rather than silently ignored.

## REQ-006 — Price orders correctly: discount before tax
Priority: P1
Description: Discounts reduce the taxable amount. Tax is charged on the discounted amount, never on the full price. Getting this wrong over- or under-charges every discounted customer.
Acceptance criteria:
- AC1: Tax is 18% of the amount after discount. Example: 4 x WIDGET-A with FLAT10 is 100.00 - 10.00 = 90.00, tax 16.20, total 106.20.
- AC2: An order without a discount is charged the subtotal plus 18% tax. Example: 2 x WIDGET-B = 25.00 + 4.50 = 29.50.

## REQ-007 — Order cancellation rules
Priority: P1
Description: An order can be cancelled only while the goods are still in the warehouse. Once shipped, the customer must use the returns process instead.
Acceptance criteria:
- AC1: An order in CREATED or CONFIRMED status can be cancelled.
- AC2: An order in SHIPPED or DELIVERED status cannot be cancelled; the API returns 409.

## REQ-008 — Order fulfilment lifecycle
Priority: P2
Description: Orders move through the fulfilment steps in order: CREATED, then CONFIRMED, then SHIPPED, then DELIVERED. Warehouse reporting depends on no step being skipped.
Acceptance criteria:
- AC1: An order can move forward one step at a time from CREATED to DELIVERED.
- AC2: Skipping a step (for example CREATED straight to SHIPPED) is refused (HTTP 409).
- AC3: A delivered order cannot change status any more (HTTP 409).

## REQ-009 — Invoice amounts follow the rounding policy
Priority: P2
Description: Finance policy is to round money to 2 decimal places, with halves rounded up. Auditors check this on low-value invoices where it is most visible.
Acceptance criteria:
- AC1: Invoice tax and total are rounded to 2 decimal places, halves rounded up. Example: one CABLE-1 (3.75) has tax 0.675, which must appear as 0.68, for a total of 4.43.
- AC2: The invoice shows the same subtotal, discount, tax and total as the order it was raised from.

## REQ-010 — Refunds cannot exceed what was invoiced
Priority: P1
Description: Customer service may issue one or more partial refunds against an invoice, but the business must never pay back more than the customer was charged.
Acceptance criteria:
- AC1: A partial refund against an invoice is accepted (HTTP 201) and the response shows how much remains refundable.
- AC2: Several partial refunds are allowed while their total stays within the invoice total.
- AC3: A refund that would take the total refunded above the invoice total is refused (HTTP 422).

## REQ-011 — No duplicate orders from repeated submissions
Priority: P2
Description: Network retries and double-clicks must not create two orders. The order desk sends a unique Idempotency-Key with each order submission.
Acceptance criteria:
- AC1: Submitting the same order twice with the same Idempotency-Key returns the original order (same order number) and does not create a second order.
- AC2: Two submissions with different Idempotency-Keys create two separate orders.

## REQ-012 — Browse order history page by page
Priority: P3
Description: The order history screen shows orders a page at a time. Reconciliation staff rely on seeing every order exactly once when they page through.
Acceptance criteria:
- AC1: Each full page contains exactly the number of orders requested by the page size.
- AC2: Paging through all pages shows every order once; the reported total matches the number of orders shown.

## REQ-013 — Order details show the currency
Priority: P3
Description: Amounts are meaningless without a currency. Downstream systems (the customer portal and the ERP interface) read it from the order details.
Acceptance criteria:
- AC1: Viewing an order's details shows the currency code (USD) alongside the amounts.

## REQ-014 — Timestamps are recorded in UTC
Priority: P3
Description: Orders are taken from several countries and reconciled centrally. All timestamps must be in Coordinated Universal Time so they line up across regions.
Acceptance criteria:
- AC1: The order creation time is shown in ISO-8601 format in UTC (ending in "Z").

## REQ-015 — Invoicing rules
Priority: P2
Description: Each order is invoiced exactly once, and only if it has not been cancelled.
Acceptance criteria:
- AC1: An active order can be invoiced (HTTP 201) and the invoice refers to the order.
- AC2: An order cannot be invoiced twice (HTTP 409).
- AC3: A cancelled order cannot be invoiced (HTTP 409).
