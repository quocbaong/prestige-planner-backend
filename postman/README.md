# Postman

`Prestige-Planner.postman_collection.json` is the shared HTTP API workspace for backend, web, and mobile development. Controllers and request/response DTOs in each service are the source of truth; update the collection in the same change whenever an endpoint changes.

Import the collection and `Local.postman_environment.json`, select the local environment, then set `access_token` after login. The committed environment contains placeholders only. Never commit real access tokens, service tokens, passwords, or provider credentials.

Web and mobile clients should normally use the requests in `Gateway Service Contract`. The other folders document service-owned endpoints and are mainly useful when a service is run or exposed directly during development.

Requests are grouped by service and were migrated from the former OpenAPI documents. Request bodies start as `{}` where the old contract declared JSON; replace them with representative examples as features are exercised. Before a release, run the critical Auth, Event, Order, Payment, and Notification flows against the deployed Gateway.
