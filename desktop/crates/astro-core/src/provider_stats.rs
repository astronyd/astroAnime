//! Privacy-safe local provider performance & reliability tracker.
//! Stores NO anime titles, NO URLs, and NO viewing history; never leaves the device.

use std::collections::{BTreeMap, VecDeque};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use serde::Serialize;

use crate::preferences::PreferredSourcePolicy;

const MAX_SAMPLES: usize = 20;
const TTL_SECS: u64 = 7 * 24 * 3600;

#[derive(Debug, Clone, Serialize)]
pub struct ProviderPerfSnapshot {
    pub provider_id: String,
    pub success_count: u32,
    pub failure_count: u32,
    pub timeout_count: u32,
    pub median_latency_ms: u64,
    pub composite_score: f64,
}

#[derive(Debug, Clone)]
struct Bucket {
    success: u32,
    failure: u32,
    timeout: u32,
    latencies: VecDeque<u64>,
    last_updated_secs: u64,
}

impl Bucket {
    fn new(now: u64) -> Self {
        Self {
            success: 0,
            failure: 0,
            timeout: 0,
            latencies: VecDeque::with_capacity(MAX_SAMPLES),
            last_updated_secs: now,
        }
    }
}

#[derive(Clone, Default)]
pub struct ProviderPerfTracker {
    buckets: Arc<Mutex<BTreeMap<String, Bucket>>>,
}

fn now_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or(Duration::ZERO)
        .as_secs()
}

impl ProviderPerfTracker {
    pub fn record_success(&self, provider_id: &str, latency_ms: u64) {
        let now = now_secs();
        let mut map = self.buckets.lock().unwrap();
        let b = Self::fresh_bucket(&mut map, provider_id, now);
        b.success = b.success.saturating_add(1);
        if b.latencies.len() >= MAX_SAMPLES {
            b.latencies.pop_front();
        }
        b.latencies.push_back(latency_ms.max(1));
        b.last_updated_secs = now;
    }

    pub fn record_failure(&self, provider_id: &str, is_timeout: bool) {
        let now = now_secs();
        let mut map = self.buckets.lock().unwrap();
        let b = Self::fresh_bucket(&mut map, provider_id, now);
        if is_timeout {
            b.timeout = b.timeout.saturating_add(1);
        } else {
            b.failure = b.failure.saturating_add(1);
        }
        b.last_updated_secs = now;
    }

    pub fn snapshots(&self) -> Vec<ProviderPerfSnapshot> {
        let now = now_secs();
        let map = self.buckets.lock().unwrap();
        let mut out: Vec<ProviderPerfSnapshot> = map
            .iter()
            .filter_map(|(id, b)| {
                if now.saturating_sub(b.last_updated_secs) > TTL_SECS {
                    return None;
                }
                let total = (b.success + b.failure + b.timeout).max(1) as f64;
                let fail_rate = (b.failure as f64 + b.timeout as f64 * 1.5) / total;
                let mut sorted: Vec<u64> = b.latencies.iter().copied().collect();
                sorted.sort_unstable();
                let median = if sorted.is_empty() {
                    2500
                } else {
                    sorted[sorted.len() / 2]
                };
                let sample_penalty = if b.success < 2 { 800.0 } else { 0.0 };
                let score = median as f64 + fail_rate * 4500.0 + sample_penalty;
                Some(ProviderPerfSnapshot {
                    provider_id: id.clone(),
                    success_count: b.success,
                    failure_count: b.failure,
                    timeout_count: b.timeout,
                    median_latency_ms: median,
                    composite_score: score,
                })
            })
            .collect();
        out.sort_by(|a, b| a.composite_score.total_cmp(&b.composite_score));
        out
    }

    pub fn ranked_provider_ids(&self, policy: PreferredSourcePolicy, defaults: &[&str]) -> Vec<String> {
        let mut snaps = self.snapshots();
        if snaps.is_empty() {
            return defaults.iter().map(|s| (*s).to_owned()).collect();
        }
        match policy {
            PreferredSourcePolicy::Fastest => {
                snaps.sort_by_key(|s| {
                    let penalty = if s.success_count < 2 { 1500 } else { 0 };
                    s.median_latency_ms + penalty
                });
            }
            PreferredSourcePolicy::MostReliable => {
                snaps.sort_by(|a, b| {
                    let ra = (a.failure_count + a.timeout_count) as f64
                        / (a.success_count + a.failure_count + a.timeout_count).max(1) as f64;
                    let rb = (b.failure_count + b.timeout_count) as f64
                        / (b.success_count + b.failure_count + b.timeout_count).max(1) as f64;
                    (ra * 10_000.0 + a.median_latency_ms as f64 * 0.1)
                        .total_cmp(&(rb * 10_000.0 + b.median_latency_ms as f64 * 0.1))
                });
            }
            PreferredSourcePolicy::Auto | PreferredSourcePolicy::Specific => {}
        }
        let mut out: Vec<String> = snaps.into_iter().map(|s| s.provider_id).collect();
        for d in defaults {
            if !out.iter().any(|x| x == d) {
                out.push((*d).to_owned());
            }
        }
        out
    }

    pub fn reset(&self) {
        self.buckets.lock().unwrap().clear();
    }

    fn fresh_bucket<'a>(
        map: &'a mut BTreeMap<String, Bucket>,
        provider_id: &str,
        now: u64,
    ) -> &'a mut Bucket {
        let expired = map
            .get(provider_id)
            .is_some_and(|b| now.saturating_sub(b.last_updated_secs) > TTL_SECS);
        if expired {
            map.remove(provider_id);
        }
        map.entry(provider_id.to_owned())
            .or_insert_with(|| Bucket::new(now))
    }
}
