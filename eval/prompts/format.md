# Test definition format

Each test is a JSON object:
{
  "title": "short business-readable sentence",
  "requirement_id": "REQ-nnn",
  "covers_ac": ["AC1", ...],          // acceptance criteria this test checks
  "steps": [ step, ... ]               // 1 to 15 steps, run in order
}

A REST step:
{"method": "GET" | "POST", "path": "/orders/${orderId}", "headers": {...}?, "body": {...}?, "auth": false?,
 "save": {"orderId": "$.id"}?,        // remember values for later steps as ${name}
 "expect": {"status": 201, "json": [assertion, ...]?}}

An assertion checks one field with a JSON path ($.a.b, $.items[0].id, $.items.length()):
 {"path": "$.total", "equals": 106.20}   or   {"path": "$.currency", "exists": true}
 or {"path": "$.createdAt", "matches": "Z$"}   (regular expression)
Numbers compare by value (29.5 equals 29.50). "equals" may use a saved variable: "${orderId}".

Answer with ONLY a JSON object of the form {"tests": [ ...test objects... ]}. No prose, no markdown fences.