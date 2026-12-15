//! OS credential store wrapper (Linux Secret Service via `keyring`) for optional Jellyfin tokens.

const SERVICE: &str = "io.github.astronyd.astroanime";
const JELLYFIN_ACCOUNT: &str = "jellyfin_access_token";

pub fn save_jellyfin_token(token: &str) -> Result<(), String> {
    let entry = keyring::Entry::new(SERVICE, JELLYFIN_ACCOUNT).map_err(|e| e.to_string())?;
    entry.set_password(token).map_err(|e| e.to_string())
}

pub fn load_jellyfin_token() -> Option<String> {
    let entry = keyring::Entry::new(SERVICE, JELLYFIN_ACCOUNT).ok()?;
    entry.get_password().ok()
}

pub fn delete_jellyfin_token() -> Result<(), String> {
    let entry = keyring::Entry::new(SERVICE, JELLYFIN_ACCOUNT).map_err(|e| e.to_string())?;
    match entry.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(e) => Err(e.to_string()),
    }
}
