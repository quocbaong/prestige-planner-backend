# Phase 6 static QR

Ticket Service owns the existing static QR behavior. `ZxingCloudinaryQrImageProvider`
creates a 300x300 PNG with ZXing and stores it through the Cloudinary adapter using
the stable key `eventhub/qrcodes/{ticketId}`. The QR content remains:

```text
ticket://event/{eventId}/ticket/{ticketCode}
```

The opaque token is generated once when the `qr_codes` row is committed. Confirm
first prepares/uploads the image outside the database transaction, then a short
transaction locks the pending tickets, inserts QR rows, and increments
`sold_quantity`. A repeated confirm reads the existing QR row and does not upload,
rotate the token, or increment sold quantity. A storage failure starts no database
transaction, so no ticket or QR state is committed.

Cloudinary credentials are supplied only through `TICKET_STORAGE_CLOUD_NAME`,
`TICKET_STORAGE_API_KEY`, and `TICKET_STORAGE_API_SECRET`. They are not stored in
the repository. `qrImageUrl` is the HTTPS `secure_url` returned by Cloudinary and
is usable directly by the FE `<img src>`.

The QR is static. Dynamic QR, rotation, expiration, reservation TTL and advanced
overselling protection remain technical debt outside Phase 6.
