# Transfer notifies both account owners

This scenario states only the business intent — it names no endpoints, paths, or
request bodies. The harness discovers the HTTP API from OpenAPI and checks outbound
notifications through the custom notification tool.

## Open and fund Nadia's account

Open a new account for "Nadia" in US dollars, then deposit 1000.00 into it. The account
should be created successfully and read 1000.00 after the deposit.

## Open and fund Omar's account

Open a second account for "Omar" in US dollars and deposit 1000.00 into it. It too
should be created successfully and read 1000.00 after the deposit.

## Transfer funds

Move 250.00 from Nadia's account to Omar's account. The transfer should succeed and
return a transfer reference.

## Confirm both owners were notified

Verify that both Nadia and Omar each received exactly one outbound notification for the
250.00 transfer, citing the transfer reference returned when the transfer completed.
