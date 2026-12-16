# Transfer notifies both account owners

Open and fund two accounts, transfer money between them, and confirm that both the
sender and the recipient received an outbound notification naming the amount and the
transfer reference.

## Step 1 — Open and fund Nadia's account

**Intent:** Open an account for "Nadia" in USD and deposit 1000.00.

```
POST /accounts
{ "owner": "Nadia", "currency": "USD" }

POST /accounts/{nadiaId}/deposits
{ "amount": 1000.00 }
```

**Expected response**
- Account creation: `201 Created` with a numeric `id`
- After the deposit, `balance` is `1000.00`

## Step 2 — Open and fund Omar's account

**Intent:** Open an account for "Omar" in USD and deposit 1000.00.

```
POST /accounts
{ "owner": "Omar", "currency": "USD" }

POST /accounts/{omarId}/deposits
{ "amount": 1000.00 }
```

**Expected response**
- Account creation: `201 Created` with a numeric `id`
- After the deposit, `balance` is `1000.00`

## Step 3 — Transfer funds

**Intent:** Transfer 250.00 from Nadia's account to Omar's account and note the returned
`reference`.

```
POST /transfers
{ "fromId": {nadiaId}, "toId": {omarId}, "amount": 250.00 }
```

**Expected response**
- Status: `201 Created`
- The summary includes a non-empty `reference`, both account ids, and an `amount` of `250.00`

## Step 4 — Confirm both owners were notified

**Intent:** Check the outbound notifications sent to "Nadia" and "Omar".

**Expected response**
- Nadia received exactly one notification mentioning the amount `250.00` and the transfer `reference` from Step 3
- Omar received exactly one notification mentioning the amount `250.00` and the transfer `reference` from Step 3
