/**
 * k6 load script — allocate-by-size against a running IPAM instance.
 *
 * Required env:
 *   IPAM_BASE_URL   e.g. http://localhost:8080
 *   IPAM_API_KEY    API key for X-API-Key
 *   IPAM_POOL_ID    UUID of an existing pool with enough free space
 *
 * Optional env:
 *   IPAM_PREFIX_LENGTH   default 30
 *   IPAM_OWNER           default k6-load
 *
 * Example:
 *   k6 run -e IPAM_BASE_URL=http://localhost:8080 \
 *          -e IPAM_API_KEY=dev-api-key-change-me \
 *          -e IPAM_POOL_ID=<uuid> \
 *          load/allocate.js
 */
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import { uuidv4 } from 'https://jslib.k6.io/k6-utils/1.4.0/index.js';

const baseUrl = (__ENV.IPAM_BASE_URL || 'http://localhost:8080').replace(/\/$/, '');
const apiKey = __ENV.IPAM_API_KEY || 'dev-api-key-change-me';
const poolId = __ENV.IPAM_POOL_ID;
const prefixLength = Number(__ENV.IPAM_PREFIX_LENGTH || '30');
const owner = __ENV.IPAM_OWNER || 'k6-load';

if (!poolId) {
  throw new Error('IPAM_POOL_ID is required (UUID of a pool with free space)');
}

const allocateOk = new Counter('ipam_allocate_ok');
const allocateFail = new Counter('ipam_allocate_fail');
const allocateDuration = new Trend('ipam_allocate_duration_ms', true);
const allocateSuccessRate = new Rate('ipam_allocate_success');

export const options = {
  scenarios: {
    allocate_hot_pool: {
      executor: 'constant-vus',
      vus: Number(__ENV.IPAM_VUS || '10'),
      duration: __ENV.IPAM_DURATION || '30s',
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.05'],
    ipam_allocate_success: ['rate>0.95'],
  },
};

export default function () {
  const url = `${baseUrl}/v1/pools/${poolId}/allocations`;
  const idempotencyKey = `k6-${__VU}-${__ITER}-${uuidv4()}`;
  const payload = JSON.stringify({
    prefixLength,
    owner,
    reason: 'k6 load',
  });

  const res = http.post(url, payload, {
    headers: {
      'Content-Type': 'application/json',
      'X-API-Key': apiKey,
      'Idempotency-Key': idempotencyKey,
    },
    tags: { name: 'allocate' },
  });

  allocateDuration.add(res.timings.duration);

  const ok = check(res, {
    'status is 201 or 200': (r) => r.status === 201 || r.status === 200,
  });

  if (ok) {
    allocateOk.add(1);
    allocateSuccessRate.add(true);
  } else {
    allocateFail.add(1);
    allocateSuccessRate.add(false);
  }

  sleep(Number(__ENV.IPAM_SLEEP || '0.05'));
}
