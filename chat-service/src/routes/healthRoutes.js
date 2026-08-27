const express = require('express');

const router = express.Router();

function healthResponse(_req, res) {
  res.status(200).json({ status: 'UP' });
}

router.get('/liveness', healthResponse);
router.get('/readiness', healthResponse);

module.exports = router;
