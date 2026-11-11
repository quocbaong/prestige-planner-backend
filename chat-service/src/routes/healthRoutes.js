const express = require('express');

const router = express.Router();
const { readiness } = require('../config/dependencies');

function healthResponse(_req, res) {
  res.status(200).json({ status: 'UP' });
}

router.get('/liveness', healthResponse);
router.get('/readiness', async (_req, res) => {
  const result = await readiness();
  res.status(result.status === 'UP' ? 200 : 503).json(result);
});

module.exports = { router, healthResponse };
