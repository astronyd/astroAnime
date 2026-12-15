//! astro-core: Privacy-first core library for astroAnime desktop.

pub mod anilist;
pub mod animevost;
pub mod aniskip;
pub mod db;
pub mod downloads;
pub mod local_media;
pub mod models;
pub mod preferences;
pub mod privacy;
pub mod provider_stats;
pub mod providers;
pub mod title_match;

use std::path::Path;

use anilist::AniListClient;
use aniskip::AniSkipClient;
use db::{Database, DbResult};
use downloads::DownloadManager;
use privacy::PrivacyGate;
use provider_stats::ProviderPerfTracker;
use providers::ProviderEngine;

#[derive(Clone)]
pub struct AstroCore {
    pub db: Database,
    pub privacy: PrivacyGate,
    pub anilist: AniListClient,
    pub aniskip: AniSkipClient,
    pub providers: ProviderEngine,
    pub perf_stats: ProviderPerfTracker,
    pub downloads: DownloadManager,
}

impl AstroCore {
    pub fn open(db_path: &Path) -> DbResult<Self> {
        let db = Database::open(db_path)?;
        let settings = db.get_settings()?;
        let privacy = PrivacyGate::new(settings.privacy);
        let anilist = AniListClient::new(privacy.clone(), db.clone());
        let aniskip = AniSkipClient::new(privacy.clone());
        let perf_stats = ProviderPerfTracker::default();
        let providers = ProviderEngine::new(privacy.clone(), perf_stats.clone());
        let downloads = DownloadManager::new(privacy.clone(), db.clone());
        Ok(Self {
            db,
            privacy,
            anilist,
            aniskip,
            providers,
            perf_stats,
            downloads,
        })
    }
}
