# Demo script (3 minutes)

Audience: a business stakeholder who has to sign off a go-live (finance lead, programme sponsor).
Goal: show that the go/no-go decision is based on agreed rules, evidence and named approvals.

Before the demo: stack running (`docker compose up`), one clean run and one run with bug B02 already done.

---

**0:00 — The question** (Requirements page)

> "You need to decide whether the new order-to-cash system can go live. These are the 15 requirements your team wrote, each with a priority. P1 means money or credit is at risk."

Point at the coverage line: every requirement has at least one approved test.

**0:30 — Who wrote the tests, and who approved them** (Test review page, REQ-004 credit limit)

> "Tests can be drafted automatically from the requirement, but nothing counts until a person approves it. Here you can see who approved this test and when."

Open the definition: "a customer with a 29.50 limit can place a 29.50 order, and one more item is refused". The rule from the requirement, made checkable.

**1:00 — Run it** (Runs page)

> "We run every approved test against the system. This takes seconds."

Start a run with no demo switches. Wait for the GO.

**1:20 — A clean verdict** (Go/No-Go page of the clean run)

> "Green: every business-critical requirement passed, and all exit criteria are met. These are the criteria your steering committee agreed: zero P1 defects, at most 10% P2 failures, and so on."

**1:45 — When something is wrong** (Go/No-Go page of the B02 run)

> "This run used a build where customers can't use their credit limit in full. The system says *not ready*, and why: one P1 requirement, *Respect the customer's credit limit*, has a defect. That is the blocker."

**2:15 — Not every failure is the system's fault** (Results page)

> "Some failures come from a flaky test environment or a badly written test. The system classifies each failure and shows how sure it is. If it isn't sure, the failure counts against go-live until someone reviews it. Your test lead can overrule any classification, and their name is recorded."

**2:40 — Traceability** (bottom of the Go/No-Go page)

> "And this is the traceability matrix your auditors will ask for: every requirement, its tests, and the latest result. Every rule change and every override is logged in the database."

**2:55 — Close**

> "So the go-live decision is no longer a meeting opinion. It's your agreed criteria applied to evidence, with named people accountable for each judgement."
