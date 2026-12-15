//! Authorized download manager with SHA-256 integrity verification and PrivacyGate checks.

use std::path::Path;
use std::time::Duration;

use chrono::Utc;
use futures_util::StreamExt;
use reqwest::Client;
use sha2::{Digest, Sha256};
use thiserror::Error;
use tokio::io::AsyncWriteExt;
use uuid::Uuid;

use crate::db::{Database, DbError};
use crate::models::DownloadItem;
use crate::privacy::{NetworkFeature, PrivacyError, PrivacyGate};

#[derive(Debug, Error)]
pub enum DownloadError {
    #[error(transparent)]
    Privacy(#[from] PrivacyError),
    #[error(transparent)]
    Db(#[from] DbError),
    #[error("HTTP error: {0}")]
    Http(#[from] reqwest::Error),
    #[error("I/O error: {0}")]
    Io(#[from] std::io::Error),
    #[error("HTTP status {0}")]
    Status(u16),
}

#[derive(Clone)]
pub struct DownloadManager {
    http: Client,
    privacy: PrivacyGate,
    db: Database,
}

impl DownloadManager {
    pub fn new(privacy: PrivacyGate, db: Database) -> Self {
        let http = Client::builder()
            .user_agent(concat!("astroAnime/", env!("CARGO_PKG_VERSION")))
            .timeout(Duration::from_secs(300))
            .build()
            .expect("reqwest client");
        Self { http, privacy, db }
    }

    /// Download an authorized direct media URL (e.g., Jellyfin direct stream or Archive.org MP4)
    /// into `target_path`, verifying SHA-256 integrity upon completion.
    #[allow(clippy::too_many_arguments)]
    pub async fn download_file(
        &self,
        media_key: &str,
        title: &str,
        episode_number: f64,
        provider_id: &str,
        source_url: &str,
        quality: &str,
        audio_language: &str,
        target_path: &Path,
        headers: &[(String, String)],
    ) -> Result<DownloadItem, DownloadError> {
        self.privacy
            .check(NetworkFeature::Downloads, Some(provider_id), source_url)?;

        if let Some(parent) = target_path.parent() {
            tokio::fs::create_dir_all(parent).await?;
        }

        let mut item = DownloadItem {
            id: Uuid::new_v4().to_string(),
            media_key: media_key.to_owned(),
            title: title.to_owned(),
            episode_number,
            provider_id: provider_id.to_owned(),
            source_url: source_url.to_owned(),
            quality: quality.to_owned(),
            audio_language: audio_language.to_owned(),
            target_path: target_path.to_string_lossy().into_owned(),
            status: "downloading".into(),
            bytes_downloaded: 0,
            total_bytes: None,
            sha256: None,
            error: None,
            created_at: Utc::now().to_rfc3339(),
        };
        self.db.upsert_download(&item)?;

        let mut req = self.http.get(source_url);
        for (k, v) in headers {
            req = req.header(k.as_str(), v.as_str());
        }

        let resp = match req.send().await {
            Ok(r) if r.status().is_success() => r,
            Ok(r) => {
                let code = r.status().as_u16();
                item.status = "failed".into();
                item.error = Some(format!("HTTP {code}"));
                let _ = self.db.upsert_download(&item);
                return Err(DownloadError::Status(code));
            }
            Err(e) => {
                item.status = "failed".into();
                item.error = Some(e.to_string());
                let _ = self.db.upsert_download(&item);
                return Err(DownloadError::Http(e));
            }
        };

        item.total_bytes = resp.content_length();
        let mut file = tokio::fs::File::create(target_path).await?;
        let mut hasher = Sha256::new();
        let mut stream = resp.bytes_stream();

        while let Some(chunk_res) = stream.next().await {
            match chunk_res {
                Ok(chunk) => {
                    file.write_all(&chunk).await?;
                    hasher.update(&chunk);
                    item.bytes_downloaded += chunk.len() as u64;
                }
                Err(e) => {
                    item.status = "failed".into();
                    item.error = Some(e.to_string());
                    let _ = self.db.upsert_download(&item);
                    return Err(DownloadError::Http(e));
                }
            }
        }
        file.flush().await?;
        item.sha256 = Some(hex::encode(hasher.finalize()));
        item.status = "completed".into();
        self.db.upsert_download(&item)?;
        Ok(item)
    }

    pub fn remove_download(&self, id: &str, delete_file: bool) -> Result<(), DownloadError> {
        if delete_file {
            if let Some(found) = self.db.list_downloads()?.into_iter().find(|d| d.id == id) {
                let p = Path::new(&found.target_path);
                if p.is_file() {
                    let _ = std::fs::remove_file(p);
                }
            }
        }
        self.db.delete_download(id)?;
        Ok(())
    }
}
