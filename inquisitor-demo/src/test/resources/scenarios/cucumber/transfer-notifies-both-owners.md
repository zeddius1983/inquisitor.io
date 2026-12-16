# Transfer notifies both account owners

Feature: after a transfer succeeds, both the sender and the recipient receive an outbound
notification naming the amount and transfer reference.

## Fund Nadia's account

- **Given** a new USD account is opened for Nadia
- **When** `1000.00` is deposited into it
- **Then** the account is created with `201` and a numeric `id`
- **And** after the deposit her `balance` reads `1000.00`

## Fund Omar's account

- **Given** a new USD account is opened for Omar
- **When** `1000.00` is deposited into it
- **Then** the account is created with `201` and a numeric `id`
- **And** after the deposit his `balance` reads `1000.00`

## Transfer money from Nadia to Omar

- **When** `250.00` is transferred from Nadia's account to Omar's
- **Then** the response is `201 Created`
- **And** the returned summary includes a transfer `reference`, both account ids, and an `amount` of `250.00`

## Confirm both owners were notified

- **When** the outbound notifications sent to Nadia and to Omar are checked
- **Then** Nadia has received exactly one notification naming `250.00` and the transfer `reference`
- **And** Omar has received exactly one notification naming `250.00` and the transfer `reference`
