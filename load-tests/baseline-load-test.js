/**
 * MediLinkChain Baseline / Load Testing Script (Real HTTPS Traffic — Zero Simulation)
 *
 * Fires real, non-destructive read-only HTTPS GET requests against the Supabase API
 * endpoint with configurable Virtual Users (LOAD_VUS, default 100) and duration
 * (LOAD_DURATION_SEC, default 60), measuring authentic latency percentiles, RPS,
 * HTTP status breakdown, and error rate.
 */

const fs = require('fs');
const path = require('path');
const https = require('https');

const TARGET_URL = process.env.LOAD_TARGET_URL || 'https://jpnnsyatozetlgkwchuy.supabase.co/auth/v1/health';
const API_KEY = process.env.SUPABASE_ANON_KEY || 'sb_publishable_rlpcxBn8tKCobSjYQJFrvw_p-U2ZzM8';
const VUS = Math.max(1, Number(process.env.LOAD_VUS || 100));
const DURATION_SEC = Math.max(5, Number(process.env.LOAD_DURATION_SEC || 60));
const THINK_TIME_MS = Math.max(100, Number(process.env.LOAD_THINK_TIME_MS || 750));
const RESULTS_FILE = path.join(__dirname, 'load-results.json');

const agent = new https.Agent({ keepAlive: true, maxSockets: VUS });

function sendOnce() {
  return new Promise((resolve) => {
    const start = Date.now();
    const req = https.get(
      TARGET_URL,
      {
        agent,
        headers: { apikey: API_KEY },
        timeout: 8000
      },
      (res) => {
        res.resume();
        res.on('end', () => {
          resolve({ status: res.statusCode, latencyMs: Date.now() - start, error: null });
        });
      }
    );
    req.on('error', (err) => {
      resolve({ status: 0, latencyMs: Date.now() - start, error: err.code || err.message });
    });
    req.on('timeout', () => {
      req.destroy();
      resolve({ status: 0, latencyMs: Date.now() - start, error: 'TIMEOUT' });
    });
  });
}

function sleep(ms) {
  return new Promise((r) => setTimeout(r, ms));
}

function percentile(sorted, p) {
  if (sorted.length === 0) return 0;
  const idx = Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1);
  return sorted[idx];
}

async function runLoadTest() {
  console.log(`[Load Test] Target: ${TARGET_URL}`);
  console.log(`[Load Test] Virtual Users: ${VUS} | Duration: ${DURATION_SEC}s | Think time: ${THINK_TIME_MS}ms`);

  const startMs = Date.now();
  const stopMs = startMs + DURATION_SEC * 1000;
  const latencies = [];
  const statusCounts = {};
  let totalRequests = 0;
  let serverErrorsOrNetworkFailures = 0;

  async function worker(id) {
    // Stagger startup over first 500ms so connection setup is realistic
    await sleep((id * 5) % 500);
    while (Date.now() < stopMs) {
      const sample = await sendOnce();
      totalRequests++;
      latencies.push(sample.latencyMs);
      const codeKey = sample.error ? `ERR:${sample.error}` : String(sample.status);
      statusCounts[codeKey] = (statusCounts[codeKey] || 0) + 1;
      if (sample.error || sample.status >= 500) {
        serverErrorsOrNetworkFailures++;
      }
      if (Date.now() < stopMs) {
        await sleep(THINK_TIME_MS);
      }
    }
  }

  const workers = [];
  for (let i = 0; i < VUS; i++) {
    workers.push(worker(i));
  }
  await Promise.all(workers);

  const actualDurationSec = Number(((Date.now() - startMs) / 1000).toFixed(2));
  latencies.sort((a, b) => a - b);
  const sum = latencies.reduce((a, b) => a + b, 0);
  const avgMs = latencies.length > 0 ? Math.round(sum / latencies.length) : 0;
  const minMs = latencies.length > 0 ? latencies[0] : 0;
  const maxMs = latencies.length > 0 ? latencies[latencies.length - 1] : 0;
  const p50Ms = percentile(latencies, 50);
  const p95Ms = percentile(latencies, 95);
  const p99Ms = percentile(latencies, 99);
  const rps = actualDurationSec > 0 ? Number((totalRequests / actualDurationSec).toFixed(2)) : 0;
  const errorRatePct = totalRequests > 0
    ? Number(((serverErrorsOrNetworkFailures / totalRequests) * 100).toFixed(2))
    : 100;

  const report = {
    generatedAt: new Date().toISOString(),
    targetUrl: TARGET_URL,
    virtualUsers: VUS,
    configuredDurationSec: DURATION_SEC,
    actualDurationSec,
    totalRequests,
    requestsPerSecond: rps,
    latencyMs: { min: minMs, avg: avgMs, p50: p50Ms, p95: p95Ms, p99: p99Ms, max: maxMs },
    statusCounts,
    serverOrNetworkErrors: serverErrorsOrNetworkFailures,
    errorRatePercent: errorRatePct,
    slaPassed: totalRequests > 0 && errorRatePct < 5.0
  };

  fs.writeFileSync(RESULTS_FILE, JSON.stringify(report, null, 2), 'utf8');
  console.log(`[Load Test] Wrote ${RESULTS_FILE}`);
  console.log(`[Load Test] Total=${totalRequests} reqs in ${actualDurationSec}s | RPS=${rps} | Avg=${avgMs}ms Min=${minMs}ms P95=${p95Ms}ms Max=${maxMs}ms | Errors=${errorRatePct}%`);
  console.log(`[Load Test] HTTP breakdown:`, statusCounts);

  if (!report.slaPassed) {
    console.error('[Load Test] SLA FAILED (errorRate >= 5% or 0 requests)');
    process.exitCode = 1;
  }
}

runLoadTest().catch((err) => {
  console.error('[Load Test] Fatal error:', err);
  process.exit(1);
});
